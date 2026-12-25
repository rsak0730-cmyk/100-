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

  async list({ category, folderId, tag, limit, offset } = {}) {
    let query = this.client
      .from(TABLE)
      .select('*')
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

  async getByTelegramMessageId(messageId) {
    const numeric = Number(messageId);
    if (!Number.isSafeInteger(numeric)) return null;
    const { data, error } = await this.client
      .from(TABLE)
      .select('*')
      .or(`tg_message_id.eq.${numeric},thumb_message_id.eq.${numeric}`)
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
    const { data, error } = await this.client
      .from(TABLE)
      .insert(payload)
      .select('*')
      .single();
    if (error) throw this.translate(error, 'insert');
    if (!data) throw upstream('Supabase insert returned no row');
    log.info('inserted vault item', { id: data.id, category: data.category });
    return data;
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
    return data ?? null;
  }

  async stats() {
    const { data, error } = await this.client.from(TABLE).select('category, size_bytes');
    if (error) throw this.translate(error, 'stats');
    const rows = data ?? [];
    const byCategory = {};
    let totalBytes = 0;
    for (const row of rows) {
      byCategory[row.category] = (byCategory[row.category] ?? 0) + 1;
      totalBytes += Number(row.size_bytes) || 0;
    }
    return { items: rows.length, totalBytes, byCategory };
  }
}
