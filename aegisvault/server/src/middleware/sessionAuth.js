/**
 * Vault-route authentication, in two modes:
 *
 *  - Legacy (default, `AUTH_REQUIRED` unset/false): delegates to the
 *    existing shared-secret bearer middleware byte-for-byte, so today's
 *    single-owner deployments behave exactly as before.
 *  - Mandatory auth (`AUTH_REQUIRED=true`, only after the existing-owner
 *    migration): requires a short-lived TELEVAULT session token issued
 *    by POST /auth/session. The shared secret alone is NOT accepted on
 *    vault routes in this mode — that is the point of the migration.
 *    `req.account` / `req.session` are attached for ownership checks.
 */
import { createAuthMiddleware } from './auth.js';
import { unauthorized } from '../lib/errors.js';

export function createVaultAuthMiddleware({ config, sessionService }) {
  const legacy = createAuthMiddleware(config.vaultSecret);
  const mandatory = config.auth?.required === true;

  return async function requireVaultAuth(req, res, next) {
    if (!mandatory) return legacy(req, res, next);
    const header = req.get('authorization') ?? '';
    const match = /^Bearer\s+(.+)$/i.exec(header.trim());
    const token = match ? match[1].trim() : null;
    if (!token) {
      res.set('WWW-Authenticate', 'Bearer realm="aegisvault"');
      return next(unauthorized('A TELEVAULT session token is required'));
    }
    try {
      const auth = await sessionService.authenticateAccessToken(token);
      if (!auth) {
        res.set('WWW-Authenticate', 'Bearer realm="aegisvault"');
        return next(unauthorized('Invalid or expired session token'));
      }
      req.account = auth.account;
      req.session = auth.session;
      req.vaultAuthenticated = true;
      return next();
    } catch (error) {
      return next(error);
    }
  };
}
