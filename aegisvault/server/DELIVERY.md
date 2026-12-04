# AegisVault Bridge — delivery
The six files the brief specifies are reproduced in full below. On disk they live in
`aegisvault/server/`, with `index.js` and `db.js`/`telegram.js` at the paths shown; two of
them are thin entry points over `src/`, which is noted in each header.

## Directory tree

```
.
./.env.example
./scripts
./scripts/generate-session.js
./scripts/resolve-channel.js
./scripts/syntax-check.mjs
./.node-version
./README.md
./package.json
./render.yaml
./schema.sql
./src
./src/app.js
./src/config.js
./src/index.js
./src/lib
./src/lib/async.js
./src/lib/crypto-utils.js
./src/lib/range.js
./src/lib/errors.js
./src/lib/logger.js
./src/lib/validation.js
./src/lib/ready.js
./src/middleware
./src/middleware/auth.js
./src/middleware/errors.js
./src/middleware/rateLimit.js
./src/middleware/requestLog.js
./src/routes
./src/routes/health.js
./src/routes/items.js
./src/routes/stream.js
./src/routes/upload.js
./src/services
./src/services/tempStorage.js
./src/services/uploadService.js
./src/store
./src/store/FileVaultStore.js
./src/store/index.js
./src/store/SupabaseVaultStore.js
./src/store/PostgresVaultStore.js
./src/telegram
./src/telegram/TelegramGateway.js
./src/telegram/channelRef.js
./src/telegram/client.js
./src/db.js
./src/telegram.js
./tests
./tests/config.test.js
./tests/helpers
./tests/helpers/buildApp.js
./tests/helpers/fakeTelegram.js
./tests/http.test.js
./tests/range.test.js
./tests/validation.test.js
./tests/postgresStore.test.js
./tests/ready.test.js
./tests/coldStart.test.js
./tests/render.test.js
./index.js
```

## `package.json`

```json
{
  "name": "aegisvault-bridge",
  "version": "1.0.0",
  "private": true,
  "description": "Encrypted storage and byte-range streaming bridge between AegisVault (Android) and a private Telegram channel, indexed by Supabase.",
  "type": "module",
  "main": "index.js",
  "engines": {
    "node": ">=22"
  },
  "scripts": {
    "start": "node index.js",
    "dev": "node --watch index.js",
    "test": "node --test tests/*.test.js",
    "test:watch": "node --test --watch tests/*.test.js",
    "check": "node scripts/syntax-check.mjs",
    "generate-session": "node scripts/generate-session.js",
    "resolve-channel": "node scripts/resolve-channel.js",
    "smoke": "node scripts/smoke-test.mjs"
  },
  "keywords": [
    "telegram",
    "mtproto",
    "supabase",
    "render",
    "vault",
    "range-requests"
  ],
  "author": "",
  "license": "MIT",
  "dependencies": {
    "@supabase/supabase-js": "^2.120.0",
    "cors": "^2.8.6",
    "dotenv": "^18.0.10",
    "express": "^5.3.0",
    "multer": "^2.5.0",
    "pg": "^8.13.1",
    "teleproto": "^1.236.0"
  }
}
```

## `index.js`

```javascript
/**
 * Process entry point.
 *
 * This exists so that `node index.js` — the start command in render.yaml, and
 * the first thing anyone types when running the service by hand — works from the
 * repository root without knowing about the `src/` layout.
 *
 * The real boot sequence lives in `src/index.js`; deliberately no logic here.
 */
import './src/index.js';
```

## `db.js`

> Source: `src/db.js`

```javascript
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
```

## `telegram.js`

> Source: `src/telegram.js`

```javascript
/**
 * Telegram MTProto façade.
 *
 * One place to answer "how does this service talk to Telegram", so that the
 * routes never import `teleproto` and the client can be swapped in a test.
 *
 * The channel is the entire storage backend: every encrypted blob is a document
 * posted to a private channel by the operator's own account, and every read is a
 * byte-range download from it. Three properties are load-bearing and are
 * enforced here rather than in the routes:
 *
 *  1. `forceDocument: true` on every upload. Telegram otherwise re-compresses
 *     photos and transcodes video, which would silently corrupt ciphertext.
 *  2. 4 KiB aligned reads. MTProto rejects unaligned offsets, so a requested
 *     range is downloaded from the aligned floor and the leading bytes trimmed.
 *  3. Bounded memory. Downloads are consumed as a stream of <= 1 MiB chunks, so
 *     streaming a 2 GB video costs roughly one chunk of RAM.
 *
 * The lower layers:
 *   - `./telegram/client.js`      builds the teleproto client + StringSession
 *   - `./telegram/TelegramGateway.js` the testable wrapper (upload/range/delete)
 *   - `./telegram/channelRef.js`  -100... ids vs @usernames
 */
import { createTelegramGateway as buildGateway } from './telegram/client.js';
import { logger, errorContext } from './lib/logger.js';

const log = logger.child({ mod: 'telegram' });

/**
 * Creates the gateway used by the HTTP layer.
 *
 * The client is built lazily and the connection is warmed in the background:
 * an invalid `TG_SESSION_STRING` must not prevent the port from opening, or
 * `/ping` could never wake the instance and the Android app would report
 * "server unreachable" instead of the real configuration error.
 *
 * @param {ReturnType<import('./config.js').getConfig>} config
 */
export async function createTelegramGateway(config) {
  const gateway = await buildGateway(config);
  log.info('telegram configured', {
    channel: config.telegram.channel.display ?? String(config.telegram.channel.value),
  });
  return gateway;
}

/**
 * Normalises anything thrown by `teleproto` into a message worth logging.
 *
 * RPC failures are not `Error` instances with useful `stack`s; they carry
 * `errorCode`/`errorMessage` (for example `FLOOD_WAIT_42`,
 * `FILE_REFERENCE_EXPIRED`), and the raw object prints as `[object Object]`.
 *
 * @param {unknown} error
 * @returns {{ message: string, code: number | null, retryAfterSeconds: number | null }}
 */
export function describeTelegramError(error) {
  if (!error || typeof error !== 'object') {
    return { message: String(error), code: null, retryAfterSeconds: null };
  }

  const raw = error.errorMessage ?? error.message ?? String(error);
  const flood = /^FLOOD_WAIT_(\d+)$/.exec(String(raw));
  const expired = /FILE_REFERENCE_EXPIRED/.test(String(raw));

  return {
    message: expired
      ? `${raw} (the stored file reference went stale; re-fetch the message and retry)`
      : String(raw),
    code: typeof error.errorCode === 'number' ? error.errorCode : null,
    retryAfterSeconds: flood ? Number(flood[1]) : null,
  };
}

/**
 * Human-readable diagnosis for the four mistakes that actually happen when
 * wiring this up, because each has a different fix and a generic 502 hides it.
 *
 * @param {unknown} error
 * @returns {string | null}
 */
export function diagnoseStartupError(error) {
  const { message } = describeTelegramError(error);
  const text = String(message);

  if (/not authorised|AUTH_KEY_UNREGISTERED|SESSION_REVOKED/i.test(text)) {
    return (
      'The Telegram session is not valid. Regenerate TG_SESSION_STRING with ' +
      '`npm run generate-session` using the same TG_API_ID/TG_API_HASH, and make ' +
      'sure it is pasted as one line with no surrounding quotes.'
    );
  }
  if (/CHANNEL_INVALID|CHANNEL_PRIVATE|Cannot find any entity/i.test(text)) {
    return (
      'The channel could not be resolved. Check TG_CHANNEL_ID: a private channel ' +
      'needs its -100... numeric id, and the account owning the session must be a ' +
      'member. Run `npm run resolve-channel` to look it up.'
    );
  }
  if (/API_ID_INVALID|api_id/i.test(text)) {
    return 'TG_API_ID and TG_API_HASH must come from the same application at my.telegram.org.';
  }
  if (/ETIMEDOUT|ENOTFOUND|ECONNREFUSED|could not connect/i.test(text)) {
    return (
      'Telegram is unreachable from this host. On Render, retry once: the first ' +
        'request after a cold start often races the MTProto handshake.'
    );
  }
  return null;
}

export { errorContext };
```

## `render.yaml`

```yaml
# Render blueprint for the AegisVault bridge.
#
# Connect this repository to Render and it reads this file automatically, so the
# service, its region, its build settings and the full list of environment
# variables are configured without touching a form.
#
# The five secrets are declared with `sync: false`, which means "prompt for this
# in the dashboard and never store it in git". Render will ask for exactly these
# on first deploy and keep them encrypted afterwards.
#
# After the first deploy:
#   1. paste the values (see aegisvault/server/README.md for how to get each one)
#   2. open /ping  -> {"ok":true,...}     (wakes the instance, no auth)
#   3. open /health with the bearer token (proves Telegram + Postgres)
#
# No SQL step: the service creates its own `vault_items` table and indexes on
# boot, so pointing DATABASE_URL at an empty Supabase project is enough.
services:
  - type: web
    name: aegisvault-bridge
    runtime: node
    plan: free
    region: oregon
    # Must be the branch that actually contains aegisvault/server/. There is no
    # `main` in this repository; the default branch is the one below.
    branch: arena/a06d99f3-100
    # The Node service lives beside the Android client in this monorepo.
    rootDir: aegisvault/server
    buildCommand: npm install
    startCommand: node index.js
    healthCheckPath: /ping
    autoDeploy: true
    envVars:
      # ---- required secrets (prompted once in the dashboard) -------------
      - key: TG_API_ID
        sync: false
      - key: TG_API_HASH
        sync: false
      - key: TG_SESSION_STRING
        sync: false
      - key: TG_CHANNEL_ID
        sync: false
      # Supabase connection string (URI). The schema is created on boot.
      - key: DATABASE_URL
        sync: false
      # Bearer token the Android app sends. 16+ chars; any random hex is fine.
      - key: VAULT_API_SECRET
        sync: false

      # ---- tuning (safe to bake in) --------------------------------------
      - key: NODE_VERSION
        value: "22"
      - key: NODE_ENV
        value: production
      # Ciphertext is opaque and AES-CTR keeps size equal to the plaintext, so
      # this is really "largest file the app may upload", not a safety limit.
      - key: MAX_UPLOAD_MB
        value: "1900"
      # Render allows one instance to hold a handful of Supabase connections.
      - key: DATABASE_POOL_MAX
        value: "4"
      # ExoPlayer typically opens 2-3 sockets while seeking.
      - key: MAX_CONCURRENT_STREAMS
        value: "4"
      - key: LOG_LEVEL
        value: info
```

## `.gitignore`

```gitignore
node_modules/
.env
.env.*
!.env.example
*.log
.tmp/
.uploads/
coverage/
```

