/**
 * PostgreSQL-backed metadata store (Supabase, or any Postgres).
 *
 * The bridge is meant to be deployable with zero manual SQL: connecting a Render
 * blueprint and pasting the Supabase connection string must be the whole setup.
 * This store therefore owns its own schema and creates it on boot:
 *
 *   CREATE TABLE IF NOT EXISTS vault_items ...
 *   CREATE INDEX IF NOT EXISTS ... ON vault_items (category)
 *   CREATE INDEX IF NOT EXISTS ... ON vault_items (folder_id)
 *
 * Both statements are idempotent, so repeated cold starts on Render's free tier
 * are a no-op rather than an error.
 *
 * Why `pg` and not supabase-js: the bridge only needs four verbs over one table,
 * and `pg` keeps the whole thing to a single pooled connection string with no
 * PostgREST in the path. It also means the DDL can run in the same transaction
 * as the sanity check, so a misconfigured database fails at boot instead of on
 * the first upload.
 *
 * The column set matches exactly what the Android client's `VaultItemDto`
 * deserialises. `tags` is `text[]`, which node-postgres maps to a JS array
 * without extra parsing.
 */
import { logger, errorContext } from '../lib/logger.js';
import { HttpError, notFound, upstream } from '../lib/errors.js';

const log = logger.child({ mod: 'postgres' });
const TABLE = 'vault_items';

/**
 * The schema.
 *
 * Idempotent by construction: `IF NOT EXISTS` everywhere, and the table is
 * created before its indexes. Kept as a single string so it can be asserted on
 * in tests and replayed by hand if someone prefers to run it in the Supabase SQL
 * editor.
 *
 * `created_at`/`updated_at` are `timestamptz` so the client's `Instant.parse`
 * keeps working; the route serialises them as ISO-8601 strings.
 */
export const SCHEMA_SQL = `
CREATE TABLE IF NOT EXISTS ${TABLE} (
  id                uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  encrypted_name    text        NOT NULL,
  category          text        NOT NULL DEFAULT 'OTHER',
  folder_id         text,
  tags              text[]      NOT NULL DEFAULT '{}',
  mime_type         text        NOT NULL DEFAULT 'application/octet-stream',
  size_bytes        bigint      NOT NULL DEFAULT 0,
  iv_hex            text        NOT NULL DEFAULT '',
  thumb_iv_hex      text,
  tg_message_id     bigint      NOT NULL,
  thumb_message_id  bigint,
  channel_id        text,
  content_sha256    text,
  part_index        integer,
  total_parts       integer,
  is_trashed        boolean     NOT NULL DEFAULT false,
  created_at        timestamptz NOT NULL DEFAULT now(),
  updated_at        timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_vault_items_category   ON ${TABLE} (category);
CREATE INDEX IF NOT EXISTS idx_vault_items_folder_id  ON ${TABLE} (folder_id);
CREATE INDEX IF NOT EXISTS idx_vault_items_created_at ON ${TABLE} (created_at DESC);
CREATE UNIQUE INDEX IF NOT EXISTS idx_vault_items_tg_message_id ON ${TABLE} (tg_message_id);
CREATE INDEX IF NOT EXISTS idx_vault_items_trashed ON ${TABLE} (is_trashed) WHERE is_trashed;
--
-- CREATE TABLE IF NOT EXISTS is a no-op on an existing table, so a deployment
-- created by an earlier build never receives the newer columns. These ALTERs
-- make the schema self-healing on upgrade as well as on first install.
ALTER TABLE ${TABLE} ADD COLUMN IF NOT EXISTS channel_id     text;
ALTER TABLE ${TABLE} ADD COLUMN IF NOT EXISTS content_sha256 text;
ALTER TABLE ${TABLE} ADD COLUMN IF NOT EXISTS part_index     integer;
ALTER TABLE ${TABLE} ADD COLUMN IF NOT EXISTS total_parts    integer;
ALTER TABLE ${TABLE} ADD COLUMN IF NOT EXISTS is_trashed     boolean NOT NULL DEFAULT false;
`;

/** Column order used by inserts, so values and placeholders cannot drift. */
const INSERT_COLUMNS = [
  'encrypted_name',
  'category',
  'folder_id',
  'tags',
  'mime_type',
  'size_bytes',
  'iv_hex',
  'thumb_iv_hex',
  'tg_message_id',
  'thumb_message_id',
  'channel_id',
  'content_sha256',
  'part_index',
  'total_parts',
];

/** Columns PATCH /items/:id is allowed to touch. */
const PATCHABLE = ['encrypted_name', 'category', 'folder_id', 'tags'];

export class PostgresVaultStore {
  /**
   * @param {import('pg').Pool} pool
   * @param {{ schema?: string }} [options]
   */
  constructor(pool, { schema = SCHEMA_SQL } = {}) {
    this.pool = pool;
    this.schemaSql = schema;
    this.migrated = false;
  }

  get kind() {
    return 'postgres';
  }

  /**
   * Runs the DDL. Called from boot *and* lazily from every query path, so a
   * cold start whose schema step was interrupted still heals itself.
   */
  async migrate() {
    if (this.migrated) return;
    try {
      await this.pool.query(this.schemaSql);
      this.migrated = true;
      log.info('postgres schema ready', { table: TABLE });
    } catch (error) {
      log.error('postgres schema creation failed', { ...errorContext(error) });
      throw new HttpError(
        500,
        'Could not create the vault_items table. Check that DATABASE_URL points at ' +
          'a database this role may write to, and that the connection string includes ' +
          '`?sslmode=require` for Supabase.',
        { code: 'SCHEMA_FAILED' },
      );
    }
  }

  /** Maps a driver error to an HTTP error the client already knows how to read. */
  translate(error, action) {
    const message = error?.message ?? String(error);
    log.error(`postgres ${action} failed`, { ...errorContext(error) });
    // 42P01 = undefined_table, 42501 = insufficient_privilege.
    if (error?.code === '42P01') {
      this.migrated = false;
      return new HttpError(500, 'The vault_items table is missing and could not be created.', {
        code: 'TABLE_MISSING',
      });
    }
    if (error?.code === '42501') {
      return new HttpError(500, 'The database role may not write to vault_items.', {
        code: 'PERMISSION_DENIED',
      });
    }
    if (error?.code === '23505') {
      return new HttpError(409, 'That Telegram message is already indexed.', {
        code: 'DUPLICATE_MESSAGE',
      });
    }
    return upstream(`Postgres ${action} failed: ${message}`);
  }

  /** Serialises a row into the exact JSON shape the Android client expects. */
  toWire(row) {
    if (!row) return null;
    return {
      id: row.id,
      encrypted_name: row.encrypted_name,
      category: row.category,
      folder_id: row.folder_id ?? null,
      tags: Array.isArray(row.tags) ? row.tags : [],
      mime_type: row.mime_type,
      // bigint arrives as a string from node-postgres only when configured to;
      // by default it is a JS number. Normalise so the client's Long parse is
      // never fed "12345" as a string.
      size_bytes: Number(row.size_bytes),
      iv_hex: row.iv_hex,
      thumb_iv_hex: row.thumb_iv_hex ?? null,
      tg_message_id: Number(row.tg_message_id),
      thumb_message_id:
        row.thumb_message_id === null || row.thumb_message_id === undefined
          ? null
          : Number(row.thumb_message_id),
      channel_id: row.channel_id ?? null,
      content_sha256: row.content_sha256 ?? null,
      part_index: row.part_index ?? null,
      total_parts: row.total_parts ?? null,
      is_trashed: Boolean(row.is_trashed),
      created_at: row.created_at instanceof Date ? row.created_at.toISOString() : row.created_at,
      updated_at: row.updated_at instanceof Date ? row.updated_at.toISOString() : row.updated_at,
    };
  }

  async list({ category, folderId, tag, limit, offset, trashed = false } = {}) {
    await this.migrate();
    const where = [];
    const values = [];

    // Trash is a separate view, never a mixed one: the vault list must not show
    // items the user believes they deleted, and the trash must not be polluted
    // by live items.
    where.push(trashed ? 'is_trashed = true' : 'is_trashed = false');

    // Every predicate pushes its parameter first, so the placeholder index is
    // always just `values.length` and the list can be built in one pass.
    if (category) {
      values.push(category);
      where.push(`category = $${values.length}`);
    }
    if (folderId !== undefined) {
      if (folderId === null) {
        where.push('folder_id IS NULL');
      } else {
        values.push(folderId);
        where.push(`folder_id = $${values.length}`);
      }
    }
    if (tag) {
      values.push(tag);
      // `= ANY(tags)` is the array-membership form; PostgREST's `.contains()`
      // equivalent, without needing a GIN index for a table this size.
      where.push(`$${values.length} = ANY(tags)`);
    }

    let sql =
      `SELECT * FROM ${TABLE}` +
      (where.length ? ` WHERE ${where.join(' AND ')}` : '') +
      // id tiebreak: offset pagination over equal timestamps must be stable,
      // or pages overlap and the client's full-sync snapshot loses rows.
      ' ORDER BY created_at DESC, id DESC';

    if (Number.isInteger(limit) && limit > 0) {
      values.push(limit);
      sql += ` LIMIT $${values.length}`;
    }
    if (Number.isInteger(offset) && offset > 0) {
      values.push(offset);
      sql += ` OFFSET $${values.length}`;
    }

    try {
      const { rows } = await this.pool.query(sql, values);
      return rows.map((row) => this.toWire(row));
    } catch (error) {
      throw this.translate(error, 'list');
    }
  }

  /**
   * Moves an item to the trash, or restores it.
   *
   * Soft delete exists so "delete" is undoable for 30 days without keeping the
   * payload in Postgres: the Telegram messages stay put, and a purge after the
   * window is what actually removes them. Anything else would either leak
   * multi-gigabyte blobs forever or make an accidental tap unrecoverable.
   *
   * @param {string} id
   * @param {boolean} trashed
   * @returns {Promise<object | null>} the updated row, or null when not found
   */
  async setTrashed(id, trashed) {
    await this.migrate();
    try {
      const { rows } = await this.pool.query(
        `UPDATE ${TABLE} SET is_trashed = $2, updated_at = now() WHERE id = $1 RETURNING *`,
        [id, Boolean(trashed)],
      );
      return this.toWire(rows[0]);
    } catch (error) {
      throw this.translate(error, 'setTrashed');
    }
  }

  /**
   * Items whose 30-day trash window has expired.
   *
   * Compared against `updated_at`, which `setTrashed` stamps on the way into the
   * trash, so the clock starts when the user deleted rather than when they
   * uploaded.
   *
   * @param {number} olderThanDays
   */
  async listExpiredTrash(olderThanDays = 30) {
    await this.migrate();
    try {
      const { rows } = await this.pool.query(
        `SELECT * FROM ${TABLE}
          WHERE is_trashed = true
            AND updated_at < now() - ($1 || ' days')::interval
          ORDER BY updated_at ASC`,
        [String(Math.max(0, Math.floor(olderThanDays)))],
      );
      return rows.map((row) => this.toWire(row));
    } catch (error) {
      throw this.translate(error, 'listExpiredTrash');
    }
  }

  async getById(id) {
    await this.migrate();
    try {
      const { rows } = await this.pool.query(`SELECT * FROM ${TABLE} WHERE id = $1 LIMIT 1`, [id]);
      return this.toWire(rows[0]);
    } catch (error) {
      throw this.translate(error, 'getById');
    }
  }

  /**
   * Looks a row up by Telegram message id.
   *
   * The stream route uses this to answer with the real mime type so ExoPlayer
   * can pick a decoder; a missing row is not fatal there.
   */
  async getByTelegramMessageId(messageId) {
    await this.migrate();
    try {
      const { rows } = await this.pool.query(
        `SELECT * FROM ${TABLE} WHERE tg_message_id = $1 LIMIT 1`,
        [messageId],
      );
      return this.toWire(rows[0]);
    } catch (error) {
      throw this.translate(error, 'getByTelegramMessageId');
    }
  }

  /**
   * Inserts a freshly uploaded item.
   *
   * The caller supplies `id` when the device generated one; otherwise Postgres
   * fills it from `gen_random_uuid()`. `ON CONFLICT DO NOTHING` + a follow-up
   * select keeps a retried upload from producing a 500 when Telegram already
   * accepted the message.
   */
  async create(input) {
    await this.migrate();
    const values = INSERT_COLUMNS.map((column) => {
      const value = input[column];
      if (column === 'tags') return Array.isArray(value) ? value : [];
      if (value === undefined) return null;
      return value;
    });

    const placeholders = INSERT_COLUMNS.map((_, index) => `$${index + 1}`);
    const columns = [...INSERT_COLUMNS];
    if (input.id) {
      columns.unshift('id');
      values.unshift(input.id);
      placeholders.unshift('$1');
      // Re-number the rest after the prepended id.
      for (let i = 1; i < placeholders.length; i += 1) placeholders[i] = `$${i + 1}`;
    }

    const sql =
      `INSERT INTO ${TABLE} (${columns.join(', ')}) ` +
      `VALUES (${placeholders.join(', ')}) ` +
      'ON CONFLICT (tg_message_id) DO NOTHING ' +
      'RETURNING *';

    try {
      const { rows } = await this.pool.query(sql, values);
      if (rows.length > 0) return this.toWire(rows[0]);
      // Conflict: somebody already indexed this Telegram message.
      const existing = await this.getByTelegramMessageId(input.tg_message_id);
      if (existing) return existing;
      throw upstream('Insert conflicted but the row could not be read back');
    } catch (error) {
      if (error instanceof HttpError) throw error;
      throw this.translate(error, 'create');
    }
  }

  async update(id, patch) {
    await this.migrate();
    const assignments = [];
    const values = [];

    for (const column of PATCHABLE) {
      if (!Object.prototype.hasOwnProperty.call(patch, column)) continue;
      values.push(column === 'tags' ? patch[column] ?? [] : patch[column]);
      assignments.push(`${column} = $${values.length}`);
    }
    if (assignments.length === 0) {
      return this.getById(id);
    }
    assignments.push('updated_at = now()');

    values.push(id);
    const sql =
      `UPDATE ${TABLE} SET ${assignments.join(', ')} ` +
      `WHERE id = $${values.length} RETURNING *`;

    try {
      const { rows } = await this.pool.query(sql, values);
      if (rows.length === 0) throw notFound(`No vault item with id ${id}`);
      return this.toWire(rows[0]);
    } catch (error) {
      if (error instanceof HttpError) throw error;
      throw this.translate(error, 'update');
    }
  }

  async remove(id) {
    await this.migrate();
    try {
      const { rows } = await this.pool.query(
        `DELETE FROM ${TABLE} WHERE id = $1 RETURNING *`,
        [id],
      );
      if (rows.length === 0) throw notFound(`No vault item with id ${id}`);
      return this.toWire(rows[0]);
    } catch (error) {
      if (error instanceof HttpError) throw error;
      throw this.translate(error, 'remove');
    }
  }

  async stats() {
    await this.migrate();
    try {
      const { rows } = await this.pool.query(
        `SELECT COUNT(*)::int AS items, COALESCE(SUM(size_bytes), 0)::bigint AS bytes FROM ${TABLE}`,
      );
      const row = rows[0] ?? {};
      return { items: Number(row.items ?? 0), bytes: Number(row.bytes ?? 0) };
    } catch (error) {
      throw this.translate(error, 'stats');
    }
  }

  async close() {
    await this.pool.end().catch(() => {});
  }
}
