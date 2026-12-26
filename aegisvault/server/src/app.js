/**
 * Express application factory.
 *
 * Everything is injected (store, gateway, config) which keeps the HTTP layer
 * unit-testable without Telegram or Supabase credentials.
 */
import express from 'express';
import cors from 'cors';

import { createHealthHandlers } from './routes/health.js';
import { createItemsRouter } from './routes/items.js';
import { createUploadRouter } from './routes/upload.js';
import { createResumableUploadRouter } from './routes/resumableUpload.js';
import { createStreamRouter } from './routes/stream.js';
import { createBackupRouter } from './routes/backup.js';
import { createKeyBackupRouter } from './routes/keyBackup.js';
import { createKeyBackupStore } from './store/KeyBackupStore.js';
import { createAuthMiddleware } from './middleware/auth.js';
import { createVaultAuthMiddleware } from './middleware/sessionAuth.js';
import { createAccountStore } from './store/AccountStore.js';
import { createIdTokenVerifier } from './auth/idTokenVerifier.js';
import { createSessionService } from './auth/sessionService.js';
import { createAuthRouter } from './routes/auth.js';
import { createRateLimiter } from './middleware/rateLimit.js';
import { requestLog } from './middleware/requestLog.js';
import { errorHandler, notFoundHandler } from './middleware/errors.js';
import { createUploadService } from './services/uploadService.js';
import { logger } from './lib/logger.js';
import { resolveDependency } from './lib/ready.js';

/**
 * @param {object} deps
 * @param {ReturnType<import('./config.js').getConfig>} deps.config
 * @param {object | Promise<object>} deps.store
 *        A ready store, or a promise for one. A promise is wrapped so requests
 *        that arrive before it resolves get a 503 instead of hanging.
 * @param {object | Promise<object>} deps.gateway same contract as `store`
 * @param {ReturnType<import('./services/tempStorage.js').createTempStorage>} deps.tempStorage
 */
export function createApp({ config, store: storeDep, gateway: gatewayDep, tempStorage, keyBackupStore: keyBackupStoreDep, accountStore: accountStoreDep, idTokenVerifier: idTokenVerifierDep, sessionNow: sessionNowDep }) {
  // Boot order on Render means the listener exists before these are connected.
  // Passing a promise keeps the port answering (/ping) while Supabase and the
  // MTProto session are still opening.
  const store = resolveDependency(storeDep, 'metadata store');
  const gateway = resolveDependency(gatewayDep, 'telegram gateway');

  const app = express();

  // Render terminates TLS in front of us; trust its proxy so req.ip and
  // X-Forwarded-* behave.
  app.set('trust proxy', 1);
  app.disable('x-powered-by');
  app.set('etag', false); // /stream sets its own strong ETag

  app.use(
    cors({
      origin:
        !config.corsOrigin
          ? false
          : config.corsOrigin === '*'
            ? '*'
            : config.corsOrigin.split(',').map((value) => value.trim()).filter(Boolean),
      methods: ['GET', 'HEAD', 'POST', 'PATCH', 'DELETE', 'OPTIONS'],
      allowedHeaders: [
        'Authorization',
        'Content-Type',
        'Range',
        'If-None-Match',
        'If-Range',
        'X-Request-Id',
      ],
      exposedHeaders: [
        'Content-Range',
        'Accept-Ranges',
        'Content-Length',
        'ETag',
        'X-Request-Id',
        'X-Vault-Item-Id',
        'X-Vault-Encrypted-Name',
        'X-Vault-Iv-Hex',
        'Retry-After',
      ],
      maxAge: 600,
    }),
  );

  app.use(requestLog);

  // JSON bodies for PATCH /items/:id. Express 5 no longer ships a default
  // parser, and multipart bodies are handled by multer further down.
  app.use(express.json({ limit: '1mb', type: 'application/json' }));

  const uploadService = createUploadService({ store, gateway, config, tempStorage });

  // ---- public -----------------------------------------------------------
  // /ping must never require a token: the Android app calls it on unlock to
  // wake a sleeping Render instance.
  // Account auth (Batch 2). Defaults keep today's behaviour exactly: with
  // AUTH_REQUIRED unset the vault routes use the legacy shared secret and
  // /auth/* simply reports AUTH_NOT_CONFIGURED until a Firebase project id
  // is set. Both collaborators are injectable for tests. Created before the
  // health handlers so /health can report the real store kind.
  const accountStore = accountStoreDep ?? createAccountStore(config);
  const { ping, health } = createHealthHandlers({ store, gateway, config, startedAt: Date.now(), accountStoreKind: accountStore.kind });
  const idTokenVerifier =
    idTokenVerifierDep === undefined
      ? createIdTokenVerifier({ projectId: config.auth?.firebaseProjectId })
      : idTokenVerifierDep;
  const sessionService = createSessionService({
    verifier: idTokenVerifier,
    store: accountStore,
    accessTtlSec: config.auth?.accessTtlSec,
    refreshTtlSec: config.auth?.refreshTtlSec,
    refreshReuseGraceSec: config.auth?.refreshReuseGraceSec,
    now: sessionNowDep,
  });

  app.get('/ping', ping);

  // Account sign-in + TELEVAULT sessions. Mounted before the authenticated
  // block because the router enforces its own per-route auth; the exchange
  // endpoint is tightly rate-limited (it is the credential-stuffing target).
  app.use(
    '/auth',
    createRateLimiter({ windowMs: 60_000, max: 30 }),
    createAuthRouter({ config, sessionService }),
  );

  // ---- authenticated ---------------------------------------------------
  const auth = createVaultAuthMiddleware({ config, sessionService });
  const limiter = createRateLimiter({ windowMs: 60_000, max: 600 });

  // Streaming is deliberately limited per IP but generously enough for
  // ExoPlayer's burst of range requests.
  const streamLimiter = createRateLimiter({ windowMs: 10_000, max: 240 });

  app.get('/health', auth, health);
  app.use('/items', auth, limiter, createItemsRouter({ store, gateway }));
  app.use(
    '/upload',
    auth,
    createRateLimiter({ windowMs: 60_000, max: 60 }),
    createUploadRouter({ uploadService, config, tempStorage }),
  );
  // Resumable chunked uploads: many small requests per file, hence the
  // generous limiter (still only reachable with the bearer secret).
  app.use(
    '/uploads',
    auth,
    createRateLimiter({ windowMs: 60_000, max: 1800 }),
    createResumableUploadRouter({ uploadService, config, tempStorage }),
  );
  app.use('/stream', auth, streamLimiter, createStreamRouter({ store, gateway, config }));

  // Encrypted index snapshots. The blob is client-encrypted JSON, so the server
  // never sees the metadata it is storing. `uploadDir` is shared with the upload
  // route's temp storage so the same sweeper reclaims leaked spools.
  const backupRouter = createBackupRouter({ gateway, tempStorage, config });
  app.use('/backup-index', auth, createRateLimiter({ windowMs: 60_000, max: 10 }), backupRouter);
  // The brief's `GET /latest-index` spelling, as a top-level alias.
  app.use('/latest-index', auth, backupRouter);

  // Encrypted master-key backups: a wrapped copy of the vault master key so a
  // reinstall can recover the ORIGINAL key instead of minting a new one and
  // orphaning every stored file. Same opaque-blob contract as /backup-index.
  const keyBackupStore = keyBackupStoreDep ?? createKeyBackupStore(config);
  const keyBackupRouter = createKeyBackupRouter({ gateway, tempStorage, config, keyBackupStore });
  app.use('/key-backup', auth, createRateLimiter({ windowMs: 60_000, max: 10 }), keyBackupRouter);

  app.get('/', (req, res) => {
    res.json({
      service: 'aegisvault-bridge',
      endpoints: [
        'GET /ping',
        'POST /auth/session',
        'POST /auth/refresh',
        'POST /auth/logout',
        'POST /auth/logout-all',
        'GET /auth/me',
        'GET /auth/devices',
        'PUT /auth/recovery-envelope',
        'GET /auth/recovery-envelope',
        'GET /health',
        'POST /upload',
        'GET /stream/:messageId',
        'GET /items',
        'GET /items/changes',
        'GET /items/:id',
        'PATCH /items/:id',
        'DELETE /items/:id',
        'POST /backup-index',
        'POST /key-backup',
        'GET /key-backup/latest',
        'GET /latest-index',
        'POST /items/:id/trash',
        'POST /items/:id/restore',
        'POST /items/trash/purge',
      ],
      docs: 'https://github.com/rsak0730-cmyk/100-/tree/arena/a06d99f3-100/aegisvault',
    });
  });

  app.use(notFoundHandler);
  app.use(errorHandler);

  logger.info('express app assembled');
  return app;
}
