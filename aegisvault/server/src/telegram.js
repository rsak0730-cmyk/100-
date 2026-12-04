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
