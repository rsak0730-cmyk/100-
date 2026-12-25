/**
 * Firebase ID-token verification without trusting the client.
 *
 * The bridge NEVER accepts a client-supplied account id. The only way to
 * obtain a TELEVAULT session is to present a Firebase ID token whose
 * RS256 signature verifies against Google's published SecureToken signing
 * certificates and whose issuer/audience/expiry claims check out here,
 * server-side. The account key is the verified `sub` (Firebase UID) claim.
 *
 * Implementation notes:
 *  - No new dependency: public keys come from Google's X.509 endpoint
 *    (the same certificates the Admin SDK uses) and are parsed with
 *    `node:crypto`. Certificates are cached; an unknown `kid` triggers one
 *    refetch so key rotation does not lock users out.
 *  - `resolveKey(kid)` is injectable so tests can supply a generated
 *    keypair instead of touching the network.
 *  - Verification is deliberately boring: alg pinning, signature check,
 *    then claim checks. Any deviation is a hard reject, with a stable
 *    machine-readable `code` but no detail that helps an attacker.
 */
import { createPublicKey, verify as cryptoVerify, X509Certificate } from 'node:crypto';
import { logger } from '../lib/logger.js';

const log = logger.child({ mod: 'id-token-verifier' });

/** Google SecureToken signing certificates (kid -> PEM), one JSON object. */
export const FIREBASE_CERTS_URL =
  'https://www.googleapis.com/serviceaccount/v1/metadata/x509/securetoken@system.gserviceaccount.com';

export class IdTokenError extends Error {
  constructor(code, message) {
    super(message);
    this.name = 'IdTokenError';
    this.code = code;
  }
}

function reject(code, message) {
  throw new IdTokenError(code, message);
}

function decodeJsonSegment(segment) {
  let parsed;
  try {
    parsed = JSON.parse(Buffer.from(segment, 'base64url').toString('utf8'));
  } catch {
    reject('TOKEN_MALFORMED', 'ID token is not a well-formed JWT');
  }
  if (!parsed || typeof parsed !== 'object') {
    reject('TOKEN_MALFORMED', 'ID token is not a well-formed JWT');
  }
  return parsed;
}

/**
 * Default key source: fetch Google's SecureToken X.509 certificates and
 * cache the parsed public keys by `kid`.
 */
export function createGoogleSigningKeyResolver({ fetchImpl = fetch, certsUrl = FIREBASE_CERTS_URL } = {}) {
  const cache = new Map(); // kid -> KeyObject
  let fetchedAt = 0;

  async function refresh() {
    const response = await fetchImpl(certsUrl);
    if (!response.ok) {
      throw new IdTokenError('CERTS_UNAVAILABLE', 'Could not load signing certificates');
    }
    const certs = await response.json();
    cache.clear();
    for (const [kid, pem] of Object.entries(certs)) {
      try {
        cache.set(kid, new X509Certificate(pem).publicKey);
      } catch {
        log.warn('skipping unparsable signing certificate', { kid });
      }
    }
    fetchedAt = Date.now();
  }

  return async function resolveKey(kid) {
    const fresh = Date.now() - fetchedAt < 6 * 60 * 60 * 1000;
    if (!cache.has(kid) || !fresh) {
      await refresh();
    }
    return cache.get(kid) ?? null;
  };
}

/**
 * @param {object} options
 * @param {string} options.projectId Firebase project id (token audience).
 * @param {(kid: string) => Promise<object|null>} [options.resolveKey]
 *        kid -> KeyObject (or PEM/JWK accepted by createPublicKey).
 * @param {() => number} [options.now] clock in ms (injectable for tests)
 * @param {number} [options.clockToleranceSec] leeway for clock skew
 * @returns {{ verifyIdToken(token: string): Promise<object> } | null}
 *          null when no project id is configured (auth not configured).
 */
export function createIdTokenVerifier({ projectId, resolveKey, now = Date.now, clockToleranceSec = 60 } = {}) {
  if (!projectId) return null;
  const resolve = resolveKey ?? createGoogleSigningKeyResolver();

  async function verifyIdToken(token) {
    if (typeof token !== 'string' || token.length === 0 || token.length > 8192) {
      reject('TOKEN_MALFORMED', 'ID token is missing or oversized');
    }
    const parts = token.split('.');
    if (parts.length !== 3) reject('TOKEN_MALFORMED', 'ID token has the wrong shape');
    const [headerSeg, payloadSeg, signatureSeg] = parts;

    const header = decodeJsonSegment(headerSeg);
    if (header.alg !== 'RS256') reject('TOKEN_ALG_REJECTED', 'Unexpected signing algorithm');
    if (typeof header.kid !== 'string' || !header.kid) {
      reject('TOKEN_MALFORMED', 'ID token has no key id');
    }

    let key;
    try {
      const resolved = await resolve(header.kid);
      key = resolved && typeof resolved === 'object' && resolved.type === 'public'
        ? resolved
        : resolved
          ? createPublicKey(resolved)
          : null;
    } catch (error) {
      if (error instanceof IdTokenError) throw error;
      reject('CERTS_UNAVAILABLE', 'Could not load signing certificates');
    }
    if (!key) reject('TOKEN_KID_UNKNOWN', 'ID token signing key is not recognised');

    const signingInput = Buffer.from(`${headerSeg}.${payloadSeg}`, 'utf8');
    const signature = Buffer.from(signatureSeg, 'base64url');
    let signatureOk = false;
    try {
      signatureOk = cryptoVerify('RSA-SHA256', signingInput, key, signature);
    } catch {
      signatureOk = false;
    }
    if (!signatureOk) reject('TOKEN_SIGNATURE_INVALID', 'ID token signature did not verify');

    const claims = decodeJsonSegment(payloadSeg);
    const nowSec = Math.floor(now() / 1000);

    if (claims.iss !== `https://securetoken.google.com/${projectId}`) {
      reject('TOKEN_ISSUER_INVALID', 'ID token issuer does not match this project');
    }
    if (claims.aud !== projectId) {
      reject('TOKEN_AUDIENCE_INVALID', 'ID token audience does not match this project');
    }
    if (typeof claims.exp !== 'number' || claims.exp <= nowSec - clockToleranceSec) {
      reject('TOKEN_EXPIRED', 'ID token has expired');
    }
    if (typeof claims.iat !== 'number' || claims.iat > nowSec + clockToleranceSec) {
      reject('TOKEN_NOT_YET_VALID', 'ID token was issued in the future');
    }
    if (typeof claims.sub !== 'string' || !claims.sub || claims.sub.length > 128) {
      reject('TOKEN_SUBJECT_INVALID', 'ID token has no subject');
    }

    const providers = claims.firebase?.identities
      ? Object.keys(claims.firebase.identities)
      : [];
    return {
      uid: claims.sub,
      email: typeof claims.email === 'string' ? claims.email : null,
      emailVerified: claims.email_verified === true,
      providers,
      authTimeMs: typeof claims.auth_time === 'number' ? claims.auth_time * 1000 : null,
      expiresAtMs: claims.exp * 1000,
    };
  }

  return { verifyIdToken };
}
