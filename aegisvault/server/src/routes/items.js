/**
 * GET    /items          - list metadata, newest first (category/folder/tag filters)
 * GET    /items/:id      - fetch a single record
 * PATCH  /items/:id      - virtual re-organisation (never touches Telegram)
 * DELETE /items/:id      - remove Telegram messages + Supabase row
 */
import { Router } from 'express';
import { logger, errorContext } from '../lib/logger.js';
import { HttpError, notFound } from '../lib/errors.js';
import {
  normaliseCategory,
  normaliseFolderId,
  normalisePatch,
  normaliseUuid,
} from '../lib/validation.js';

const log = logger.child({ mod: 'items' });

const MAX_LIMIT = 500;

export function createItemsRouter({ store, gateway }) {
  const router = Router();

  router.get('/', async (req, res, next) => {
    try {
      const category =
        req.query.category === undefined ? undefined : normaliseCategory(req.query.category);
      let folderId;
      if (req.query.folder_id !== undefined) {
        folderId =
          req.query.folder_id === 'null' || req.query.folder_id === ''
            ? null
            : normaliseFolderId(req.query.folder_id);
      }
      const tag = typeof req.query.tag === 'string' && req.query.tag ? req.query.tag : undefined;
      const limit = Math.min(Number(req.query.limit) || MAX_LIMIT, MAX_LIMIT);
      const offset = Math.max(Number(req.query.offset) || 0, 0);
      // `?trashed=1` switches to the trash view. Kept as a query flag rather
      // than a separate path so the client's existing `/items` call works for
      // both, and the response envelope stays identical.
      const trashed = req.query.trashed === '1' || req.query.trashed === 'true';

      const items = await store.list({ category, folderId, tag, limit, offset, trashed });
      res.set('Cache-Control', 'no-store');
      res.json({ items, count: items.length, limit, offset });
    } catch (error) {
      next(error);
    }
  });

  /**
   * GET /items/changes?after=<iso>&after_id=<uuid>&limit=<n>
   *
   * Incremental sync feed: every row changed since the cursor plus every
   * hard-delete tombstone, merged in (changed_at, id) ASC order. This is
   * the drift-safe replacement for offset paging — a concurrent insert or
   * delete cannot shift a cursor page the way it shifts OFFSET pages, so
   * the client can apply page-by-page and resume from the last applied
   * entry after a crash. Registered before /:id so "changes" is not parsed
   * as an item id.
   */
  router.get('/changes', async (req, res, next) => {
    try {
      if (typeof store.listChanges !== 'function') {
        throw new HttpError(501, 'This store does not support the change feed', {
          code: 'CHANGES_UNSUPPORTED',
        });
      }
      const limit = Math.min(Math.max(Number(req.query.limit) || MAX_LIMIT, 1), MAX_LIMIT);
      const after = req.query.after === undefined ? null : String(req.query.after);
      let afterUpdatedAt = null;
      if (after !== null && after !== '') {
        const parsed = new Date(after);
        if (Number.isNaN(parsed.getTime())) {
          throw new HttpError(400, 'after must be an ISO timestamp', { field: 'after' });
        }
        afterUpdatedAt = parsed.toISOString();
      }
      const afterId = req.query.after_id === undefined ? '' : String(req.query.after_id);

      // Fetch one extra entry to learn has_more without a count query.
      const fetched = await store.listChanges({
        afterUpdatedAt,
        afterId,
        limit: limit + 1,
      });
      const hasMore = fetched.length > limit;
      const changes = fetched.slice(0, limit).map((entry) => ({
        ...entry,
        deleted: Boolean(entry.deleted),
        changed_at: entry.changed_at ?? entry.updated_at ?? null,
      }));
      const last = changes[changes.length - 1];
      res.set('Cache-Control', 'no-store');
      res.json({
        changes,
        has_more: hasMore,
        next_cursor: last
          ? { updated_at: last.changed_at, id: last.id }
          : { updated_at: afterUpdatedAt, id: afterId },
      });
    } catch (error) {
      next(error);
    }
  });

  router.get('/:id', async (req, res, next) => {
    try {
      const id = normaliseUuid(req.params.id);
      const item = await store.getById(id);
      if (!item) throw notFound(`Vault item ${id} not found`);
      res.json({ item });
    } catch (error) {
      next(error);
    }
  });

  router.patch('/:id', async (req, res, next) => {
    try {
      const id = normaliseUuid(req.params.id);
      const patch = normalisePatch(req.body ?? {});
      const item = await store.update(id, patch);
      if (!item) throw notFound(`Vault item ${id} not found`);
      log.info('updated vault item', { id, fields: Object.keys(patch) });
      res.json({ item });
    } catch (error) {
      next(error);
    }
  });

  /**
   * Moves one item to the 30-day trash.
   *
   * Soft delete: the Telegram messages are left in place, so restoring is a flag
   * flip. The payload is only removed by an explicit purge or by the retention
   * sweep once the window has elapsed.
   */
  router.post('/:id/trash', async (req, res, next) => {
    try {
      const id = normaliseUuid(req.params.id);
      if (typeof store.setTrashed !== 'function') {
        throw notFound('This store does not support the trash', { code: 'TRASH_UNSUPPORTED' });
      }
      const item = await store.setTrashed(id, true);
      if (!item) throw notFound(`Vault item ${id} not found`);
      log.info('item moved to trash', { id });
      res.json({ item });
    } catch (error) {
      next(error);
    }
  });

  /** Restores an item from the trash. */
  router.post('/:id/restore', async (req, res, next) => {
    try {
      const id = normaliseUuid(req.params.id);
      if (typeof store.setTrashed !== 'function') {
        throw notFound('This store does not support the trash', { code: 'TRASH_UNSUPPORTED' });
      }
      const item = await store.setTrashed(id, false);
      if (!item) throw notFound(`Vault item ${id} not found`);
      log.info('item restored from trash', { id });
      res.json({ item });
    } catch (error) {
      next(error);
    }
  });

  /**
   * Permanently deletes every expired trashed item.
   *
   * Runs the same path as a normal delete — Telegram messages first, then the
   * row — so a Telegram failure leaves the row in place to be retried rather
   * than orphaning a multi-gigabyte blob.
   *
   * Two-step protocol: call with `?dryRun=1` to get the count, then repeat
   * (with `?force=1` to ignore the 30-day window, as the client's "empty
   * trash" action does) sending that count in the `x-purge-confirm-count`
   * header. A call without a matching count deletes nothing (409), so an
   * unattended cron/script can never purge on its own. An empty trash is a
   * successful no-op and needs no confirmation.
   */
  router.post('/trash/purge', async (req, res, next) => {
    try {
      if (typeof store.listExpiredTrash !== 'function') {
        throw notFound('This store does not support the trash', { code: 'TRASH_UNSUPPORTED' });
      }
      const force = req.query.force === '1' || req.query.force === 'true';
      const expired = [];
      if (force) {
        // Collect every trashed row (offset paging is stable here because
        // nothing is deleted until the collection finishes). A single
        // first-page fetch silently left everything past MAX_LIMIT behind
        // while the client mirrored a full purge locally.
        for (let offset = 0; ; offset += MAX_LIMIT) {
          const page = await store.list({ limit: MAX_LIMIT, offset, trashed: true });
          expired.push(...page);
          if (page.length < MAX_LIMIT) break;
        }
      } else {
        expired.push(...(await store.listExpiredTrash(30)));
      }

      const dryRun = req.query.dryRun === '1' || req.query.dryRun === 'true';
      if (dryRun) {
        // Count-only preview: deletes nothing and needs no confirmation.
        // Step 1 of the two-step purge protocol below.
        res.json({ count: expired.length, purged: 0, force, dryRun: true });
        return;
      }
      if (expired.length > 0) {
        // Step 2: the caller must echo back the exact count from the dry run.
        // A bare POST — the shape a cron job or stray script sends — deletes
        // nothing. On 2026-12-26 an automated purge call deleted 11 trashed
        // items (rows AND their Telegram blobs) with no human in the loop;
        // requiring the count turns any such unattended call into a harmless
        // 409 while the app's confirm-dialog flow keeps working. An empty
        // trash skips the check: a no-op purge stays a successful no-op.
        const provided = req.get('x-purge-confirm-count');
        if (Number(provided) !== expired.length) {
          log.warn('trash purge refused: confirmation count mismatch', {
            expected: expired.length,
            provided: provided ?? null,
            force,
          });
          throw new HttpError(
            409,
            'Refusing to permanently delete trashed items without the dry-run count confirmation',
            { code: 'PURGE_CONFIRMATION_REQUIRED', count: expired.length },
          );
        }
      }

      const purged = [];
      for (const item of expired) {
        const ids = [
          Number(item.tg_message_id),
          item.thumb_message_id ? Number(item.thumb_message_id) : null,
        ].filter((value) => Number.isInteger(value) && value > 0);

        const channelRef = gateway.channelForItem
          ? await gateway.channelForItem(item.channel_id)
          : undefined;
        await gateway.deleteMessages(ids, channelRef);
        await store.remove(item.id);
        purged.push(item.id);
      }

      log.info('trash purged', { count: purged.length, force });
      res.json({ purged: purged.length, ids: purged });
    } catch (error) {
      log.warn('trash purge failed', errorContext(error));
      next(error);
    }
  });

  /**
   * POST /items/reconcile[?dryRun=1]
   *
   * Removes rows whose Telegram message no longer exists.
   *
   * The metadata lives in Supabase and the bytes in Telegram, so deleting a file in the
   * Telegram app left a row that was still listed and failed on every open. This asks
   * Telegram which ids survive and deletes the rows for the rest. Only the row is
   * removed: the bytes are already gone.
   *
   * Safety: if Telegram reports that *every* item is gone, that is far more likely a
   * wrong channel, a lost session or an API hiccup than a user who deleted the whole
   * vault, so nothing is removed and the call fails with 409. The same refusal
   * applies when *most* items look gone (more than half, and more than three)
   * unless `?force=1` is sent — a partially wrong channel map must not
   * silently drop most of the vault's metadata.
   */
  router.post('/reconcile', async (req, res, next) => {
    try {
      const dryRun = req.query.dryRun === '1' || req.query.dryRun === 'true';

      const listAll = async (trashed) => {
        const all = [];
        for (let offset = 0; ; offset += MAX_LIMIT) {
          const page = await store.list({ limit: MAX_LIMIT, offset, trashed });
          all.push(...page);
          if (page.length < MAX_LIMIT) break;
        }
        return all;
      };
      // De-duplicate by id: a store that ignores the `trashed` filter (the file store
      // does) would otherwise return every item twice.
      const byId = new Map();
      for (const item of [...(await listAll(false)), ...(await listAll(true))]) {
        byId.set(item.id, item);
      }
      const items = [...byId.values()];

      // Items can live in different channels, so ask each channel about its own ids.
      const groups = new Map();
      for (const item of items) {
        const ref = gateway.channelForItem ? await gateway.channelForItem(item.channel_id) : undefined;
        const key = ref?.display ?? 'primary';
        if (!groups.has(key)) groups.set(key, { ref, ids: [] });
        groups.get(key).ids.push(Number(item.tg_message_id));
      }
      const alive = new Set();
      for (const { ref, ids } of groups.values()) {
        for (const id of await gateway.existingMessageIds(ids, ref)) alive.add(id);
      }

      const missing = items.filter((item) => !alive.has(Number(item.tg_message_id)));
      const force = req.query.force === '1' || req.query.force === 'true';
      const allGone = items.length > 0 && missing.length === items.length;
      // A partially wrong channel map, or a session that lost access to some
      // channels, reports most — but not all — items gone, which the all-gone
      // guard alone waves through. Refuse bulk removals beyond a small cleanup
      // (more than half the vault, and more than three items) unless the
      // caller explicitly forces it. `?force=1` is an operator action; the
      // app never sends it. The all-gone refusal stands even then.
      const majorityGone = missing.length > 3 && missing.length * 2 > items.length;
      if (allGone || (!force && majorityGone)) {
        log.warn('reconcile refused', {
          checked: items.length,
          missing: missing.length,
          force,
          dryRun,
        });
        throw new HttpError(
          409,
          allGone
            ? 'Telegram reports every item as deleted; refusing to remove them all'
            : 'Telegram reports most items as deleted; refusing bulk removal without force',
          { code: 'RECONCILE_REFUSED', checked: items.length, missing: missing.length },
        );
      }

      const removed = [];
      for (const item of missing) {
        if (!dryRun) await store.remove(item.id);
        removed.push(item.id);
      }
      log.info('reconciled with telegram', { checked: items.length, removed: removed.length, dryRun });
      res.json({ checked: items.length, removed: removed.length, ids: removed, dryRun });
    } catch (error) {
      log.warn('reconcile failed', errorContext(error));
      next(error);
    }
  });

  router.delete('/:id', async (req, res, next) => {
    try {
      const id = normaliseUuid(req.params.id);
      const item = await store.getById(id);
      if (!item) throw notFound(`Vault item ${id} not found`);

      // Telegram first: if the deletes fail we keep the row so the client can
      // retry instead of leaking an orphaned multi-gigabyte blob.
      const ids = [Number(item.tg_message_id), item.thumb_message_id ? Number(item.thumb_message_id) : null]
        .filter((value) => Number.isInteger(value) && value > 0);
      // Multi-channel: an item uploaded while MUSIC pointed at another channel
      // must be deleted from *that* channel, not the current default.
      const channelRef = gateway.channelForItem
        ? await gateway.channelForItem(item.channel_id)
        : undefined;
      const deleted = await gateway.deleteMessages(ids, channelRef);

      const removed = await store.remove(id);
      log.info('deleted vault item', {
        id,
        tgMessageIds: ids,
        telegram: deleted,
        hadRow: Boolean(removed),
      });
      res.json({ deleted: true, id, telegram: deleted });
    } catch (error) {
      log.warn('delete failed', errorContext(error));
      next(error);
    }
  });

  return router;
}
