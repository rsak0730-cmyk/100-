/**
 * Bearer-token gate. Everything except GET /ping requires it.
 */
import { safeEqual } from '../lib/crypto-utils.js';
import { unauthorized } from '../lib/errors.js';

export function createAuthMiddleware(secret) {
  if (!secret) throw new Error('createAuthMiddleware requires a secret');
  return function requireVaultSecret(req, res, next) {
    const header = req.get('authorization') ?? '';
    const match = /^Bearer\s+(.+)$/i.exec(header.trim());
    if (!match) {
      res.set('WWW-Authenticate', 'Bearer realm="aegisvault"');
      return next(unauthorized('Authorization header must be `Bearer <VAULT_API_SECRET>`'));
    }
    if (!safeEqual(match[1].trim(), secret)) {
      res.set('WWW-Authenticate', 'Bearer realm="aegisvault"');
      return next(unauthorized('Invalid vault API secret'));
    }
    req.vaultAuthenticated = true;
    return next();
  };
}
