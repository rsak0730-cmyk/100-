/**
 * Dedicated storage for the encrypted master-key backup envelope.
 *
 * This is the authoritative home for the envelope (Phase 1 revision): a
 * single-owner record in Postgres, written transactionally. The Telegram
 * primary-channel copy the route also maintains is a durability fallback —
 * it survives a lost database, while this record survives wrong channel
 * configuration and doesn't depend on Telegram at restore time.
 *
 * Rotation semantics (the transactional-migration requirement):
 *   - The table holds exactly one row (id = 1).
 *   - `put` runs in one transaction: the current envelope moves to the
 *     `prev_*` columns and the new envelope becomes current, in the same
 *     commit. There is no observable state with neither, or with a torn
 *     current/previous pair.
 *   - Re-putting the identical bytes (same SHA-256) is a no-op rotation:
 *     `version` does not advance and `prev_*` is left untouched, so client
 *     retries cannot evict the last-known-good previous envelope.
 *   - Only the newest two envelopes are retained. A third upload replaces
 *     `prev_*`; the client re-uploads a fresh envelope after any successful
 *     restore, so two generations of redundancy is the working set.
 *
 * The server still cannot read these bytes: they are the client-built
 * AES-256-GCM envelope, stored opaquely like every other vault payload.
 *
 * Selection mirrors the vault store: Postgres when `DATABASE_URL` is
 * configured, otherwise an in-memory store (loud at boot, lost on restart).
 * The Postgres pool is opened lazily on first use so app construction stays
 * synchronous in tests.
 */
import { logger } from '../lib/logger.js';

const log = logger.child({ mod: 'key-backup-store' });

/** Idempotent DDL, run lazily on first access (mirrors the vault store). */
export const KEY_BACKUP_TABLE_DDL = `
CREATE TABLE IF NOT EXISTS vault_key_backup (
  id                        integer PRIMARY KEY,
  envelope                  bytea       NOT NULL,
  sha256                    text        NOT NULL,
  created_at                timestamptz NOT NULL DEFAULT now(),
  version                   integer     NOT NULL DEFAULT 1,
  telegram_message_id       bigint,
  prev_envelope             bytea,
  prev_sha256               text,
  prev_created_at           timestamptz,
  prev_version              integer,
  prev_telegram_message_id  bigint,
  updated_at                timestamptz NOT NULL DEFAULT now()
)`;

/**
 * A stored envelope plus its public metadata. `bytes` is always a private
 * copy: callers may mutate what they receive without corrupting the store.
 *
 * @typedef {{ bytes: Buffer, sha256: string, createdAt: string,
 *             version: number, telegramMessageId: number|null }} KeyBackupRecord
 */

/** Defensive copy so callers can never mutate stored state by reference. */
function copyRecord(record) {
  if (!record) return null;
  return { ...record, bytes: Buffer.from(record.bytes) };
}

/**
 * In-memory store: same contract, no persistence. Used when no DATABASE_URL
 * is configured (local development and tests).
 */
export function createMemoryKeyBackupStore() {
  let current = null;
  let previous = null;
  let counter = 0;

  return {
    kind: 'memory',

    /**
     * @param {Buffer} bytes
     * @param {string} sha256 hex digest of `bytes` (computed by the route)
     * @param {number|null} telegramMessageId channel copy id, when known
     * @returns {Promise<{ record: KeyBackupRecord, rotated: boolean }>}
     */
    async put(bytes, sha256, telegramMessageId = null) {
      if (current && current.sha256 === sha256) {
        // Idempotent retry: keep the newest channel copy id, rotate nothing.
        if (telegramMessageId != null) current.telegramMessageId = telegramMessageId;
        return { record: copyRecord(current), rotated: false };
      }
      previous = current;
      counter += 1;
      current = {
        bytes: Buffer.from(bytes),
        sha256,
        createdAt: new Date().toISOString(),
        version: counter,
        telegramMessageId,
      };
      return { record: copyRecord(current), rotated: true };
    },

    async getCurrent() {
      return copyRecord(current);
    },

    async getPrevious() {
      return copyRecord(previous);
    },
  };
}

/** Maps a `vault_key_backup` row (current or prev_* columns) to a record. */
function rowToRecord(row, prefix = '') {
  const bytes = row[`${prefix}envelope`];
  if (!bytes) return null;
  const createdAt = row[`${prefix}created_at`];
  const telegramId = row[`${prefix}telegram_message_id`];
  return {
    bytes: Buffer.from(bytes),
    sha256: row[`${prefix}sha256`],
    createdAt: createdAt instanceof Date ? createdAt.toISOString() : String(createdAt),
    version: Number(row[`${prefix}version`] ?? 0),
    // pg returns BIGINT as a string; message ids fit safely in a double.
    telegramMessageId: telegramId == null ? null : Number(telegramId),
  };
}

/**
 * Postgres store. Rotation happens inside one transaction with the row
 * locked (`SELECT ... FOR UPDATE`), so concurrent uploads serialize instead
 * of interleaving current/previous.
 *
 * @param {import('pg').Pool} pool
 */
export function createPostgresKeyBackupStore(pool) {
  let schemaPromise = null;
  const ensureSchema = () => {
    schemaPromise ??= pool.query(KEY_BACKUP_TABLE_DDL).then(() => undefined);
    return schemaPromise;
  };

  return {
    kind: 'postgres',

    async put(bytes, sha256, telegramMessageId = null) {
      await ensureSchema();
      const client = await pool.connect();
      try {
        await client.query('BEGIN');
        const { rows } = await client.query(
          'SELECT * FROM vault_key_backup WHERE id = 1 FOR UPDATE',
        );
        const now = new Date();

        if (rows.length === 0) {
          await client.query(
            `INSERT INTO vault_key_backup
               (id, envelope, sha256, created_at, version, telegram_message_id, updated_at)
             VALUES (1, $1, $2, $3, 1, $4, $3)`,
            [bytes, sha256, now, telegramMessageId],
          );
          await client.query('COMMIT');
          return {
            record: {
              bytes: Buffer.from(bytes),
              sha256,
              createdAt: now.toISOString(),
              version: 1,
              telegramMessageId,
            },
            rotated: true,
          };
        }

        const currentRow = rows[0];
        if (currentRow.sha256 === sha256) {
          if (
            telegramMessageId != null &&
            (currentRow.telegram_message_id == null ||
              String(currentRow.telegram_message_id) !== String(telegramMessageId))
          ) {
            await client.query(
              'UPDATE vault_key_backup SET telegram_message_id = $1, updated_at = now() WHERE id = 1',
              [telegramMessageId],
            );
          }
          await client.query('COMMIT');
          return { record: rowToRecord(currentRow), rotated: false };
        }

        await client.query(
          `UPDATE vault_key_backup SET
             prev_envelope = envelope,
             prev_sha256 = sha256,
             prev_created_at = created_at,
             prev_version = version,
             prev_telegram_message_id = telegram_message_id,
             envelope = $1,
             sha256 = $2,
             created_at = $3,
             version = version + 1,
             telegram_message_id = $4,
             updated_at = now()
           WHERE id = 1`,
          [bytes, sha256, now, telegramMessageId],
        );
        await client.query('COMMIT');
        return {
          record: {
            bytes: Buffer.from(bytes),
            sha256,
            createdAt: now.toISOString(),
            version: Number(currentRow.version) + 1,
            telegramMessageId,
          },
          rotated: true,
        };
      } catch (error) {
        await client.query('ROLLBACK').catch(() => {});
        throw error;
      } finally {
        client.release();
      }
    },

    async getCurrent() {
      await ensureSchema();
      const { rows } = await pool.query('SELECT * FROM vault_key_backup WHERE id = 1');
      return rows.length ? rowToRecord(rows[0]) : null;
    },

    async getPrevious() {
      await ensureSchema();
      const { rows } = await pool.query('SELECT * FROM vault_key_backup WHERE id = 1');
      return rows.length ? rowToRecord(rows[0], 'prev_') : null;
    },
  };
}

/**
 * Chooses the implementation from config, mirroring `createStore`: Postgres
 * when `DATABASE_URL` is set, in-memory otherwise. The pool connects lazily
 * on first use so constructing the store never blocks app startup.
 *
 * @param {ReturnType<import('../config.js').getConfig>} config
 */
export function createKeyBackupStore(config) {
  const databaseUrl = config?.database?.url ?? '';
  if (!databaseUrl) {
    return createMemoryKeyBackupStore();
  }

  let storePromise = null;
  const getStore = () => {
    storePromise ??= (async () => {
      const { connectPool } = await import('../db.js');
      const pool = await connectPool(databaseUrl);
      log.info('using PostgreSQL master-key backup record', { provider: 'pg' });
      return createPostgresKeyBackupStore(pool);
    })();
    return storePromise;
  };

  return {
    kind: 'postgres-lazy',
    async put(bytes, sha256, telegramMessageId) {
      return (await getStore()).put(bytes, sha256, telegramMessageId);
    },
    async getCurrent() {
      return (await getStore()).getCurrent();
    },
    async getPrevious() {
      return (await getStore()).getPrevious();
    },
  };
}
