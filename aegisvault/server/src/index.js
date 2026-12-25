/**
 * AegisVault Bridge - process entry point.
 *
 * Boot order matters on Render's free tier, and it is the reason this file does
 * not simply await everything and then listen:
 *
 *   1. load config        (pure, fast, and the only step that may fail loudly)
 *   2. bind the port      so /ping answers the moment Render's health check
 *                         arrives, which is what stops the instance being
 *                         killed for not opening a port in time
 *   3. connect the store  and run the CREATE TABLE bootstrap
 *   4. warm Telegram      in the background
 *
 * Anything that needs the store or Telegram before they are ready is rejected
 * with a 503 that names the reason, rather than hanging the socket. That is why
 * the app takes factories here instead of ready-made singletons.
 */
import http from 'node:http';

import { getConfig } from './config.js';
import { logger, errorContext } from './lib/logger.js';
import { createApp } from './app.js';
import { createStore } from './store/index.js';
import { createTelegramGateway } from './telegram/client.js';
import { createTempStorage } from './services/tempStorage.js';

const log = logger.child({ mod: 'boot' });

async function main() {
  const config = getConfig();
  log.info('starting AegisVault Bridge', {
    nodeEnv: config.nodeEnv,
    port: config.port,
    maxUploadMb: config.limits.maxUploadMb,
    maxConcurrentStreams: config.limits.maxConcurrentStreams,
  });

  const tempStorage = createTempStorage({ ttlMs: config.limits.tempDirTtlMs });
  tempStorage.startSweeper();

  // The store and the gateway are built lazily and handed to the app as
  // providers. The listener is created before either is ready, so /ping is
  // answered during a cold start instead of queueing behind a TLS handshake to
  // Supabase.
  const storePromise = createStore(config).then((store) => {
    log.info('metadata store ready', { kind: store.kind });
    return store;
  });
  // Never let an unawaited rejection crash the process; /health reports it.
  storePromise.catch((error) => log.error('metadata store failed', errorContext(error)));

  const gatewayPromise = createTelegramGateway(config).then((gateway) => {
    log.info('telegram gateway ready');
    return gateway;
  });
  gatewayPromise.catch((error) => log.error('telegram gateway failed', errorContext(error)));

  const app = createApp({
    config,
    tempStorage,
    store: storePromise,
    gateway: gatewayPromise,
  });
  const server = http.createServer(app);

  // Render's free instances are slow; make sure idle sockets do not pin us.
  server.keepAliveTimeout = 65_000;
  server.headersTimeout = 66_000;
  server.requestTimeout = 0; // uploads can take minutes
  server.timeout = 0;

  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(config.port, '0.0.0.0', () => {
      server.off('error', reject);
      resolve();
    });
  });
  log.info('HTTP server listening', { url: `http://0.0.0.0:${config.port}` });

  let shuttingDown = false;
  const shutdown = async (signal) => {
    if (shuttingDown) return;
    shuttingDown = true;
    log.info('shutting down', { signal });
    tempStorage.stopSweeper();

    const forceExit = setTimeout(() => {
      log.error('shutdown timed out, forcing exit');
      process.exit(1);
    }, 10_000);
    forceExit.unref();

    await tempStorage.removeAllRequestDirs().catch(() => {});
    server.close();
    const gateway = await gatewayPromise.catch(() => null);
    const store = await storePromise.catch(() => null);
    await Promise.allSettled([
      new Promise((resolve) => server.close(resolve)),
      gateway?.close().catch((error) => log.warn('telegram close failed', errorContext(error))),
      // Release the pool so Render's scale-to-zero does not leave Supabase
      // holding connections for a process that no longer exists.
      store?.close?.().catch(() => {}),
    ]);
    clearTimeout(forceExit);
    log.info('shutdown complete');
    process.exit(0);
  };

  process.on('SIGTERM', () => shutdown('SIGTERM'));
  process.on('SIGINT', () => shutdown('SIGINT'));
  process.on('unhandledRejection', (reason) => {
    log.error('unhandled rejection', errorContext(reason));
  });
  process.on('uncaughtException', (error) => {
    log.error('uncaught exception', errorContext(error));
  });
}

main().catch((error) => {
  logger.error('fatal boot error', errorContext(error));
  // Explicit exit code so Render marks the deploy as failed.
  process.exit(1);
});
