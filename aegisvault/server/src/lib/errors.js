/**
 * Error type that the Express layer knows how to serialise.
 * Anything thrown that is not an HttpError becomes a generic 500.
 */
export class HttpError extends Error {
  /**
   * @param {number} status HTTP status code
   * @param {string} message Message safe to return to the client
   * @param {Record<string, unknown>} [details] Extra JSON fields
   */
  constructor(status, message, details) {
    super(message);
    this.name = 'HttpError';
    this.status = status;
    this.details = details;
  }
}

export const badRequest = (message, details) => new HttpError(400, message, details);
export const unauthorized = (message = 'Missing or invalid bearer token') =>
  new HttpError(401, message);
// Accepts details for the same reason as notFound below: stable client-facing
// codes (e.g. EMAIL_NOT_VERIFIED) must survive to the JSON response.
export const forbidden = (message = 'Forbidden', details) => new HttpError(403, message, details);
// Accepts details so callers can attach a stable `code` the Android client can
// branch on (for example NO_BACKUP, which the restore flow treats as "nothing to
// restore yet" rather than as a failure).
export const notFound = (message = 'Not found', details) => new HttpError(404, message, details);
export const upstream = (message, details) => new HttpError(502, message, details);
// 410: it existed and is permanently gone (deleted from the Telegram channel). Distinct
// from 404 so the client can drop its own copy instead of retrying.
export const gone = (message = 'Gone', details) => new HttpError(410, message, details);

/**
 * Detail keys that are safe to expose to clients. Anything else (internal
 * messages, stack traces from Telegram/Supabase) stays in the server log.
 */
const PUBLIC_DETAIL_KEYS = new Set([
  'field',
  'code',
  'retryAfter',
  'tgMessageId',
  'attempts',
  'reason',
  // Counts the client needs to act on a refusal (purge confirmation,
  // reconcile quorum) — numbers only, never internal state.
  'count',
  'checked',
  'missing',
]);

export function publicDetails(details) {
  if (!details || typeof details !== 'object') return {};
  const safe = {};
  for (const [key, value] of Object.entries(details)) {
    if (PUBLIC_DETAIL_KEYS.has(key)) safe[key] = value;
  }
  return safe;
}

/**
 * Normalises unknown throwables (including teleproto's RPC errors, which
 * carry `errorMessage`/`code`) into an HttpError.
 */
export function toHttpError(error) {
  if (error instanceof HttpError) return error;
  if (error && typeof error === 'object') {
    // teleproto RPC errors expose errorMessage like FLOOD_WAIT_42.
    const rpcMessage = error.errorMessage || error.message;
    if (typeof rpcMessage === 'string' && /^FLOOD_WAIT_(\d+)$/.test(rpcMessage)) {
      const seconds = Number(rpcMessage.match(/^FLOOD_WAIT_(\d+)$/)[1]);
      return new HttpError(429, `Telegram rate limit, retry in ${seconds}s`, {
        retryAfter: seconds,
      });
    }
    if (typeof rpcMessage === 'string' && rpcMessage.includes('FILE_REFERENCE_EXPIRED')) {
      return new HttpError(410, 'Telegram file reference expired; re-upload the item', {
        code: 'FILE_REFERENCE_EXPIRED',
      });
    }
  }
  return new HttpError(500, 'Internal server error');
}
