/**
 * /auth/* — account sign-in, TELEVAULT session exchange/refresh, devices,
 * and the per-account recovery-envelope slot.
 *
 * Security posture:
 *  - POST /session is the only entry point and it demands a Firebase ID
 *    token verified server-side (see idTokenVerifier). No account id, no
 *    email, and no password is ever accepted or trusted from the client.
 *  - /refresh rotates single-use tokens; reuse of a rotated token revokes
 *    every session for the account (handled in the service).
 *  - The recovery-envelope slot stores an OPAQUE client-encrypted string.
 *    The server cannot decrypt it: the wrist key is derived on-device
 *    from the user's password / recovery key (see FIREBASE_SETUP.md).
 *    Storing it here only makes it *findable* after a reinstall, bound to
 *    the verified account instead of an anonymous device.
 *  - Nothing here logs tokens, emails beyond routine account ids, or any
 *    envelope content.
 */
import { Router } from 'express';
import { createHash } from 'node:crypto';
import { badRequest, unauthorized, notFound, HttpError } from '../lib/errors.js';

const MAX_ENVELOPE_CHARS = 65_536;

function bearerToken(req) {
  const header = req.get('authorization') ?? '';
  const match = /^Bearer\s+(.+)$/i.exec(header.trim());
  return match ? match[1].trim() : null;
}

export function createAuthRouter({ config, sessionService }) {
  const router = Router();

  async function requireSession(req) {
    const token = bearerToken(req);
    const auth = token ? await sessionService.authenticateAccessToken(token) : null;
    if (!auth) throw unauthorized('Invalid or expired access token');
    req.account = auth.account;
    req.session = auth.session;
    req.accessToken = token;
    return auth;
  }

  // Exchange a verified Firebase ID token for short-lived bridge sessions.
  router.post('/session', async (req, res, next) => {
    try {
      const { idToken, deviceLabel } = req.body ?? {};
      if (typeof idToken !== 'string' || !idToken) {
        throw badRequest('`idToken` is required');
      }
      let result;
      try {
        result = await sessionService.exchangeIdToken(idToken, { deviceLabel });
      } catch (error) {
        if (error && error.code === 'AUTH_NOT_CONFIGURED') {
          throw new HttpError(501, 'Firebase auth is not configured on this bridge', {
            code: 'AUTH_NOT_CONFIGURED',
          });
        }
        throw error;
      }
      res.status(200).json(result);
    } catch (error) {
      next(error);
    }
  });

  // Rotate a refresh token. The presented token is single-use.
  router.post('/refresh', async (req, res, next) => {
    try {
      const { refreshToken } = req.body ?? {};
      if (typeof refreshToken !== 'string' || !refreshToken) {
        throw badRequest('`refreshToken` is required');
      }
      const result = await sessionService.refreshSession(refreshToken);
      res.status(200).json(result);
    } catch (error) {
      next(error);
    }
  });

  router.post('/logout', async (req, res, next) => {
    try {
      const token = bearerToken(req);
      if (token) await sessionService.logout(token);
      res.status(204).end();
    } catch (error) {
      next(error);
    }
  });

  router.post('/logout-all', async (req, res, next) => {
    try {
      const { account } = await requireSession(req);
      const revoked = await sessionService.logoutAll(account.id);
      res.status(200).json({ revoked });
    } catch (error) {
      next(error);
    }
  });

  router.get('/me', async (req, res, next) => {
    try {
      const { account } = await requireSession(req);
      res.status(200).json({ account: sessionService.publicAccount(account) });
    } catch (error) {
      next(error);
    }
  });

  router.get('/devices', async (req, res, next) => {
    try {
      const { account, session } = await requireSession(req);
      const devices = await sessionService.listDevices(account.id, session.id);
      res.status(200).json({ devices });
    } catch (error) {
      next(error);
    }
  });

  // Revoke one other device. The current session cannot be revoked this
  // way (it ends via /logout); another account's session id reads as 404.
  router.delete('/devices/:id', async (req, res, next) => {
    try {
      const { account, session } = await requireSession(req);
      const outcome = await sessionService.revokeDevice(account.id, req.params.id, session.id);
      if (outcome === 'not-found') throw notFound('Device session not found');
      if (outcome === 'current') throw badRequest('Sign out to end the current session');
      res.status(200).json({ revoked: true });
    } catch (error) {
      next(error);
    }
  });

  // Sign out everywhere else: revoke all of the account's sessions except
  // the one presenting this request.
  router.post('/devices/revoke-others', async (req, res, next) => {
    try {
      const { account, session } = await requireSession(req);
      const revoked = await sessionService.revokeOtherDevices(account.id, session.id);
      res.status(200).json({ revoked });
    } catch (error) {
      next(error);
    }
  });

  // Recovery envelope (opaque to the server by design).
  router.put('/recovery-envelope', async (req, res, next) => {
    try {
      const { account } = await requireSession(req);
      const { envelope } = req.body ?? {};
      if (typeof envelope !== 'string' || !envelope || envelope.length > MAX_ENVELOPE_CHARS) {
        throw badRequest('`envelope` must be a non-empty string up to 64K characters');
      }
      const sha256 = createHash('sha256').update(envelope, 'utf8').digest('hex');
      await sessionService.store.setRecoveryEnvelope(account.id, envelope, sha256);
      res.status(200).json({ sha256, hasEnvelope: true });
    } catch (error) {
      next(error);
    }
  });

  router.get('/recovery-envelope', async (req, res, next) => {
    try {
      const { account } = await requireSession(req);
      if (!account.recoveryEnvelopeRef) {
        throw notFound('No recovery envelope stored for this account', {
          code: 'NO_RECOVERY_ENVELOPE',
        });
      }
      res.status(200).json({
        envelope: account.recoveryEnvelopeRef,
        sha256: account.recoveryEnvelopeSha256,
      });
    } catch (error) {
      next(error);
    }
  });

  return router;
}
