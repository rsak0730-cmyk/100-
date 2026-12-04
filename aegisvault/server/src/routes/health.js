/**
 * GET /ping    - public, must answer instantly so the Android app can wake the
 *                Render instance on unlock without waiting for Supabase/Telegram.
 * GET /health  - authenticated deep check (store + optional Telegram probe).
 */
import { logger } from '../lib/logger.js';

const log = logger.child({ mod: 'health' });

export function createHealthHandlers({ store, gateway, config, startedAt = Date.now() }) {
  const ping = (req, res) => {
    res.set('Cache-Control', 'no-store');
    res.status(200).json({
      ok: true,
      service: 'aegisvault-bridge',
      uptimeSeconds: Math.round((Date.now() - startedAt) / 1000),
      time: new Date().toISOString(),
    });
  };

  const health = async (req, res, next) => {
    try {
      const deep = req.query.deep === '1' || req.query.deep === 'true';
      const checks = { store: 'skipped', telegram: 'skipped' };
      const telegram = typeof gateway.status === 'function' ? gateway.status() : {};

      try {
        const stats = await store.stats();
        checks.store = 'ok';
        checks.items = stats.items;
      } catch (error) {
        checks.store = 'error';
        checks.storeError = error.message;
      }

      if (deep) {
        try {
          const probe = await gateway.probe();
          checks.telegram = 'ok';
          checks.telegramLatencyMs = probe.latencyMs;
        } catch (error) {
          checks.telegram = 'error';
          checks.telegramError = error.message;
          log.warn('deep health check failed', { message: error.message });
        }
      }

      const healthy = checks.store !== 'error' && checks.telegram !== 'error';
      res.status(healthy ? 200 : 503).json({
        ok: healthy,
        store: store.kind,
        checks,
        telegram,
        limits: {
          maxUploadMb: config.limits.maxUploadMb,
          maxConcurrentStreams: config.limits.maxConcurrentStreams,
        },
        uptimeSeconds: Math.round((Date.now() - startedAt) / 1000),
        memoryMb: Math.round(process.memoryUsage().rss / (1024 * 1024)),
      });
    } catch (error) {
      next(error);
    }
  };

  return { ping, health };
}
