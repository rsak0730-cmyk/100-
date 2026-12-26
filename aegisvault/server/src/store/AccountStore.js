/**
 * Account + session storage for Firebase-backed sign-in (Batch 2).
 *
 * Identity rules enforced here:
 *  - Accounts are keyed by the VERIFIED Firebase UID only. Email is stored
 *    as a contact attribute from the verified claims, never used as a
 *    lookup key, and two UIDs sharing an email stay two accounts (no
 *    auto-merge by email match; explicit linking is a later, Admin-SDK
 *    operation).
 *  - Session tokens are stored only as SHA-256 hashes. The raw access /
 *    refresh tokens exist solely in the client that received them.
 *  - Refresh rotation keeps the previous refresh hash on the row: if a
 *    rotated-out token is ever presented again (theft/replay signal), the
 *    session service revokes every session for the account.
 *
 * Selection mirrors the other stores: Postgres when DATABASE_URL is set,
 * otherwise an in-memory store (loud at boot, lost on restart). The pool
 * connects lazily so app construction stays synchronous in tests.
 */
import { createHash, randomUUID } from 'node:crypto';
import { logger } from '../lib/logger.js';

const log = logger.child({ mod: 'account-store' });

export function hashToken(token) {
  return createHash('sha256').update(String(token), 'utf8').digest('hex');
}

export const ACCOUNT_TABLE_DDL = `
CREATE TABLE IF NOT EXISTS vault_accounts (
  id                        text PRIMARY KEY,
  firebase_uid              text NOT NULL UNIQUE,
  email                     text,
  email_verified            boolean NOT NULL DEFAULT false,
  providers                 text NOT NULL DEFAULT '[]',
  status                    text NOT NULL DEFAULT 'active',
  quota_bytes               bigint,
  recovery_envelope_ref     text,
  recovery_envelope_sha256  text,
  created_at                timestamptz NOT NULL DEFAULT now(),
  last_login_at             timestamptz NOT NULL DEFAULT now()
)`;

export const SESSION_TABLE_DDL = `
CREATE TABLE IF NOT EXISTS vault_sessions (
  id                text PRIMARY KEY,
  account_id        text NOT NULL,
  access_hash       text NOT NULL,
  refresh_hash      text NOT NULL,
  prev_refresh_hash text,
  refresh_rotated_at timestamptz,
  prev_refresh_hashes text,
  device_label      text,
  created_at        timestamptz NOT NULL DEFAULT now(),
  access_expires_at timestamptz NOT NULL,
  refresh_expires_at timestamptz NOT NULL,
  last_used_at      timestamptz NOT NULL DEFAULT now(),
  revoked_at        timestamptz
)`;

// Existing deployments created the table before refresh_rotated_at existed;
// CREATE TABLE IF NOT EXISTS alone would never add it, so migrate in place.
const SESSION_ROTATED_AT_DDL =
  'ALTER TABLE vault_sessions ADD COLUMN IF NOT EXISTS refresh_rotated_at timestamptz';
const SESSION_PREV_HASHES_DDL =
  'ALTER TABLE vault_sessions ADD COLUMN IF NOT EXISTS prev_refresh_hashes text';

const SESSION_INDEX_DDL =
  'CREATE INDEX IF NOT EXISTS vault_sessions_account_idx ON vault_sessions (account_id)';
const SESSION_ACCESS_INDEX_DDL =
  'CREATE INDEX IF NOT EXISTS vault_sessions_access_hash_idx ON vault_sessions (access_hash)';
const SESSION_REFRESH_INDEX_DDL =
  'CREATE INDEX IF NOT EXISTS vault_sessions_refresh_hash_idx ON vault_sessions (refresh_hash)';

function copyAccount(a) {
  return a ? { ...a, providers: [...a.providers] } : null;
}
function copySession(s) {
  return s ? { ...s } : null;
}

function accountRowToRecord(row) {
  if (!row) return null;
  let providers = [];
  try {
    providers = JSON.parse(row.providers ?? '[]');
  } catch {
    providers = [];
  }
  return {
    id: row.id,
    firebaseUid: row.firebase_uid,
    email: row.email ?? null,
    emailVerified: row.email_verified === true,
    providers,
    status: row.status,
    quotaBytes: row.quota_bytes === null || row.quota_bytes === undefined ? null : Number(row.quota_bytes),
    recoveryEnvelopeRef: row.recovery_envelope_ref ?? null,
    recoveryEnvelopeSha256: row.recovery_envelope_sha256 ?? null,
    createdAt: row.created_at instanceof Date ? row.created_at.toISOString() : String(row.created_at),
    lastLoginAt: row.last_login_at instanceof Date ? row.last_login_at.toISOString() : String(row.last_login_at),
  };
}

function sessionRowToRecord(row) {
  if (!row) return null;
  const iso = (v) => (v === null || v === undefined ? null : v instanceof Date ? v.toISOString() : String(v));
  return {
    id: row.id,
    accountId: row.account_id,
    accessHash: row.access_hash,
    refreshHash: row.refresh_hash,
    prevRefreshHash: row.prev_refresh_hash ?? null,
    refreshRotatedAt: iso(row.refresh_rotated_at),
    // Ring entries are "hash@retiredAtMs" so grace is measured per token.
    prevRefreshHashes: row.prev_refresh_hashes
      ? row.prev_refresh_hashes.split(',').map((part) => {
          const [hash, at] = part.split('@');
          const retiredAtMs = Number(at);
          return hash && Number.isFinite(retiredAtMs) ? { hash, retiredAtMs } : null;
        }).filter(Boolean)
      : [],
    deviceLabel: row.device_label ?? null,
    createdAt: iso(row.created_at),
    accessExpiresAt: iso(row.access_expires_at),
    refreshExpiresAt: iso(row.refresh_expires_at),
    lastUsedAt: iso(row.last_used_at),
    revokedAt: iso(row.revoked_at),
  };
}

/** Shared contract implementation over in-memory maps. */
export function createMemoryAccountStore() {
  const accountsById = new Map();
  const accountsByUid = new Map();
  const sessionsById = new Map();

  return {
    kind: 'memory',

    async upsertAccountByFirebaseUid({ firebaseUid, email, emailVerified, providers }) {
      const nowIso = new Date().toISOString();
      let account = accountsByUid.get(firebaseUid);
      if (!account) {
        account = {
          id: randomUUID(),
          firebaseUid,
          email: email ?? null,
          emailVerified: emailVerified === true,
          providers: Array.isArray(providers) ? [...providers] : [],
          status: 'active',
          quotaBytes: null,
          recoveryEnvelopeRef: null,
          recoveryEnvelopeSha256: null,
          createdAt: nowIso,
          lastLoginAt: nowIso,
        };
        accountsById.set(account.id, account);
        accountsByUid.set(firebaseUid, account);
      } else {
        account.email = email ?? account.email;
        account.emailVerified = emailVerified === true;
        account.providers = Array.isArray(providers) && providers.length ? [...providers] : account.providers;
        account.lastLoginAt = nowIso;
      }
      return copyAccount(account);
    },

    async getAccountById(id) {
      return copyAccount(accountsById.get(id) ?? null);
    },

    async getAccountByFirebaseUid(uid) {
      return copyAccount(accountsByUid.get(uid) ?? null);
    },

    async setRecoveryEnvelope(accountId, ref, sha256) {
      const account = accountsById.get(accountId);
      if (!account) return null;
      account.recoveryEnvelopeRef = ref;
      account.recoveryEnvelopeSha256 = sha256;
      return copyAccount(account);
    },

    async createSession({ accountId, accessHash, refreshHash, deviceLabel, accessExpiresAt, refreshExpiresAt }) {
      const nowIso = new Date().toISOString();
      const session = {
        id: randomUUID(),
        accountId,
        accessHash,
        refreshHash,
        prevRefreshHash: null,
        refreshRotatedAt: null,
        prevRefreshHashes: [],
        deviceLabel: deviceLabel ?? null,
        createdAt: nowIso,
        accessExpiresAt,
        refreshExpiresAt,
        lastUsedAt: nowIso,
        revokedAt: null,
      };
      sessionsById.set(session.id, session);
      return copySession(session);
    },

    async findSessionByAccessHash(hash) {
      for (const s of sessionsById.values()) if (s.accessHash === hash) return copySession(s);
      return null;
    },

    async findSessionByRefreshHash(hash) {
      for (const s of sessionsById.values()) {
        if (s.refreshHash === hash || s.prevRefreshHash === hash || s.prevRefreshHashes.some((e) => e.hash === hash)) {
          return copySession(s);
        }
      }
      return null;
    },

    // Compare-and-swap on the current refresh hash: a concurrent rotation
    // that already replaced it makes this call a no-op (null), and the
    // caller re-reads and re-decides instead of clobbering the winner.
    async rotateSession(sessionId, expectedRefreshHash, { accessHash, refreshHash, accessExpiresAt, refreshExpiresAt, rotatedAt, rotatedAtMs }) {
      const s = sessionsById.get(sessionId);
      if (!s || s.refreshHash !== expectedRefreshHash) return null;
      const retiredAtMs = rotatedAtMs ?? Date.parse(rotatedAt ?? new Date().toISOString());
      s.prevRefreshHashes = [{ hash: s.refreshHash, retiredAtMs }, ...s.prevRefreshHashes].slice(0, 4);
      s.prevRefreshHash = s.refreshHash;
      s.accessHash = accessHash;
      s.refreshHash = refreshHash;
      s.accessExpiresAt = accessExpiresAt;
      s.refreshExpiresAt = refreshExpiresAt;
      s.refreshRotatedAt = rotatedAt ?? new Date(retiredAtMs).toISOString();
      s.lastUsedAt = new Date().toISOString();
      return copySession(s);
    },

    async touchSession(sessionId) {
      const s = sessionsById.get(sessionId);
      if (s) s.lastUsedAt = new Date().toISOString();
    },

    async revokeSession(sessionId) {
      const s = sessionsById.get(sessionId);
      if (s && !s.revokedAt) s.revokedAt = new Date().toISOString();
      return copySession(s);
    },

    async getSessionById(id) {
      return copySession(sessionsById.get(id) ?? null);
    },

    async revokeOtherSessions(accountId, keepSessionId) {
      const nowIso = new Date().toISOString();
      let count = 0;
      for (const s of sessionsById.values()) {
        if (s.accountId === accountId && s.id !== keepSessionId && !s.revokedAt) {
          s.revokedAt = nowIso;
          count += 1;
        }
      }
      return count;
    },

    async revokeAllSessions(accountId) {
      const nowIso = new Date().toISOString();
      let count = 0;
      for (const s of sessionsById.values()) {
        if (s.accountId === accountId && !s.revokedAt) {
          s.revokedAt = nowIso;
          count += 1;
        }
      }
      return count;
    },

    async listSessions(accountId) {
      return [...sessionsById.values()]
        .filter((s) => s.accountId === accountId && !s.revokedAt)
        .map(copySession);
    },
  };
}

function createPostgresAccountStore(pool) {
  let schemaReady = null;
  const ensureSchema = () => {
    schemaReady ??= (async () => {
      await pool.query(ACCOUNT_TABLE_DDL);
      await pool.query(SESSION_TABLE_DDL);
      await pool.query(SESSION_ROTATED_AT_DDL);
      await pool.query(SESSION_PREV_HASHES_DDL);
      await pool.query(SESSION_INDEX_DDL);
      await pool.query(SESSION_ACCESS_INDEX_DDL);
      await pool.query(SESSION_REFRESH_INDEX_DDL);
    })();
    return schemaReady;
  };

  return {
    kind: 'postgres',

    async upsertAccountByFirebaseUid({ firebaseUid, email, emailVerified, providers }) {
      await ensureSchema();
      const providersJson = JSON.stringify(Array.isArray(providers) ? providers : []);
      const { rows } = await pool.query(
        `INSERT INTO vault_accounts
           (id, firebase_uid, email, email_verified, providers, status, created_at, last_login_at)
         VALUES ($1, $2, $3, $4, $5, 'active', now(), now())
         ON CONFLICT (firebase_uid) DO UPDATE SET
           email = COALESCE(EXCLUDED.email, vault_accounts.email),
           email_verified = EXCLUDED.email_verified,
           providers = CASE WHEN EXCLUDED.providers <> '[]' THEN EXCLUDED.providers ELSE vault_accounts.providers END,
           last_login_at = now()
         RETURNING *`,
        [randomUUID(), firebaseUid, email ?? null, emailVerified === true, providersJson],
      );
      return accountRowToRecord(rows[0]);
    },

    async getAccountById(id) {
      await ensureSchema();
      const { rows } = await pool.query('SELECT * FROM vault_accounts WHERE id = $1', [id]);
      return accountRowToRecord(rows[0] ?? null);
    },

    async getAccountByFirebaseUid(uid) {
      await ensureSchema();
      const { rows } = await pool.query('SELECT * FROM vault_accounts WHERE firebase_uid = $1', [uid]);
      return accountRowToRecord(rows[0] ?? null);
    },

    async setRecoveryEnvelope(accountId, ref, sha256) {
      await ensureSchema();
      const { rows } = await pool.query(
        `UPDATE vault_accounts
         SET recovery_envelope_ref = $2, recovery_envelope_sha256 = $3
         WHERE id = $1 RETURNING *`,
        [accountId, ref, sha256],
      );
      return accountRowToRecord(rows[0] ?? null);
    },

    async createSession({ accountId, accessHash, refreshHash, deviceLabel, accessExpiresAt, refreshExpiresAt }) {
      await ensureSchema();
      const { rows } = await pool.query(
        `INSERT INTO vault_sessions
           (id, account_id, access_hash, refresh_hash, prev_refresh_hash, device_label,
            created_at, access_expires_at, refresh_expires_at, last_used_at, revoked_at)
         VALUES ($1, $2, $3, $4, NULL, $5, now(), $6, $7, now(), NULL)
         RETURNING *`,
        [randomUUID(), accountId, accessHash, refreshHash, deviceLabel ?? null, accessExpiresAt, refreshExpiresAt],
      );
      return sessionRowToRecord(rows[0]);
    },

    async findSessionByAccessHash(hash) {
      await ensureSchema();
      const { rows } = await pool.query('SELECT * FROM vault_sessions WHERE access_hash = $1', [hash]);
      return sessionRowToRecord(rows[0] ?? null);
    },

    async findSessionByRefreshHash(hash) {
      await ensureSchema();
      const { rows } = await pool.query(
        `SELECT * FROM vault_sessions
          WHERE refresh_hash = $1 OR prev_refresh_hash = $1
             OR prev_refresh_hashes LIKE '%' || $1 || '%'`,
        [hash],
      );
      return sessionRowToRecord(rows[0] ?? null);
    },

    async rotateSession(sessionId, expectedRefreshHash, { accessHash, refreshHash, accessExpiresAt, refreshExpiresAt, rotatedAt, rotatedAtMs }) {
      await ensureSchema();
      const { rows } = await pool.query(
        `UPDATE vault_sessions SET
           prev_refresh_hash = refresh_hash,
           prev_refresh_hashes = left(
             refresh_hash || '@' || $8 || CASE WHEN prev_refresh_hashes IS NULL OR prev_refresh_hashes = ''
               THEN '' ELSE ',' || prev_refresh_hashes END, 315),
           access_hash = $2,
           refresh_hash = $3,
           access_expires_at = $4,
           refresh_expires_at = $5,
           refresh_rotated_at = $7,
           last_used_at = now()
         WHERE id = $1 AND refresh_hash = $6 RETURNING *`,
        [sessionId, accessHash, refreshHash, accessExpiresAt, refreshExpiresAt, expectedRefreshHash, rotatedAt ?? new Date().toISOString(), rotatedAtMs ?? Date.now()],
      );
      return sessionRowToRecord(rows[0] ?? null);
    },

    async touchSession(sessionId) {
      await ensureSchema();
      await pool.query('UPDATE vault_sessions SET last_used_at = now() WHERE id = $1', [sessionId]);
    },

    async revokeSession(sessionId) {
      await ensureSchema();
      const { rows } = await pool.query(
        'UPDATE vault_sessions SET revoked_at = now() WHERE id = $1 AND revoked_at IS NULL RETURNING *',
        [sessionId],
      );
      return sessionRowToRecord(rows[0] ?? null);
    },

    async getSessionById(id) {
      await ensureSchema();
      const { rows } = await pool.query('SELECT * FROM vault_sessions WHERE id = $1', [id]);
      return sessionRowToRecord(rows[0] ?? null);
    },

    async revokeOtherSessions(accountId, keepSessionId) {
      await ensureSchema();
      const { rowCount } = await pool.query(
        'UPDATE vault_sessions SET revoked_at = now() WHERE account_id = $1 AND id <> $2 AND revoked_at IS NULL',
        [accountId, keepSessionId],
      );
      return rowCount ?? 0;
    },

    async revokeAllSessions(accountId) {
      await ensureSchema();
      const { rowCount } = await pool.query(
        'UPDATE vault_sessions SET revoked_at = now() WHERE account_id = $1 AND revoked_at IS NULL',
        [accountId],
      );
      return rowCount ?? 0;
    },

    async listSessions(accountId) {
      await ensureSchema();
      const { rows } = await pool.query(
        'SELECT * FROM vault_sessions WHERE account_id = $1 AND revoked_at IS NULL ORDER BY created_at DESC',
        [accountId],
      );
      return rows.map(sessionRowToRecord);
    },
  };
}

/**
 * Chooses the implementation from config, mirroring the other stores.
 * @param {ReturnType<import('../config.js').getConfig>} config
 */
export function createAccountStore(config) {
  const databaseUrl = config?.database?.url ?? '';
  if (!databaseUrl) {
    log.warn('DATABASE_URL is not set - using the in-memory account store (sessions lost on restart)');
    return createMemoryAccountStore();
  }

  let storePromise = null;
  const getStore = () => {
    storePromise ??= (async () => {
      const { connectPool } = await import('../db.js');
      const pool = await connectPool(databaseUrl);
      log.info('using PostgreSQL account store', { provider: 'pg' });
      return createPostgresAccountStore(pool);
    })();
    return storePromise;
  };

  const lazy = (method) => async (...args) => (await getStore())[method](...args);
  return {
    kind: 'postgres-lazy',
    upsertAccountByFirebaseUid: lazy('upsertAccountByFirebaseUid'),
    getAccountById: lazy('getAccountById'),
    getAccountByFirebaseUid: lazy('getAccountByFirebaseUid'),
    setRecoveryEnvelope: lazy('setRecoveryEnvelope'),
    createSession: lazy('createSession'),
    findSessionByAccessHash: lazy('findSessionByAccessHash'),
    findSessionByRefreshHash: lazy('findSessionByRefreshHash'),
    rotateSession: lazy('rotateSession'),
    touchSession: lazy('touchSession'),
    revokeSession: lazy('revokeSession'),
    revokeAllSessions: lazy('revokeAllSessions'),
    getSessionById: lazy('getSessionById'),
    revokeOtherSessions: lazy('revokeOtherSessions'),
    listSessions: lazy('listSessions'),
  };
}
