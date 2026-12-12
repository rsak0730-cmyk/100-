/**
 * GET    /items          - list metadata, newest first (category/folder/tag filters)
 * GET    /items/:id      - fetch a single record
 * PATCH  /items/:id      - virtual re-organisation (never touches Telegram)
 * DELETE /items/:id      - remove Telegram messages + Supabase row
 */
import { Router } from 'express';
import { logger, errorContext } from '../lib/logger.js';
import { notFound } from '../lib/errors.js';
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
   * Intended to be called by a daily cron or by the client's "empty trash"
   * action with `?force=1` to ignore the 30-day window.
   */
  router.post('/trash/purge', async (req, res, next) => {
    try {
      if (typeof store.listExpiredTrash !== 'function') {
        throw notFound('This store does not support the trash', { code: 'TRASH_UNSUPPORTED' });
      }
      const force = req.query.force === '1' || req.query.force === 'true';
      const expired = force
        ? (await store.list({ limit: MAX_LIMIT, trashed: true }))
        : await store.listExpiredTrash(30);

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
