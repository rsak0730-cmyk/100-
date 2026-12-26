/**
 * Vault-route authentication, in two modes:
 *
 *  - Transitional (default, `AUTH_REQUIRED` unset/false): BOTH credentials
 *    are accepted — the legacy shared secret (byte-for-byte the previous
 *    behaviour, so existing single-owner installs and files are unaffected)
 *    OR a short-lived TELEVAULT session token from POST /auth/session.
 *    Session-authenticated requests get `req.account` / `req.session`
 *    attached; legacy-secret requests keep `req.account` unset (the
 *    pre-migration owner). This dual acceptance is what lets new clients
 *    prove session tokens against vault routes before the migration flip.
 *  - Mandatory auth (`AUTH_REQUIRED=true`, only after the existing-owner
 *    migration): requires a TELEVAULT session token. The shared secret
 *    alone is NOT accepted on vault routes in this mode — that is the
 *    point of the migration. `req.account` / `req.session` are attached
 *    for ownership checks.
 */
import { createAuthMiddleware } from './auth.js';
import { safeEqual } from '../lib/crypto-utils.js';
import { unauthorized } from '../lib/errors.js';

function bearerToken(req) {
  const header = req.get('authorization') ?? '';
  const match = /^Bearer\s+(.+)$/i.exec(header.trim());
  return match ? match[1].trim() : null;
}

export function createVaultAuthMiddleware({ config, sessionService }) {
  const legacy = createAuthMiddleware(config.vaultSecret);
  const mandatory = config.auth?.required === true;

  return async function requireVaultAuth(req, res, next) {
    const token = bearerToken(req);

    if (!mandatory) {
      // Legacy secret first: identical acceptance (and identical rejection
      // shape, via the legacy middleware fallthrough) as before this mode
      // existed, so current clients see no behaviour change at all.
      if (token && config.vaultSecret && safeEqual(token, config.vaultSecret)) {
        req.vaultAuthenticated = true;
        return next();
      }
      if (token && sessionService) {
        try {
          const auth = await sessionService.authenticateAccessToken(token);
          if (auth) {
            req.account = auth.account;
            req.session = auth.session;
            req.vaultAuthenticated = true;
            return next();
          }
        } catch (error) {
          return next(error);
        }
      }
      return legacy(req, res, next);
    }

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
