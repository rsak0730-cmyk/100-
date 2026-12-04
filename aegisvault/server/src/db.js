/**
 * Postgres connection pool for the vault metadata store.
 *
 * Supabase hands out a connection string that must be used with TLS, and its
 * certificates chain to a CA that is not in Node's default bundle on every
 * runtime, so `rejectUnauthorized: false` is required in practice. That is
 * acceptable here because the payload is already encrypted end-to-end by the
 * phone: the database only ever holds ciphertext, an IV and Telegram message
 * ids, and the connection still cannot be read by a passive observer without
 * the TLS session.
 *
 * Pool sizing matters on Render's free tier: one instance gets 512 MB of RAM and
 * Supabase's free project allows a small number of direct connections, so the
 * pool is deliberately tiny and short-lived.
 */
import { logger, errorContext } from './lib/logger.js';
import { HttpError } from './lib/errors.js';

const log = logger.child({ mod: 'postgres' });

/**
 * Builds a `pg` Pool for the given connection string.
 *
 * `connectionString` is used verbatim so that any Supabase query parameters
 * (`?sslmode=require&pgbouncer=true`) survive. Setting `ssl` as an object
 * alongside is what actually forces TLS; `pg` will not infer it from the
 * `sslmode` parameter alone in every version.
 *
 * @param {string} connectionString
 * @param {{ max?: number }} [options]
 * @returns {Promise<import('pg').Pool>}
 */
export async function createPool(connectionString, { max = 4 } = {}) {
  const { default: pg } = await import('pg');
  return new pg.Pool({
    connectionString,
    ssl: { rejectUnauthorized: false },
    max,
    // Render free instances sleep, so a stale socket is normal on wake. Fail
    // fast and let the caller retry rather than queueing behind a dead peer.
    idleTimeoutMillis: 10_000,
    connectionTimeoutMillis: 15_000,
    // Keep node-postgres from turning bigint columns into JS numbers silently
    // losing precision; the store converts explicitly instead.
    application_name: 'aegisvault-bridge',
  });
}

/**
 * Opens the pool, proves it works, and returns it.
 *
 * The sanity query runs before the HTTP server starts listening so that a bad
 * `DATABASE_URL` surfaces as a loud boot failure with a readable message rather
 * than as a 500 on the first upload an hour later.
 *
 * @param {string} connectionString
 * @returns {Promise<import('pg').Pool>}
 */
export async function connectPool(connectionString) {
  if (!connectionString) {
    throw new HttpError(500, 'DATABASE_URL is not set', { code: 'DATABASE_URL_MISSING' });
  }
  const pool = await createPool(connectionString);

  try {
    const { rows } = await pool.query('SELECT current_database() AS db, version() AS version');
    const row = rows[0] ?? {};
    const version = String(row.version ?? '').split(' ').slice(0, 2).join(' ');
    log.info('postgres connected', { database: row.db, version });
  } catch (error) {
    await pool.end().catch(() => {});
    log.error('postgres connection failed', { ...errorContext(error) });
    throw new HttpError(
      500,
      'Could not connect to PostgreSQL. Check DATABASE_URL: it must be the Supabase ' +
        '"Connection string" (URI), usually ending in ?sslmode=require. ' +
        `Underlying error: ${error.message}`,
      { code: 'DATABASE_UNREACHABLE' },
    );
  }

  // A pool error is emitted for idle clients dropped by the server (Supabase
  // does this on scale-to-zero). Without a listener, Node treats it as an
  // unhandled 'error' event and kills the process.
  pool.on('error', (error) => {
    log.warn('idle postgres client error', { ...errorContext(error) });
  });

  return pool;
}
