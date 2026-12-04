/**
 * AegisVault Bridge - process entry point.
 *
 * Boot order matters on Render: bind the HTTP port *before* connecting to
 * Telegram/Supabase so /ping can wake the instance instantly while the
 * MTProto handshake is still in flight.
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

  const store = await createStore(config);
  // createTelegramGateway() builds the client lazily and warms the connection
  // in the background, so a bad session string cannot block the HTTP listener.
  const gateway = await createTelegramGateway(config);

  const app = createApp({ config, store, gateway, tempStorage });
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
    await Promise.allSettled([
      new Promise((resolve) => server.close(resolve)),
      gateway.close().catch((error) => log.warn('telegram close failed', errorContext(error))),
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
