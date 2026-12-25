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
    /** @type {Map<string, string>} id -> ISO deleted_at, for the sync change feed. */
    this.tombstones = new Map();
  }

  get kind() {
    return 'memory';
  }

  async list({ category, folderId, tag, limit, offset, trashed = false } = {}) {
    let rows = [...this.rows.values()].filter((row) => Boolean(row.is_trashed) === Boolean(trashed));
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

  async getByTelegramMessageId(messageId, channelId) {
    const numeric = Number(messageId);
    // Telegram message ids are only unique inside one channel, so an exact
    // channel match wins; the unfiltered fallback keeps legacy rows (written
    // before channel_id was recorded) streamable.
    const matches = (row) =>
      Number(row.tg_message_id) === numeric ||
      (row.thumb_message_id !== null &&
        row.thumb_message_id !== undefined &&
        Number(row.thumb_message_id) === numeric);
    const candidates = [...this.rows.values()].filter(matches);
    const scoped = channelId
      ? candidates.filter((row) => (row.channel_id ?? null) === channelId)
      : [];
    const pool = scoped.length > 0 ? scoped : candidates;
    pool.sort((a, b) => {
      const aPrimary = Number(a.tg_message_id) === numeric ? 0 : 1;
      const bPrimary = Number(b.tg_message_id) === numeric ? 0 : 1;
      if (aPrimary !== bPrimary) return aPrimary - bPrimary;
      return new Date(b.created_at) - new Date(a.created_at);
    });
    return pool.length > 0 ? { ...pool[0] } : null;
  }

  async create(input) {
    const now = new Date().toISOString();
    const row = {
      id: input.id ?? randomUUID(),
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
      content_sha256: input.content_sha256 ?? null,
      is_trashed: Boolean(input.is_trashed),
      created_at: now,
      updated_at: now,
    };
    this.rows.set(row.id, row);
    this.tombstones.delete(row.id);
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

  async setTrashed(id, trashed) {
    const row = this.rows.get(id);
    if (!row) return null;
    row.is_trashed = Boolean(trashed);
    row.updated_at = new Date().toISOString();
    return { ...row };
  }

  async listExpiredTrash(olderThanDays = 30) {
    const cutoff = Date.now() - Math.max(0, Math.floor(olderThanDays)) * 86_400_000;
    return [...this.rows.values()]
      .filter((row) => row.is_trashed && new Date(row.updated_at).getTime() < cutoff)
      .sort((a, b) => new Date(a.updated_at) - new Date(b.updated_at))
      .map((row) => ({ ...row }));
  }

  /**
   * One page of the unified change feed: live rows by updated_at plus
   * tombstones by deleted_at, merged and ordered by (changed_at, id) ASC so
   * the client can page with an opaque (timestamp, id) cursor. Entries at
   * exactly the cursor timestamp are included when cursorId is '' (the
   * client's overlap window), otherwise strictly after the cursor pair.
   */
  async listChanges({ afterUpdatedAt = null, afterId = '', limit = 500 } = {}) {
    const afterMs = afterUpdatedAt ? new Date(afterUpdatedAt).getTime() : 0;
    const cursorId = afterId ?? '';
    const after = (ms, id) =>
      ms > afterMs || (ms === afterMs && (cursorId === '' || String(id) > cursorId));
    const entries = [];
    for (const row of this.rows.values()) {
      const ms = new Date(row.updated_at).getTime();
      if (after(ms, row.id)) entries.push({ ...row, changed_at: row.updated_at, deleted: false });
    }
    for (const [id, deletedAt] of this.tombstones) {
      const ms = new Date(deletedAt).getTime();
      if (after(ms, id)) entries.push({ id, deleted: true, changed_at: deletedAt });
    }
    entries.sort((a, b) => {
      const byTime = new Date(a.changed_at) - new Date(b.changed_at);
      return byTime !== 0 ? byTime : String(a.id).localeCompare(String(b.id));
    });
    return entries.slice(0, limit);
  }

  async remove(id) {
    const row = this.rows.get(id);
    if (!row) return null;
    this.rows.delete(id);
    this.tombstones.set(id, new Date().toISOString());
    return { ...row };
  }

  async stats() {
    // Canonical shape (see PostgresVaultStore.stats): live rows only,
    // trashed counted separately, `bytes` aliases totalBytes.
    const rows = [...this.rows.values()];
    const live = rows.filter((row) => !row.is_trashed);
    const byCategory = Object.fromEntries(CATEGORY_ORDER.map((c) => [c, 0]));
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
