import 'dotenv/config';

/**
 * Central configuration loader.
 *
 * Every value is read once at boot so that a missing secret fails fast and
 * loudly instead of producing a half-working deployment on Render.
 */

const DEFAULTS = {
  PORT: '3000',
  MAX_UPLOAD_MB: '1900',
  MAX_CONCURRENT_STREAMS: '4',
  STREAM_QUEUE_TIMEOUT_MS: '30000',
  TEMP_DIR_TTL_MS: '900000',
  LOG_LEVEL: 'info',
  CORS_ORIGIN: '*',
};

function readString(name, { required = true, fallback } = {}) {
  const raw = process.env[name];
  const value = raw === undefined || raw === null ? '' : String(raw).trim();
  if (value.length > 0) return value;
  if (required) {
    throw new Error(
      `Missing required environment variable ${name}. ` +
        'Copy .env.example to .env and fill it in (see README).',
    );
  }
  return fallback ?? '';
}

function readInt(name, { required = false, fallback, min, max } = {}) {
  const raw = process.env[name] ?? (required ? undefined : (fallback ?? DEFAULTS[name]));
  if (raw === undefined || raw === '') {
    if (required) throw new Error(`Missing required environment variable ${name}`);
    return fallback;
  }
  const value = Number.parseInt(String(raw).trim(), 10);
  if (!Number.isFinite(value)) {
    throw new Error(`Environment variable ${name} must be an integer, got "${raw}"`);
  }
  if (min !== undefined && value < min) {
    throw new Error(`Environment variable ${name} must be >= ${min}, got ${value}`);
  }
  if (max !== undefined && value > max) {
    throw new Error(`Environment variable ${name} must be <= ${max}, got ${value}`);
  }
  return value;
}

function readBool(name, { fallback = false } = {}) {
  const raw = process.env[name];
  if (raw === undefined || raw === null || String(raw).trim() === '') return fallback;
  const v = String(raw).trim().toLowerCase();
  if (['1', 'true', 'yes', 'on'].includes(v)) return true;
  if (['0', 'false', 'no', 'off'].includes(v)) return false;
  throw new Error(`Environment variable ${name} must be a boolean (true/false), got "${raw}"`);
}

function parseChannelId(raw) {
  if (!raw) throw new Error('TG_CHANNEL_ID is required');
  const trimmed = raw.trim();
  // Public channels may be addressed by @username, private ones by their
  // marked numeric id (-100xxxxxxxxxx).
  if (trimmed.startsWith('@')) return { kind: 'username', value: trimmed };
  if (/^-?\d+$/.test(trimmed)) {
    const numeric = Number(trimmed);
    if (!Number.isSafeInteger(numeric)) {
      throw new Error('TG_CHANNEL_ID numeric value is too large to be a Telegram id');
    }
    if (numeric >= 0) {
      throw new Error(
        'TG_CHANNEL_ID for a channel must be negative (-100...). Users and groups are not supported.',
      );
    }
    return { kind: 'id', value: numeric, raw: trimmed };
  }
  throw new Error(
    `TG_CHANNEL_ID must be a -100... numeric id or an @username, got "${trimmed}"`,
  );
}

/**
 * Builds the immutable config object. Exported as a factory so that tests can
 * inject a custom environment.
 */
/**
 * Reads optional `TG_CHANNEL_MEDIA` / `TG_CHANNEL_MUSIC` / `TG_CHANNEL_DOCS`
 * overrides into a category -> channel map.
 *
 * Only categories with an explicit override are present; the router falls back
 * to `TG_CHANNEL_ID` for everything else, so this can be empty.
 *
 * @returns {Record<string, ReturnType<typeof parseChannelId>>}
 */
function readChannelOverrides() {
  const overrides = {};
  for (const [envName, category] of [
    ['TG_CHANNEL_MEDIA', 'PHOTOS'],
    ['TG_CHANNEL_MEDIA', 'VIDEOS'],
    ['TG_CHANNEL_MUSIC', 'MUSIC'],
    ['TG_CHANNEL_MUSIC', 'AUDIO'],
    ['TG_CHANNEL_DOCS', 'DOCS'],
    ['TG_CHANNEL_DOCS', 'APKS'],
  ]) {
    const raw = readString(envName, { required: false });
    if (!raw || overrides[category]) continue;
    try {
      overrides[category] = Object.freeze(parseChannelId(raw));
    } catch (error) {
      throw new Error(`${envName} cannot be used for ${category}: ${error.message}`);
    }
  }
  return overrides;
}

export function loadConfig(env = process.env) {
  const previous = { ...process.env };
  if (env !== process.env) Object.assign(process.env, env);
  try {
    const port = Number.parseInt(process.env.PORT ?? DEFAULTS.PORT, 10);
    if (!Number.isInteger(port) || port <= 0 || port > 65535) {
      throw new Error(`PORT must be a valid TCP port, got "${process.env.PORT}"`);
    }

    const apiIdRaw = readString('TG_API_ID');
    const apiId = Number.parseInt(apiIdRaw, 10);
    if (!Number.isInteger(apiId) || apiId <= 0) {
      throw new Error(`TG_API_ID must be a positive integer, got "${apiIdRaw}"`);
    }

    const vaultSecret = readString('VAULT_API_SECRET');
    if (vaultSecret.length < 16) {
      throw new Error(
        'VAULT_API_SECRET must be at least 16 characters; generate one with ' +
          '`node -e "console.log(crypto.randomBytes(32).toString(\'hex\'))"`',
      );
    }

    // The preferred store: a plain Postgres connection string. Supabase is the
    // usual target, but any Postgres works, and the schema is created on boot so
    // pointing at an empty database is enough.
    //
    // Required in production, where losing metadata across restarts matters;
    // optional in development, where the in-memory store takes over.
    const isProduction = (process.env.NODE_ENV ?? 'development') === 'production';
    const databaseUrl = readString('DATABASE_URL', { required: false });
    if (databaseUrl && !/^postgres(ql)?:\/\//.test(databaseUrl)) {
      throw new Error(
        'DATABASE_URL must be a postgres:// or postgresql:// URI. Use the Supabase ' +
          '"Connection string" from Project Settings -> Database.',
      );
    }

    // Legacy PostgREST path, kept so an existing deployment does not break when
    // it upgrades to this build.
    const supabaseUrl = readString('SUPABASE_URL', { required: false });
    const supabaseKey = readString('SUPABASE_SERVICE_ROLE_KEY', { required: false });
    if (supabaseUrl && !/^https?:\/\//.test(supabaseUrl)) {
      throw new Error('SUPABASE_URL must start with http:// or https://');
    }
    if (Boolean(supabaseUrl) !== Boolean(supabaseKey)) {
      throw new Error('SUPABASE_URL and SUPABASE_SERVICE_ROLE_KEY must be set together');
    }
    if (isProduction && !databaseUrl && !supabaseUrl) {
      throw new Error(
        'No metadata store configured. Set DATABASE_URL (recommended) or ' +
          'SUPABASE_URL + SUPABASE_SERVICE_ROLE_KEY.',
      );
    }

    const maxUploadMb = readInt('MAX_UPLOAD_MB', { fallback: Number(DEFAULTS.MAX_UPLOAD_MB), min: 1, max: 4000 });

    // CORS: the Android client is native and ignores CORS entirely, so a
    // wildcard default only ever helps a *browser* holding the bearer
    // secret. Development keeps the permissive default; production fails
    // closed (no cross-origin browser access) until CORS_ORIGIN names the
    // exact dashboard origin(s) to allow.
    const corsOrigin = readString('CORS_ORIGIN', {
      required: false,
      fallback: isProduction ? '' : DEFAULTS.CORS_ORIGIN,
    });

    // ---- Firebase account auth (Batch 2) --------------------------------
    // Off by default: the bridge keeps its single-owner bearer-secret model
    // until the existing-owner migration has run (see FIREBASE_SETUP.md).
    // AUTH_REQUIRED=true switches vault routes to short-lived TELEVAULT
    // sessions exchanged for verified Firebase ID tokens, and fails fast
    // here if the verification key configuration is missing.
    const authRequired = readBool('AUTH_REQUIRED', { fallback: false });
    const firebaseProjectId = readString('FIREBASE_PROJECT_ID', { required: false });
    if (authRequired && !firebaseProjectId) {
      throw new Error(
        'AUTH_REQUIRED=true requires FIREBASE_PROJECT_ID (the Firebase project ' +
          'whose ID tokens the bridge verifies). Set it in the Render dashboard.',
      );
    }

    return Object.freeze({
      port,
      apiBasePath: '/',
      vaultSecret,
      corsOrigin,
      telegram: Object.freeze({
        apiId,
        apiHash: readString('TG_API_HASH'),
        // Not `required` here on purpose. A missing session is reported by the
        // Telegram gateway when it first connects (and by /health), which keeps
        // the port free to open so /ping can still wake the instance and tell
        // the app *why* it is unhealthy, instead of the process dying at boot.
        session: readString('TG_SESSION_STRING', { required: false }),
        channel: Object.freeze(parseChannelId(readString('TG_CHANNEL_ID'))),
        // Optional per-category channel overrides. Telegram limits a single
        // channel's usable size and floods the account per-chat, so splitting
        // large libraries across channels keeps both uploads and deletes under
        // the limit. Anything unset falls back to TG_CHANNEL_ID.
        channelOverrides: Object.freeze(readChannelOverrides()),
        // Parallel chunk uploads to a DC. >16 is unstable per teleproto docs.
        uploadWorkers: readInt('TG_UPLOAD_WORKERS', { fallback: 4, min: 1, max: 16 }),
        // Concurrent iterDownload streams within one process.
        maxConcurrentDownloads: readInt('TG_MAX_CONCURRENT_DOWNLOADS', {
          fallback: 4,
          min: 1,
          max: 8,
        }),
        // teleproto sleeps through FLOOD_WAITs shorter than this; longer ones are
        // thrown to the write queue, which sleeps and retries once.
        floodSleepThreshold: readInt('TG_FLOOD_SLEEP_THRESHOLD', {
          fallback: 60,
          min: 0,
          max: 3600,
        }),
        // Pacing between Telegram writes, in milliseconds.
        writeGapMs: readInt('TG_WRITE_GAP_MS', { fallback: 1200, min: 0, max: 60000 }),
        connectionRetries: readInt('TG_CONNECTION_RETRIES', { fallback: 5, min: 0, max: 20 }),
      }),
      database: Object.freeze({
        url: databaseUrl,
        poolMax: readInt('DATABASE_POOL_MAX', { fallback: 4, min: 1, max: 20 }),
      }),
      supabase: Object.freeze({
        url: supabaseUrl.replace(/\/+$/, ''),
        serviceRoleKey: supabaseKey,
      }),
      limits: Object.freeze({
        maxUploadBytes: maxUploadMb * 1024 * 1024,
        maxUploadMb,
        maxConcurrentStreams: readInt('MAX_CONCURRENT_STREAMS', {
          fallback: Number(DEFAULTS.MAX_CONCURRENT_STREAMS),
          min: 1,
          max: 32,
        }),
        streamQueueTimeoutMs: readInt('STREAM_QUEUE_TIMEOUT_MS', {
          fallback: Number(DEFAULTS.STREAM_QUEUE_TIMEOUT_MS),
          min: 1000,
          max: 300000,
        }),
        tempDirTtlMs: readInt('TEMP_DIR_TTL_MS', {
          fallback: Number(DEFAULTS.TEMP_DIR_TTL_MS),
          min: 60000,
          max: 86400000,
        }),
      }),
      auth: Object.freeze({
        // When true, vault routes require a TELEVAULT session token issued
        // by POST /auth/session instead of the legacy shared secret.
        required: authRequired,
        firebaseProjectId,
        accessTtlSec: readInt('AUTH_ACCESS_TTL_SEC', { fallback: 3600, min: 60, max: 86400 }),
        refreshTtlSec: readInt('AUTH_REFRESH_TTL_SEC', { fallback: 2592000, min: 3600, max: 7776000 }),
        // Post-rotation window where re-presenting the retired refresh token
        // is treated as a benign retry (lost response / duplicate request)
        // instead of theft. 0 disables the grace (strict replay revocation).
        refreshReuseGraceSec: readInt('AUTH_REFRESH_REUSE_GRACE_SEC', { fallback: 60, min: 0, max: 600 }),
      }),
      logLevel: readString('LOG_LEVEL', { required: false, fallback: DEFAULTS.LOG_LEVEL }),
      nodeEnv: process.env.NODE_ENV ?? 'development',
    });
  } finally {
    if (env !== process.env) {
      for (const key of Object.keys(process.env)) {
        if (!(key in previous)) delete process.env[key];
      }
      Object.assign(process.env, previous);
    }
  }
}

let cached = null;

/** Returns the process-wide config, loading it on first use. */
export function getConfig() {
  if (!cached) cached = loadConfig();
  return cached;
}

/** Test helper: forget the cached config. */
export function resetConfig() {
  cached = null;
}
