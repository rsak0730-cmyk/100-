/**
 * TELEVAULT session service: exchanges verified Firebase identity for
 * short-lived, server-side bridge sessions.
 *
 * Token model (never a permanent bearer baked into the APK):
 *  - Access tokens are opaque 256-bit random strings, TTL 1h by default,
 *    stored only as SHA-256 hashes. Presented as `Authorization: Bearer`.
 *  - Refresh tokens are opaque 256-bit random strings, TTL 30d by default,
 *    single-use with rotation: every refresh mints a new pair and retires
 *    the presented token. Presenting an already-rotated token is treated
 *    as theft — every session for that account is revoked — EXCEPT inside
 *    a short reuse grace window right after rotation. A refresh whose
 *    response was lost to a timeout, or a duplicate concurrent refresh,
 *    legitimately re-presents the just-retired token; punishing that with
 *    total revocation logged users out of healthy sessions whenever the
 *    bridge was slow to wake ("Session expired" on cold start). Inside
 *    the window the retry simply rotates again; outside it, replay is
 *    treated as theft exactly as before.
 *  - Logout / logout-all / device list operate on these server records,
 *    so revocation is immediate — there is no long-lived credential to
 *    chase after a theft report.
 *
 * The Firebase ID token is the ONLY way in. Account ids are never accepted
 * from the client at any point.
 */
import { randomBytes } from 'node:crypto';
import { hashToken } from '../store/AccountStore.js';
import { unauthorized, forbidden } from '../lib/errors.js';
import { IdTokenError } from './idTokenVerifier.js';

function newToken() {
  return randomBytes(32).toString('base64url');
}

function publicAccount(account) {
  return {
    id: account.id,
    email: account.email,
    emailVerified: account.emailVerified,
    providers: account.providers,
    status: account.status,
    quotaBytes: account.quotaBytes ?? null,
    createdAt: account.createdAt,
    lastLoginAt: account.lastLoginAt,
  };
}

/**
 * @param {object} deps
 * @param {ReturnType<import('./idTokenVerifier.js').createIdTokenVerifier>} deps.verifier
 *        null when Firebase is not configured (exchange then 501s upstream).
 * @param {ReturnType<import('../store/AccountStore.js').createMemoryAccountStore>} deps.store
 * @param {number} [deps.accessTtlSec]
 * @param {number} [deps.refreshTtlSec]
 * @param {number} [deps.refreshReuseGraceSec] post-rotation reuse grace
 * @param {() => number} [deps.now]
 */
export function createSessionService({ verifier, store, accessTtlSec = 3600, refreshTtlSec = 2592000, refreshReuseGraceSec = 60, now = Date.now }) {
  const accessMs = accessTtlSec * 1000;
  const refreshMs = refreshTtlSec * 1000;
  const reuseGraceMs = Math.max(0, refreshReuseGraceSec) * 1000;

  function tokenPair(accessExpiresAtMs, refreshExpiresAtMs) {
    const accessToken = newToken();
    const refreshToken = newToken();
    return {
      accessToken,
      refreshToken,
      accessHash: hashToken(accessToken),
      refreshHash: hashToken(refreshToken),
      accessExpiresAt: new Date(accessExpiresAtMs).toISOString(),
      refreshExpiresAt: new Date(refreshExpiresAtMs).toISOString(),
    };
  }

  async function exchangeIdToken(idToken, { deviceLabel } = {}) {
    if (!verifier) {
      const error = new Error('Firebase auth is not configured on this bridge');
      error.code = 'AUTH_NOT_CONFIGURED';
      throw error;
    }
    let claims;
    try {
      claims = await verifier.verifyIdToken(idToken);
    } catch (error) {
      if (error instanceof IdTokenError) {
        throw unauthorized('Invalid or expired sign-in token');
      }
      throw error;
    }
    // Email-verification enforcement (defense in depth behind the client's
    // verify gate): an identity carrying an email address that has not been
    // verified gets NO session. Without this, anyone could mint a token
    // for an unverified address and reach vault routes the moment
    // AUTH_REQUIRED flips, bypassing the Android verify screen entirely.
    // Google identities arrive verified from Firebase; `code` is stable so
    // the client can route back to the verify screen instead of erroring.
    // (Email-less identities, e.g. a future phone sign-in, are unaffected.)
    if (!claims.emailVerified && claims.email) {
      throw forbidden('Please verify your email before signing in', {
        code: 'EMAIL_NOT_VERIFIED',
      });
    }
    const account = await store.upsertAccountByFirebaseUid({
      firebaseUid: claims.uid,
      email: claims.email,
      emailVerified: claims.emailVerified,
      providers: claims.providers,
    });
    if (account.status !== 'active') {
      throw forbidden('This account is disabled');
    }
    const nowMs = now();
    const pair = tokenPair(nowMs + accessMs, nowMs + refreshMs);
    await store.createSession({
      accountId: account.id,
      accessHash: pair.accessHash,
      refreshHash: pair.refreshHash,
      deviceLabel: typeof deviceLabel === 'string' && deviceLabel ? deviceLabel.slice(0, 120) : null,
      accessExpiresAt: pair.accessExpiresAt,
      refreshExpiresAt: pair.refreshExpiresAt,
    });
    return {
      account: publicAccount(account),
      accessToken: pair.accessToken,
      refreshToken: pair.refreshToken,
      accessExpiresAt: pair.accessExpiresAt,
      refreshExpiresAt: pair.refreshExpiresAt,
    };
  }

  async function refreshSession(refreshToken) {
    if (typeof refreshToken !== 'string' || !refreshToken) {
      throw unauthorized('Invalid refresh token');
    }
    const hash = hashToken(refreshToken);
    // Bounded re-read loop: a lost CAS race means a concurrent refresh (or a
    // lost-response retry) rotated first; re-reading lets this call land on
    // the grace path below instead of failing — or worse, revoking.
    for (let attempt = 0; attempt < 10; attempt += 1) {
      const session = await store.findSessionByRefreshHash(hash);
      if (!session || session.revokedAt) throw unauthorized('Invalid refresh token');

      const nowMs = now();
      const isCurrent = session.refreshHash === hash;
      // Recent retirees (bounded ring, newest first). A burst of concurrent
      // refreshes chains several rotations, so a benign duplicate can hold
      // a token more than one generation back — but only the immediate
      // predecessor is theft evidence after the window; older ring entries
      // are simply stale.
      const retirees = session.prevRefreshHashes ?? [];
      const isImmediatePrev = !isCurrent && session.prevRefreshHash === hash;
      const retiredEntry = retirees.find((e) => e.hash === hash);
      const isRetired = isImmediatePrev || (!isCurrent && retiredEntry !== undefined);
      if (isRetired) {
        // Grace is measured from THIS token's retirement, so repeatedly
        // replaying one stolen token cannot keep extending its own window.
        const retiredAtMs =
          retiredEntry?.retiredAtMs ??
          (session.refreshRotatedAt ? Date.parse(session.refreshRotatedAt) : NaN);
        const withinGrace =
          reuseGraceMs > 0 && Number.isFinite(retiredAtMs) && nowMs - retiredAtMs <= reuseGraceMs;
        if (!withinGrace) {
          if (isImmediatePrev) {
            await store.revokeAllSessions(session.accountId);
            throw unauthorized('Session revoked');
          }
          throw unauthorized('Invalid refresh token');
        }
        // Inside the window: benign retry (lost response / duplicate).
      } else if (!isCurrent) {
        throw unauthorized('Invalid refresh token');
      }
      if (Date.parse(session.refreshExpiresAt) <= nowMs) {
        throw unauthorized('Refresh token expired');
      }
      const account = await store.getAccountById(session.accountId);
      if (!account || account.status !== 'active') {
        await store.revokeAllSessions(session.accountId).catch(() => {});
        throw unauthorized('Session revoked');
      }
      const pair = tokenPair(nowMs + accessMs, nowMs + refreshMs);
      const rotated = await store.rotateSession(session.id, session.refreshHash, {
        accessHash: pair.accessHash,
        refreshHash: pair.refreshHash,
        accessExpiresAt: pair.accessExpiresAt,
        refreshExpiresAt: pair.refreshExpiresAt,
        rotatedAt: new Date(nowMs).toISOString(),
        rotatedAtMs: nowMs,
      });
      if (rotated && !rotated.revokedAt) {
        return {
          account: publicAccount(account),
          accessToken: pair.accessToken,
          refreshToken: pair.refreshToken,
          accessExpiresAt: pair.accessExpiresAt,
          refreshExpiresAt: pair.refreshExpiresAt,
        };
      }
      // CAS lost the race: loop and re-decide against the winner's row.
    }
    throw unauthorized('Invalid refresh token');
  }

  /**
   * Resolves an access token to { account, session } or null. Expiry,
   * revocation and account status are all enforced here, server-side.
   */
  async function authenticateAccessToken(accessToken) {
    if (typeof accessToken !== 'string' || !accessToken) return null;
    const session = await store.findSessionByAccessHash(hashToken(accessToken));
    if (!session || session.revokedAt) return null;
    if (Date.parse(session.accessExpiresAt) <= now()) return null;
    const account = await store.getAccountById(session.accountId);
    if (!account || account.status !== 'active') return null;
    return { account, session };
  }

  async function logout(accessToken) {
    const auth = await authenticateAccessToken(accessToken);
    if (!auth) return false;
    await store.revokeSession(auth.session.id);
    return true;
  }

  async function logoutAll(accountId) {
    return store.revokeAllSessions(accountId);
  }

  async function listDevices(accountId, currentSessionId = null) {
    const sessions = await store.listSessions(accountId);
    return sessions.map((s) => ({
      id: s.id,
      deviceLabel: s.deviceLabel,
      createdAt: s.createdAt,
      lastUsedAt: s.lastUsedAt,
      accessExpiresAt: s.accessExpiresAt,
      refreshExpiresAt: s.refreshExpiresAt,
      // "Current" is the session presenting this very request — the device
      // in the caller's hand. Liveness is visible via the timestamps.
      current: currentSessionId !== null && s.id === currentSessionId,
    }));
  }

  /**
   * Revoke one device session owned by the account. Returns 'revoked',
   * 'not-found' (unknown id, another account's session, or already revoked
   * — deliberately indistinguishable), or 'current' when the target is the
   * requesting session itself (that one ends via logout instead).
   */
  async function revokeDevice(accountId, sessionId, currentSessionId) {
    const target = await store.getSessionById(sessionId);
    if (!target || target.accountId !== accountId || target.revokedAt) return 'not-found';
    if (currentSessionId && sessionId === currentSessionId) return 'current';
    const revoked = await store.revokeSession(sessionId);
    return revoked ? 'revoked' : 'not-found';
  }

  /** Revoke every session except the requesting one ("sign out elsewhere"). */
  async function revokeOtherDevices(accountId, currentSessionId) {
    return store.revokeOtherSessions(accountId, currentSessionId);
  }

  return {
    store,
    exchangeIdToken,
    refreshSession,
    authenticateAccessToken,
    logout,
    logoutAll,
    listDevices,
    revokeDevice,
    revokeOtherDevices,
    publicAccount,
    refreshReuseGraceSec,
  };
}
