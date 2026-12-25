/**
 * Builds the teleproto client and the gateway used by the HTTP layer.
 *
 * The StringSession is parsed lazily: an invalid TG_SESSION_STRING must not
 * crash the boot sequence, otherwise /ping could never wake the instance and
 * the Android app would report "server unreachable" instead of the real
 * configuration error.
 */
import { logger } from '../lib/logger.js';
import { resolveChannelRef } from './channelRef.js';

/**
 * @param {ReturnType<import('../config.js').getConfig>} config
 */
export async function createTelegramClient(config) {
  const { TelegramClient } = await import('teleproto');
  const { StringSession } = await import('teleproto/sessions');

  if (!config.telegram.session) {
    throw new Error(
      'TG_SESSION_STRING is not set. Generate it with `npm run generate-session` ' +
        '(it prints a string starting with "1"), then paste that value into the ' +
        'Render dashboard for TG_SESSION_STRING.',
    );
  }

  let session;
  try {
    session = new StringSession(config.telegram.session);
  } catch (error) {
    throw new Error(
      `TG_SESSION_STRING could not be parsed (${error.message}). ` +
        'Regenerate it with `npm run generate-session`; the value must be the ' +
        'StringSession printed by that script, without quotes or line breaks.',
    );
  }

  return new TelegramClient(session, config.telegram.apiId, config.telegram.apiHash, {
    connectionRetries: config.telegram.connectionRetries ?? 5,
    autoReconnect: true,
    useIPV6: false,
    // Render's free instances sleep; when we wake we want a fast, bounded
    // connect rather than a long hang behind a dead socket.
    timeout: 15,
    requestRetries: 3,
    downloadRetries: 3,
    retryDelay: 500,
    // Waits shorter than this are slept through inside teleproto and never
    // surface; longer ones reach our write queue, which paces and retries.
    floodSleepThreshold: config.telegram.floodSleepThreshold ?? 60,
    // Let several iterDownload streams share the connection pool. Four matches
    // the HTTP stream gate, so ExoPlayer seeking does not serialise behind a
    // single socket without opening more than the 512 MB instance can hold.
    maxConcurrentDownloads: config.telegram.maxConcurrentDownloads ?? 4,
  });
}

/**
 * @param {ReturnType<import('../config.js').getConfig>} config
 * @returns {Promise<import('./TelegramGateway.js').TelegramGateway>}
 */
export async function createTelegramGateway(config) {
  const { TelegramGateway } = await import('./TelegramGateway.js');
  const channel = resolveChannelRef(config.telegram.channel.raw ?? config.telegram.channel.value);
  let lastError = null;
  let attempts = 0;

  // The client is built lazily so that a broken session string produces a
  // clean 502 on /stream and /upload instead of a dead process.
  const factory = async () => {
    attempts += 1;
    try {
      const client = await createTelegramClient(config);
      lastError = null;
      return client;
    } catch (error) {
      lastError = error;
      throw error;
    }
  };

  const { createChannelRouter } = await import('./channelRouter.js');
  const channels = createChannelRouter(config.telegram);

  const gateway = new TelegramGateway({
    client: null,
    channel,
    channels,
    clientFactory: factory,
    uploadWorkers: config.telegram.uploadWorkers ?? 4,
    writeGapMs: config.telegram.writeGapMs ?? 1200,
    maxConcurrentDownloads: config.telegram.maxConcurrentDownloads ?? 4,
  });
  logger.info('Telegram gateway prepared', {
    channel: channel.display,
    channels: channels.all().map((ref) => ref.display),
    uploadWorkers: config.telegram.uploadWorkers ?? 4,
    floodSleepThreshold: config.telegram.floodSleepThreshold ?? 60,
  });

  // Warm the connection in the background; failures are reported by /health.
  gateway.ensureConnected().catch((error) => {
    logger.warn('initial Telegram connection failed; will retry on demand', {
      message: error.message,
      attempts,
    });
  });

  return gateway;
}

export function describeTelegramError(error) {
  return error?.message ?? String(error);
}
