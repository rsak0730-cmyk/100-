import test from 'node:test';
import assert from 'node:assert/strict';
import { generateKeyPairSync, sign as cryptoSign } from 'node:crypto';

import {
  createIdTokenVerifier,
  IdTokenError,
} from '../src/auth/idTokenVerifier.js';

const PROJECT_ID = 'demo-project';
const KID = 'test-key-1';
const NOW_MS = 1_800_000_000_000;
const NOW_SEC = Math.floor(NOW_MS / 1000);

const { publicKey, privateKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });

function b64url(input) {
  return Buffer.from(input).toString('base64url');
}

function signToken(payload, { header = {}, key = privateKey } = {}) {
  const headerSeg = b64url(JSON.stringify({ alg: 'RS256', kid: KID, typ: 'JWT', ...header }));
  const payloadSeg = b64url(JSON.stringify(payload));
  const signingInput = Buffer.from(`${headerSeg}.${payloadSeg}`, 'utf8');
  const signature = cryptoSign('RSA-SHA256', signingInput, key).toString('base64url');
  return `${headerSeg}.${payloadSeg}.${signature}`;
}

function validPayload(overrides = {}) {
  return {
    iss: `https://securetoken.google.com/${PROJECT_ID}`,
    aud: PROJECT_ID,
    sub: 'firebase-uid-123',
    iat: NOW_SEC - 30,
    exp: NOW_SEC + 3300,
    auth_time: NOW_SEC - 30,
    email: 'ada@example.com',
    email_verified: true,
    firebase: { identities: { password: ['ada@example.com'] } },
    ...overrides,
  };
}

function makeVerifier() {
  return createIdTokenVerifier({
    projectId: PROJECT_ID,
    now: () => NOW_MS,
    resolveKey: async (kid) => (kid === KID ? publicKey : null),
  });
}

async function expectCode(promise, code) {
  await assert.rejects(promise, (error) => {
    assert.ok(error instanceof IdTokenError, `expected IdTokenError, got ${error}`);
    assert.equal(error.code, code);
    return true;
  });
}

test('valid token verifies and maps claims', async () => {
  const verifier = makeVerifier();
  const claims = await verifier.verifyIdToken(signToken(validPayload()));
  assert.equal(claims.uid, 'firebase-uid-123');
  assert.equal(claims.email, 'ada@example.com');
  assert.equal(claims.emailVerified, true);
  assert.deepEqual(claims.providers, ['password']);
});

test('wrong audience is rejected', async () => {
  const verifier = makeVerifier();
  await expectCode(
    verifier.verifyIdToken(signToken(validPayload({ aud: 'other-project' }))),
    'TOKEN_AUDIENCE_INVALID',
  );
});

test('wrong issuer is rejected', async () => {
  const verifier = makeVerifier();
  await expectCode(
    verifier.verifyIdToken(
      signToken(validPayload({ iss: 'https://securetoken.google.com/other-project' })),
    ),
    'TOKEN_ISSUER_INVALID',
  );
});

test('expired token is rejected', async () => {
  const verifier = makeVerifier();
  await expectCode(
    verifier.verifyIdToken(signToken(validPayload({ exp: NOW_SEC - 3600 }))),
    'TOKEN_EXPIRED',
  );
});

test('tampered payload fails signature verification', async () => {
  const verifier = makeVerifier();
  const token = signToken(validPayload());
  const [headerSeg, , signatureSeg] = token.split('.');
  const forgedPayload = b64url(JSON.stringify(validPayload({ sub: 'attacker-uid' })));
  await expectCode(
    verifier.verifyIdToken(`${headerSeg}.${forgedPayload}.${signatureSeg}`),
    'TOKEN_SIGNATURE_INVALID',
  );
});

test('non-RS256 alg is rejected before signature check', async () => {
  const verifier = makeVerifier();
  await expectCode(
    verifier.verifyIdToken(signToken(validPayload(), { header: { alg: 'HS256' } })),
    'TOKEN_ALG_REJECTED',
  );
});

test('unknown kid is rejected', async () => {
  const verifier = makeVerifier();
  await expectCode(
    verifier.verifyIdToken(signToken(validPayload(), { header: { kid: 'no-such-key' } })),
    'TOKEN_KID_UNKNOWN',
  );
});

test('malformed tokens are rejected', async () => {
  const verifier = makeVerifier();
  await expectCode(verifier.verifyIdToken('not-a-jwt'), 'TOKEN_MALFORMED');
  await expectCode(verifier.verifyIdToken(''), 'TOKEN_MALFORMED');
  await expectCode(verifier.verifyIdToken(undefined), 'TOKEN_MALFORMED');
});

test('no project id means auth is not configured', () => {
  assert.equal(createIdTokenVerifier({ projectId: '' }), null);
  assert.equal(createIdTokenVerifier({}), null);
});
