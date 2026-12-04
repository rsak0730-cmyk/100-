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
