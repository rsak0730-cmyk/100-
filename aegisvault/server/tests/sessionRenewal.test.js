/**
 * Session renewal hardening: the behaviours behind the recurring
 * "Session expired" reports.
 *
 *  - Access tokens expire on schedule and refresh recovers the session
 *    without re-login; refresh tokens expire on their own longer schedule.
 *  - Re-presenting a just-rotated refresh token inside the grace window
 *    (lost response / duplicate concurrent refresh) rotates again instead
 *    of revoking every session; presenting it after the window is still
 *    treated as theft and revokes everything.
 *  - Concurrent refreshes of one token all succeed (CAS + grace re-read)
 *    and never revoke the family.
 *  - A new service instance over the same store (the Postgres-across-
 *    restart shape) keeps sessions alive; a fresh memory store does not —
 *    which is exactly why DATABASE_URL must be set on the bridge.
 *
 * The clock is injected, so TTL/grace boundaries are exercised by advancing
 * time, not by sleeping.
 */
import { test } from 'node:test';
import assert from 'node:assert/strict';

import { createSessionService } from '../src/auth/sessionService.js';
import { createMemoryAccountStore } from '../src/store/AccountStore.js';

const CLAIMS = {
  uid: 'uid-ada',
  email: 'ada@example.com',
  emailVerified: true,
  providers: ['google.com'],
};

function fakeVerifier() {
  return {
    async verifyIdToken(token) {
      if (token !== 'firebase-token') throw new Error('bad token');
      return { ...CLAIMS };
    },
  };
}

function harness({ startMs = 1_700_000_000_000, accessTtlSec = 3600, refreshTtlSec = 2_592_000, refreshReuseGraceSec = 60 } = {}) {
  const store = createMemoryAccountStore();
  let nowMs = startMs;
  const service = createSessionService({
    verifier: fakeVerifier(),
    store,
    accessTtlSec,
    refreshTtlSec,
    refreshReuseGraceSec,
    now: () => nowMs,
  });
  return {
    store,
    service,
    now: () => nowMs,
    advance: (ms) => { nowMs += ms; },
  };
}

async function assertUnauthorized(promise, messagePart) {
  await assert.rejects(promise, (error) => {
    assert.equal(error.status ?? error.httpStatus, 401, `expected 401, got: ${error.message}`);
    if (messagePart) assert.match(error.message, new RegExp(messagePart));
    return true;
  });
}

test('access expiry recovers via refresh; refresh expiry is final', async () => {
  const h = harness();
  const first = await h.service.exchangeIdToken('firebase-token');
  assert.ok(await h.service.authenticateAccessToken(first.accessToken));

  // One second past the access TTL: access dead, refresh still golden.
  h.advance(3_600_000 + 1_000);
  assert.equal(await h.service.authenticateAccessToken(first.accessToken), null);
  const renewed = await h.service.refreshSession(first.refreshToken);
  assert.ok(await h.service.authenticateAccessToken(renewed.accessToken));

  // Past the (renewed) refresh TTL, with no successful refresh in between:
  // genuinely over — a fresh exchange is the only way back.
  h.advance(2_592_000_000 + 1_000);
  await assertUnauthorized(h.service.refreshSession(renewed.refreshToken), 'expired');
});

test('reuse inside the grace window rotates again and keeps the family alive', async () => {
  const h = harness();
  const first = await h.service.exchangeIdToken('firebase-token');
  const rotated = await h.service.refreshSession(first.refreshToken);

  // 10s later the client re-presents the retired token (its first refresh
  // response was lost to a timeout). Benign: rotate once more.
  h.advance(10_000);
  const retried = await h.service.refreshSession(first.refreshToken);
  assert.notEqual(retried.refreshToken, rotated.refreshToken);
  assert.ok(await h.service.authenticateAccessToken(retried.accessToken));
  assert.equal(await h.service.authenticateAccessToken(rotated.accessToken), null);

  // Once the ORIGINAL token's own grace has elapsed (61s after ITS
  // retirement, even though the session rotated again since), it is simply
  // stale: invalid, but no mass revocation. Note the intermediate token is
  // now the immediate predecessor, so its replay would be theft — T0 is not.
  h.advance(51_000);
  await assertUnauthorized(h.service.refreshSession(first.refreshToken), 'Invalid');
  assert.ok(await h.service.authenticateAccessToken(retried.accessToken));
});

test('reuse after the grace window is theft: every session is revoked', async () => {
  const h = harness({ refreshReuseGraceSec: 60 });
  const first = await h.service.exchangeIdToken('firebase-token');
  const otherDevice = await h.service.exchangeIdToken('firebase-token');
  const rotated = await h.service.refreshSession(first.refreshToken);

  // 61s after rotation the retired token resurfaces: replay = theft signal.
  h.advance(61_000);
  await assertUnauthorized(h.service.refreshSession(first.refreshToken), 'revoked');
  assert.equal(await h.service.authenticateAccessToken(rotated.accessToken), null);
  assert.equal(await h.service.authenticateAccessToken(otherDevice.accessToken), null);
  await assertUnauthorized(h.service.refreshSession(rotated.refreshToken), 'Invalid');
});

test('a zero grace window restores strict replay revocation', async () => {
  const h = harness({ refreshReuseGraceSec: 0 });
  const first = await h.service.exchangeIdToken('firebase-token');
  const rotated = await h.service.refreshSession(first.refreshToken);
  await assertUnauthorized(h.service.refreshSession(first.refreshToken), 'revoked');
  assert.equal(await h.service.authenticateAccessToken(rotated.accessToken), null);
});

test('concurrent refreshes of one token all succeed and never revoke', async () => {
  const h = harness();
  const first = await h.service.exchangeIdToken('firebase-token');

  const results = await Promise.all([
    h.service.refreshSession(first.refreshToken),
    h.service.refreshSession(first.refreshToken),
    h.service.refreshSession(first.refreshToken),
    h.service.refreshSession(first.refreshToken),
    h.service.refreshSession(first.refreshToken),
  ]);
  // Every caller got a usable pair; exactly the last writer's pair is the
  // live one, the rest were superseded by later rotations in the same burst.
  const live = [];
  for (const r of results) {
    if (await h.service.authenticateAccessToken(r.accessToken)) live.push(r);
  }
  assert.equal(live.length, 1);

  // The family survived: the live pair refreshes normally afterwards.
  const next = await h.service.refreshSession(live[0].refreshToken);
  assert.ok(await h.service.authenticateAccessToken(next.accessToken));
  const sessions = await h.store.listSessions(live[0].account.id);
  assert.equal(sessions.length, 1);
  assert.equal(sessions[0].revokedAt, null);
});

test('sessions survive a service restart over the same store (Postgres shape)', async () => {
  const h = harness();
  const first = await h.service.exchangeIdToken('firebase-token');

  // New service instance, same backing store: what a Render restart looks
  // like against Postgres. Access + refresh both keep working.
  const restarted = createSessionService({
    verifier: fakeVerifier(),
    store: h.store,
    now: h.now,
  });
  assert.ok(await restarted.authenticateAccessToken(first.accessToken));
  const renewed = await restarted.refreshSession(first.refreshToken);
  assert.ok(await restarted.authenticateAccessToken(renewed.accessToken));
});

test('a fresh memory store knows nothing: no DATABASE_URL means no persistence', async () => {
  const h = harness();
  const first = await h.service.exchangeIdToken('firebase-token');

  const amnesiac = createSessionService({
    verifier: fakeVerifier(),
    store: createMemoryAccountStore(),
    now: h.now,
  });
  assert.equal(await amnesiac.authenticateAccessToken(first.accessToken), null);
  await assertUnauthorized(amnesiac.refreshSession(first.refreshToken), 'Invalid');
});

test('store rotation is compare-and-swap on the presented refresh hash', async () => {
  const h = harness();
  const first = await h.service.exchangeIdToken('firebase-token');
  const sessions = await h.store.listSessions(first.account.id);
  assert.equal(sessions.length, 1);
  const session = sessions[0];

  const pair = {
    accessHash: 'a'.repeat(64),
    refreshHash: 'b'.repeat(64),
    accessExpiresAt: new Date(h.now() + 3_600_000).toISOString(),
    refreshExpiresAt: new Date(h.now() + 2_592_000_000).toISOString(),
    rotatedAt: new Date(h.now()).toISOString(),
    rotatedAtMs: h.now(),
  };
  // Wrong expectation: no-op, row untouched.
  assert.equal(await h.store.rotateSession(session.id, 'c'.repeat(64), pair), null);
  const untouched = await h.store.getSessionById(session.id);
  assert.equal(untouched.refreshRotatedAt, null);

  // Right expectation: rotates and stamps the rotation time.
  const rotated = await h.store.rotateSession(session.id, session.refreshHash, pair);
  assert.ok(rotated);
  assert.equal(rotated.prevRefreshHash, session.refreshHash);
  assert.equal(rotated.refreshRotatedAt, pair.rotatedAt);
  assert.deepEqual(rotated.prevRefreshHashes, [{ hash: session.refreshHash, retiredAtMs: h.now() }]);
});
