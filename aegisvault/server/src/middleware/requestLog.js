/**
 * Minimal request logger with duration counters. Keeps Render logs readable
 * without pulling in morgan.
 */
import { randomToken } from '../lib/crypto-utils.js';
import { logger } from '../lib/logger.js';

const log = logger.child({ mod: 'access' });

export function requestLog(req, res, next) {
  const startedAt = process.hrtime.bigint();
  req.requestId = req.get('x-request-id') || randomToken(8);
  res.set('x-request-id', req.requestId);

  // A request is only written to the log when it *finishes*, so an upload that
  // stalls or is cut off part-way used to leave no trace at all and looked exactly
  // like "never reached the server". Record the start of anything that carries a
  // body, and record a connection that closed without an answer.
  const hasBody = req.method !== 'GET' && req.method !== 'HEAD' && req.method !== 'OPTIONS';
  if (hasBody) {
    log.info('request started', {
      reqId: req.requestId,
      method: req.method,
      path: req.originalUrl.split('?')[0],
      contentLength: req.get('content-length') ?? null,
      contentType: (req.get('content-type') ?? '').split(';')[0] || null,
    });
  }
  res.on('close', () => {
    if (res.writableFinished) return;
    log.warn('connection closed before a response was sent', {
      reqId: req.requestId,
      method: req.method,
      path: req.originalUrl.split('?')[0],
      ms: Math.round(Number(process.hrtime.bigint() - startedAt) / 1e6),
      bytesReceived: req.socket?.bytesRead ?? null,
    });
  });

  res.on('finish', () => {
    const durationMs = Number(process.hrtime.bigint() - startedAt) / 1e6;
    const entry = {
      reqId: req.requestId,
      method: req.method,
      path: req.originalUrl.split('?')[0],
      status: res.statusCode,
      ms: Math.round(durationMs),
    };
    if (req.path.startsWith('/stream/') && res.statusCode < 400) log.debug('request', entry);
    else log.info('request', entry);
  });

  next();
}
