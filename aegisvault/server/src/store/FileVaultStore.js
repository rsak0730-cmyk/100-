/**
 * In-memory metadata store used when Supabase is not configured.
 *
 * This implements exactly the same API surface as SupabaseVaultStore, which
 * makes it useful for:
 *   - `npm run dev` without a Supabase project
 *   - integration tests
 *   - emergency fallback if Supabase is down (data survives until restart)
 *
 * It is intentionally NOT durable: Render free instances lose it on restart.
 */
import { randomUUID } from 'node:crypto';

const CATEGORY_ORDER = ['PHOTOS', 'VIDEOS', 'MUSIC', 'DOCS', 'APKS', 'AUDIO', 'OTHER'];

export class FileVaultStore {
  constructor() {
    /** @type {Map<string, Record<string, unknown>>} */
    this.rows = new Map();
  }

  get kind() {
    return 'memory';
  }

  async list({ category, folderId, tag, limit, offset } = {}) {
    let rows = [...this.rows.values()];
    if (category) rows = rows.filter((row) => row.category === category);
    if (folderId !== undefined) rows = rows.filter((row) => (row.folder_id ?? null) === (folderId ?? null));
    if (tag) rows = rows.filter((row) => Array.isArray(row.tags) && row.tags.includes(tag));
    rows.sort((a, b) => {
      const byDate = new Date(b.created_at) - new Date(a.created_at);
      if (byDate !== 0) return byDate;
      // Stable tiebreak so offset pagination cannot overlap or skip rows
      // that share a timestamp (matches the Postgres ORDER BY).
      return String(b.id).localeCompare(String(a.id));
    });
    const start = offset ?? 0;
    const sliced = rows.slice(start, limit ? start + limit : undefined);
    return sliced.map((row) => ({ ...row }));
  }

  async getById(id) {
    const row = this.rows.get(id);
    return row ? { ...row } : null;
  }

  async getByTelegramMessageId(messageId) {
    const numeric = Number(messageId);
    for (const row of this.rows.values()) {
      if (
        Number(row.tg_message_id) === numeric ||
        (row.thumb_message_id !== null && Number(row.thumb_message_id) === numeric)
      ) {
        return { ...row };
      }
    }
    return null;
  }

  async create(input) {
    const now = new Date().toISOString();
    const row = {
      id: randomUUID(),
      encrypted_name: input.encrypted_name,
      category: CATEGORY_ORDER.includes(input.category) ? input.category : 'OTHER',
      folder_id: input.folder_id ?? null,
      tags: input.tags ?? [],
      mime_type: input.mime_type,
      size_bytes: input.size_bytes,
      iv_hex: input.iv_hex,
      thumb_iv_hex: input.thumb_iv_hex ?? null,
      tg_message_id: input.tg_message_id,
      thumb_message_id: input.thumb_message_id ?? null,
      part_index: input.part_index ?? null,
      total_parts: input.total_parts ?? null,
      channel_id: input.channel_id ?? null,
      created_at: now,
      updated_at: now,
    };
    this.rows.set(row.id, row);
    return { ...row };
  }

  async update(id, patch) {
    const row = this.rows.get(id);
    if (!row) return null;
    const allowed = ['encrypted_name', 'category', 'folder_id', 'tags'];
    for (const key of allowed) {
      if (patch[key] !== undefined) row[key] = patch[key];
    }
    row.updated_at = new Date().toISOString();
    return { ...row };
  }

  async remove(id) {
    const row = this.rows.get(id);
    if (!row) return null;
    this.rows.delete(id);
    return { ...row };
  }

  async stats() {
    const rows = [...this.rows.values()];
    const byCategory = Object.fromEntries(CATEGORY_ORDER.map((c) => [c, 0]));
    let totalBytes = 0;
    for (const row of rows) {
      byCategory[row.category] = (byCategory[row.category] ?? 0) + 1;
      totalBytes += Number(row.size_bytes) || 0;
    }
    return { items: rows.length, totalBytes, byCategory };
  }
}
