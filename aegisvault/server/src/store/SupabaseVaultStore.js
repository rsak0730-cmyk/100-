/**
 * Supabase-backed metadata store. Talks to the `vault_items` table created by
 * schema.sql using the service-role key (server only).
 */
import { logger, errorContext } from '../lib/logger.js';
import { HttpError, notFound, upstream } from '../lib/errors.js';

const log = logger.child({ mod: 'supabase' });
const TABLE = 'vault_items';

export class SupabaseVaultStore {
  /**
   * @param {import('@supabase/supabase-js').SupabaseClient} client
   */
  constructor(client) {
    this.client = client;
  }

  get kind() {
    return 'supabase';
  }

  translate(error, action) {
    const message = error?.message ?? String(error);
    log.error(`supabase ${action} failed`, { ...errorContext(error) });
    // PostgREST codes: 42P01 = missing table, 42501 = permission denied.
    if (error?.code === '42P01') {
      return new HttpError(500, 'Supabase table vault_items is missing. Run schema.sql.', {
        code: 'TABLE_MISSING',
      });
    }
    if (error?.code === '42501') {
      return new HttpError(500, 'Supabase rejected the service role key.', {
        code: 'PERMISSION_DENIED',
      });
    }
    return upstream(`Supabase ${action} failed: ${message}`);
  }

  async list({ category, folderId, tag, limit, offset, trashed = false } = {}) {
    let query = this.client
      .from(TABLE)
      .select('*')
      .eq('is_trashed', Boolean(trashed))
      .order('created_at', { ascending: false })
      .order('id', { ascending: false });
    if (category) query = query.eq('category', category);
    if (folderId !== undefined) {
      query = folderId === null ? query.is('folder_id', null) : query.eq('folder_id', folderId);
    }
    if (tag) query = query.contains('tags', [tag]);
    if (offset) query = query.range(offset, offset + (limit ?? 1000) - 1);
    else if (limit) query = query.limit(limit);

    const { data, error } = await query;
    if (error) throw this.translate(error, 'list');
    return data ?? [];
  }

  async getById(id) {
    const { data, error } = await this.client.from(TABLE).select('*').eq('id', id).maybeSingle();
    if (error) throw this.translate(error, 'getById');
    return data ?? null;
  }

  async getByTelegramMessageId(messageId, channelId) {
    const numeric = Number(messageId);
    if (!Number.isSafeInteger(numeric)) return null;
    // Message ids repeat across channels: prefer an exact channel match and
    // fall back to any row only when the uploads predate channel recording.
    if (channelId) {
      const scoped = await this.client
        .from(TABLE)
        .select('*')
        .or(`tg_message_id.eq.${numeric},thumb_message_id.eq.${numeric}`)
        .eq('channel_id', channelId)
        .order('created_at', { ascending: false })
        .limit(1)
        .maybeSingle();
      if (scoped.error) throw this.translate(scoped.error, 'getByTelegramMessageId');
      if (scoped.data) return scoped.data;
    }
    const { data, error } = await this.client
      .from(TABLE)
      .select('*')
      .or(`tg_message_id.eq.${numeric},thumb_message_id.eq.${numeric}`)
      .order('created_at', { ascending: false })
      .limit(1)
      .maybeSingle();
    if (error) throw this.translate(error, 'getByTelegramMessageId');
    return data ?? null;
  }

  async create(input) {
    const payload = {
      encrypted_name: input.encrypted_name,
      category: input.category,
      folder_id: input.folder_id ?? null,
      tags: input.tags ?? [],
      mime_type: input.mime_type,
      size_bytes: input.size_bytes,
      iv_hex: input.iv_hex,
      thumb_iv_hex: input.thumb_iv_hex ?? null,
      tg_message_id: input.tg_message_id,
      thumb_message_id: input.thumb_message_id ?? null,
    };
    // Split linkage is sent only when present: deployments whose table
    // predates the part_index/total_parts columns (see schema.sql) must keep
    // accepting ordinary unsplit uploads, and PostgREST rejects unknown keys.
    // Pairing/consistency are already validated in routes/upload.js.
    if (input.part_index != null || input.total_parts != null) {
      payload.part_index = input.part_index ?? null;
      payload.total_parts = input.total_parts ?? null;
    }
    // channel_id/content_sha256 ride along the same way on an updated table
    // (schema.sql). A pre-migration table rejects unknown keys, so on that
    // specific error we retry once without them rather than failing every
    // upload on a legacy deployment — the routing fallback (primary channel)
    // already covers rows with a null channel_id.
    if (input.channel_id != null) payload.channel_id = input.channel_id;
    if (input.content_sha256 != null) payload.content_sha256 = input.content_sha256;
    if (input.id) payload.id = input.id;
    let { data, error } = await this.client.from(TABLE).insert(payload).select('*').single();
    if (error && ('channel_id' in payload || 'content_sha256' in payload)) {
      const { channel_id: _c, content_sha256: _s, ...legacyPayload } = payload;
      const retry = await this.client.from(TABLE).insert(legacyPayload).select('*').single();
      if (!retry.error) {
        log.warn('vault_items predates channel/content columns; inserted without them', {
          code: error.code,
        });
        data = retry.data;
        error = null;
      }
    }
    if (error) throw this.translate(error, 'insert');
    if (!data) throw upstream('Supabase insert returned no row');
    log.info('inserted vault item', { id: data.id, category: data.category });
    return data;
  }

  async setTrashed(id, trashed) {
    const { data, error } = await this.client
      .from(TABLE)
      .update({ is_trashed: Boolean(trashed), updated_at: new Date().toISOString() })
      .eq('id', id)
      .select('*')
      .maybeSingle();
    if (error) throw this.translate(error, 'setTrashed');
    return data ?? null;
  }

  async listExpiredTrash(olderThanDays = 30) {
    const cutoff = new Date(
      Date.now() - Math.max(0, Math.floor(olderThanDays)) * 86_400_000,
    ).toISOString();
    const { data, error } = await this.client
      .from(TABLE)
      .select('*')
      .eq('is_trashed', true)
      .lt('updated_at', cutoff)
      .order('updated_at', { ascending: true });
    if (error) throw this.translate(error, 'listExpiredTrash');
    return data ?? [];
  }

  /**
   * Unified change feed (see FileVaultStore.listChanges). Tombstones live in
   * `vault_tombstones`; a deployment without that table still returns item
   * changes (deletions then rely on reconcile), never an error.
   */
  async listChanges({ afterUpdatedAt = null, afterId = '', limit = 500 } = {}) {
    const afterIso = afterUpdatedAt ?? '1970-01-01T00:00:00.000Z';
    const cursorId = afterId ?? '';
    const orFilter =
      cursorId === ''
        ? `updated_at.gte.${afterIso}`
        : `updated_at.gt.${afterIso},and(updated_at.eq.${afterIso},id.gt.${cursorId})`;
    const itemsQuery = this.client
      .from(TABLE)
      .select('*')
      .or(orFilter)
      .order('updated_at', { ascending: true })
      .order('id', { ascending: true })
      .limit(limit);
    const { data: items, error } = await itemsQuery;
    if (error) throw this.translate(error, 'listChanges');
    const entries = (items ?? []).map((row) => ({
      ...row,
      changed_at: row.updated_at,
      deleted: false,
    }));

    const tombOr =
      cursorId === ''
        ? `deleted_at.gte.${afterIso}`
        : `deleted_at.gt.${afterIso},and(deleted_at.eq.${afterIso},id.gt.${cursorId})`;
    const { data: tombs, error: tombError } = await this.client
      .from('vault_tombstones')
      .select('id, deleted_at')
      .or(tombOr)
      .order('deleted_at', { ascending: true })
      .order('id', { ascending: true })
      .limit(limit);
    if (tombError) {
      log.warn('vault_tombstones unavailable; change feed without deletions', {
        code: tombError.code,
      });
    } else {
      for (const t of tombs ?? []) {
        entries.push({ id: t.id, deleted: true, changed_at: t.deleted_at });
      }
    }
    entries.sort((a, b) => {
      const byTime = new Date(a.changed_at) - new Date(b.changed_at);
      return byTime !== 0 ? byTime : String(a.id).localeCompare(String(b.id));
    });
    return entries.slice(0, limit);
  }

  async update(id, patch) {
    const { data, error } = await this.client
      .from(TABLE)
      .update({ ...patch, updated_at: new Date().toISOString() })
      .eq('id', id)
      .select('*')
      .maybeSingle();
    if (error) throw this.translate(error, 'update');
    if (!data) throw notFound(`Vault item ${id} not found`);
    return data;
  }

  async remove(id) {
    const { data, error } = await this.client
      .from(TABLE)
      .delete()
      .eq('id', id)
      .select('*')
      .maybeSingle();
    if (error) throw this.translate(error, 'delete');
    if (data) {
      // Best effort: a missing tombstones table must not fail the delete
      // (the row is already gone); the change feed degrades to reconcile.
      const { error: tombError } = await this.client
        .from('vault_tombstones')
        .upsert({ id, deleted_at: new Date().toISOString() });
      if (tombError) {
        log.warn('could not record tombstone', { id, code: tombError.code });
      }
    }
    return data ?? null;
  }

  async stats() {
    // Canonical shape (see PostgresVaultStore.stats): live rows only,
    // trashed counted separately, `bytes` aliases totalBytes. Pre-migration
    // tables have no is_trashed column; retry without it (all rows live).
    let { data, error } = await this.client
      .from(TABLE)
      .select('category, size_bytes, is_trashed');
    if (error) {
      ({ data, error } = await this.client.from(TABLE).select('category, size_bytes'));
    }
    if (error) throw this.translate(error, 'stats');
    const rows = data ?? [];
    const live = rows.filter((row) => !row.is_trashed);
    const byCategory = {};
    let totalBytes = 0;
    for (const row of live) {
      byCategory[row.category] = (byCategory[row.category] ?? 0) + 1;
      totalBytes += Number(row.size_bytes) || 0;
    }
    return {
      items: live.length,
      totalBytes,
      bytes: totalBytes,
      byCategory,
      trashed: rows.length - live.length,
    };
  }
}
