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

      const items = await store.list({ category, folderId, tag, limit, offset });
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

  router.delete('/:id', async (req, res, next) => {
    try {
      const id = normaliseUuid(req.params.id);
      const item = await store.getById(id);
      if (!item) throw notFound(`Vault item ${id} not found`);

      // Telegram first: if the deletes fail we keep the row so the client can
      // retry instead of leaking an orphaned multi-gigabyte blob.
      const ids = [Number(item.tg_message_id), item.thumb_message_id ? Number(item.thumb_message_id) : null]
        .filter((value) => Number.isInteger(value) && value > 0);
      const deleted = await gateway.deleteMessages(ids);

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
