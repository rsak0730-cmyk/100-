/**
 * Dependency-free fixed-window rate limiter.
 *
 * Render's free tier gives one small CPU, so a tiny limiter is enough to stop
 * a leaked VAULT_API_SECRET from being brute-forced, or a client bug from
 * exhausting the Telegram account's flood budget.
 */
export function createRateLimiter({ windowMs = 60_000, max = 240, keyFn } = {}) {
  const buckets = new Map();
  const key = keyFn ?? ((req) => req.ip || 'unknown');

  const sweep = setInterval(() => {
    const now = Date.now();
    for (const [bucketKey, bucket] of buckets) {
      if (bucket.resetAt <= now) buckets.delete(bucketKey);
    }
  }, windowMs);
  if (typeof sweep.unref === 'function') sweep.unref();

  return function rateLimit(req, res, next) {
    const now = Date.now();
    const bucketKey = key(req);
    let bucket = buckets.get(bucketKey);
    if (!bucket || bucket.resetAt <= now) {
      bucket = { count: 0, resetAt: now + windowMs };
      buckets.set(bucketKey, bucket);
    }
    bucket.count += 1;
    res.set('X-RateLimit-Limit', String(max));
    res.set('X-RateLimit-Remaining', String(Math.max(0, max - bucket.count)));
    if (bucket.count > max) {
      const retryAfter = Math.ceil((bucket.resetAt - now) / 1000);
      res.set('Retry-After', String(retryAfter));
      res.status(429).json({
        error: { message: 'Too many requests', retryAfter, code: 'RATE_LIMITED' },
      });
      return;
    }
    next();
  };
}
