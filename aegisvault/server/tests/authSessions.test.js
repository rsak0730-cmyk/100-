import test from 'node:test';
import assert from 'node:assert/strict';

import { buildApp, listen, TEST_SECRET } from './helpers/buildApp.js';
import { createMemoryAccountStore } from '../src/store/AccountStore.js';
import { IdTokenError } from '../src/auth/idTokenVerifier.js';

/** Fake Firebase verifier: token string -> verified claims, like the real one. */
function fakeVerifier() {
  const users = {
    'token-ada': {
      uid: 'uid-ada',
      email: 'shared@example.com',
      emailVerified: true,
      providers: ['password'],
    },
    // Same email, different provider UID: must stay a SEPARATE account.
    'token-grace': {
      uid: 'uid-grace',
      email: 'shared@example.com',
      emailVerified: true,
      providers: ['google.com'],
    },
    // Registered with email/password but never clicked the verification
    // link: the bridge must refuse to mint a session for this identity.
    'token-unverified': {
      uid: 'uid-unverified',
      email: 'new@example.com',
      emailVerified: false,
      providers: ['password'],
    },
  };
  return {
    async verifyIdToken(token) {
      const user = users[token];
      if (!user) throw new IdTokenError('TOKEN_SIGNATURE_INVALID', 'bad token');
      return { ...user, authTimeMs: Date.now(), expiresAtMs: Date.now() + 3_600_000 };
    },
  };
}

async function exchange(baseUrl, idToken) {
  const res = await fetch(`${baseUrl}/auth/session`, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ idToken, deviceLabel: 'Galaxy A14 5G' }),
  });
  return { status: res.status, body: res.status === 204 ? null : await res.json().catch(() => null) };
}

async function call(baseUrl, path, { method = 'GET', token, body } = {}) {
  const res = await fetch(`${baseUrl}${path}`, {
    method,
    headers: {
      ...(token ? { authorization: `Bearer ${token}` } : {}),
      ...(body ? { 'content-type': 'application/json' } : {}),
    },
    body: body ? JSON.stringify(body) : undefined,
  });
  return { status: res.status, body: res.status === 204 ? null : await res.json().catch(() => null) };
}

test('exchange rejects bad tokens and accepts verified ones', async () => {
  const { app } = buildApp({}, {
    accountStore: createMemoryAccountStore(),
    idTokenVerifier: fakeVerifier(),
  });
  const { baseUrl, close } = await listen(app);
  try {
    const bad = await exchange(baseUrl, 'token-forged');
    assert.equal(bad.status, 401);

    const good = await exchange(baseUrl, 'token-ada');
    assert.equal(good.status, 200);
    assert.equal(good.body.account.email, 'shared@example.com');
    assert.ok(good.body.accessToken);
    assert.ok(good.body.refreshToken);
    assert.notEqual(good.body.accessToken, good.body.refreshToken);

    const me = await call(baseUrl, '/auth/me', { token: good.body.accessToken });
    assert.equal(me.status, 200);
    assert.deepEqual(me.body.account, good.body.account);

    const unauthenticated = await call(baseUrl, '/auth/me');
    assert.equal(unauthenticated.status, 401);
  } finally {
    await close();
  }
});

test('unconfigured verifier reports 501 instead of trusting the client', async () => {
  const { app } = buildApp({}, {
    accountStore: createMemoryAccountStore(),
    idTokenVerifier: null,
  });
  const { baseUrl, close } = await listen(app);
  try {
    const res = await exchange(baseUrl, 'token-ada');
    assert.equal(res.status, 501);
    assert.equal(res.body.error.code, 'AUTH_NOT_CONFIGURED');
  } finally {
    await close();
  }
});

test('accounts are keyed by verified UID, never merged by email', async () => {
  const { app } = buildApp({}, {
    accountStore: createMemoryAccountStore(),
    idTokenVerifier: fakeVerifier(),
  });
  const { baseUrl, close } = await listen(app);
  try {
    const ada = await exchange(baseUrl, 'token-ada');
    const grace = await exchange(baseUrl, 'token-grace');
    assert.equal(ada.status, 200);
    assert.equal(grace.status, 200);
    assert.equal(ada.body.account.email, grace.body.account.email);
    assert.notEqual(ada.body.account.id, grace.body.account.id);

    // Re-exchange for the same UID returns the SAME account.
    const adaAgain = await exchange(baseUrl, 'token-ada');
    assert.equal(adaAgain.body.account.id, ada.body.account.id);
  } finally {
    await close();
  }
});

test('refresh rotates tokens; immediate reuse of the retired token is a benign retry, not theft', async () => {
  const { app } = buildApp({}, {
    accountStore: createMemoryAccountStore(),
    idTokenVerifier: fakeVerifier(),
  });
  const { baseUrl, close } = await listen(app);
  try {
    const first = await exchange(baseUrl, 'token-ada');
    const rotated = await call(baseUrl, '/auth/refresh', {
      method: 'POST',
      body: { refreshToken: first.body.refreshToken },
    });
    assert.equal(rotated.status, 200);
    assert.notEqual(rotated.body.accessToken, first.body.accessToken);
    assert.notEqual(rotated.body.refreshToken, first.body.refreshToken);

    // Old access token is retired with the old refresh token.
    const stale = await call(baseUrl, '/auth/me', { token: first.body.accessToken });
    assert.equal(stale.status, 401);
    const fresh = await call(baseUrl, '/auth/me', { token: rotated.body.accessToken });
    assert.equal(fresh.status, 200);

    // Replaying the just-retired refresh token within the grace window is
    // the lost-response / duplicate-request case (e.g. a refresh that
    // succeeded server-side but timed out on a waking bridge): it rotates
    // again instead of revoking the whole token family. This used to nuke
    // every session — the recurring "Session expired" reports.
    const replay = await call(baseUrl, '/auth/refresh', {
      method: 'POST',
      body: { refreshToken: first.body.refreshToken },
    });
    assert.equal(replay.status, 200);
    assert.notEqual(replay.body.refreshToken, rotated.body.refreshToken);
    // The intermediate access token is retired by the second rotation...
    const intermediate = await call(baseUrl, '/auth/me', { token: rotated.body.accessToken });
    assert.equal(intermediate.status, 401);
    // ...but the session family is alive on the newest pair.
    const newest = await call(baseUrl, '/auth/me', { token: replay.body.accessToken });
    assert.equal(newest.status, 200);

    // Replaying the original token once more is still inside ITS grace
    // window (measured per token), so it benignly rotates again — and the
    // family remains alive throughout. Post-grace replay semantics are
    // pinned in sessionRenewal.test.js with an injected clock.
    const replayAgain = await call(baseUrl, '/auth/refresh', {
      method: 'POST',
      body: { refreshToken: first.body.refreshToken },
    });
    assert.equal(replayAgain.status, 200);
    const stillGood = await call(baseUrl, '/auth/me', { token: replayAgain.body.accessToken });
    assert.equal(stillGood.status, 200);
  } finally {
    await close();
  }
});

test('logout revokes one session; logout-all revokes every device', async () => {
  const { app } = buildApp({}, {
    accountStore: createMemoryAccountStore(),
    idTokenVerifier: fakeVerifier(),
  });
  const { baseUrl, close } = await listen(app);
  try {
    const phone = await exchange(baseUrl, 'token-ada');
    const tablet = await exchange(baseUrl, 'token-ada');

    const devices = await call(baseUrl, '/auth/devices', { token: phone.body.accessToken });
    assert.equal(devices.status, 200);
    assert.equal(devices.body.devices.length, 2);

    const out = await call(baseUrl, '/auth/logout', {
      method: 'POST',
      token: phone.body.accessToken,
    });
    assert.equal(out.status, 204);
    assert.equal((await call(baseUrl, '/auth/me', { token: phone.body.accessToken })).status, 401);
    // The other device still works.
    assert.equal((await call(baseUrl, '/auth/me', { token: tablet.body.accessToken })).status, 200);

    const all = await call(baseUrl, '/auth/logout-all', {
      method: 'POST',
      token: tablet.body.accessToken,
    });
    assert.equal(all.status, 200);
    assert.equal((await call(baseUrl, '/auth/me', { token: tablet.body.accessToken })).status, 401);
  } finally {
    await close();
  }
});

test('recovery envelope round-trips opaquely per account', async () => {
  const { app } = buildApp({}, {
    accountStore: createMemoryAccountStore(),
    idTokenVerifier: fakeVerifier(),
  });
  const { baseUrl, close } = await listen(app);
  try {
    const ada = await exchange(baseUrl, 'token-ada');

    const missing = await call(baseUrl, '/auth/recovery-envelope', { token: ada.body.accessToken });
    assert.equal(missing.status, 404);
    assert.equal(missing.body.error.code, 'NO_RECOVERY_ENVELOPE');

    const put = await call(baseUrl, '/auth/recovery-envelope', {
      method: 'PUT',
      token: ada.body.accessToken,
      body: { envelope: 'opaque-ciphertext-blob' },
    });
    assert.equal(put.status, 200);
    assert.ok(put.body.sha256);

    const got = await call(baseUrl, '/auth/recovery-envelope', { token: ada.body.accessToken });
    assert.equal(got.status, 200);
    assert.equal(got.body.envelope, 'opaque-ciphertext-blob');

    // A different account cannot read Ada's envelope.
    const grace = await exchange(baseUrl, 'token-grace');
    const graceView = await call(baseUrl, '/auth/recovery-envelope', {
      token: grace.body.accessToken,
    });
    assert.equal(graceView.status, 404);

    // No session, no envelope write.
    const anon = await call(baseUrl, '/auth/recovery-envelope', {
      method: 'PUT',
      body: { envelope: 'x' },
    });
    assert.equal(anon.status, 401);
  } finally {
    await close();
  }
});

test('AUTH_REQUIRED mode rejects the legacy secret on vault routes', async () => {
  const { app } = buildApp(
    {
      auth: {
        required: true,
        firebaseProjectId: 'demo-project',
        accessTtlSec: 3600,
        refreshTtlSec: 2592000,
      },
    },
    {
      accountStore: createMemoryAccountStore(),
      idTokenVerifier: fakeVerifier(),
    },
  );
  const { baseUrl, close } = await listen(app);
  try {
    const legacy = await call(baseUrl, '/items', { token: TEST_SECRET });
    assert.equal(legacy.status, 401);

    const session = await exchange(baseUrl, 'token-ada');
    assert.equal(session.status, 200);
    const withSession = await call(baseUrl, '/items', { token: session.body.accessToken });
    assert.equal(withSession.status, 200);
  } finally {
    await close();
  }
});

test('unverified email identities get no session (403 EMAIL_NOT_VERIFIED)', async () => {
  const { app } = buildApp({}, {
    accountStore: createMemoryAccountStore(),
    idTokenVerifier: fakeVerifier(),
  });
  const { baseUrl, close } = await listen(app);
  try {
    const res = await exchange(baseUrl, 'token-unverified');
    assert.equal(res.status, 403);
    assert.equal(res.body.error.code, 'EMAIL_NOT_VERIFIED');
  } finally {
    await close();
  }
});

test('transitional mode accepts a session token on vault routes alongside the legacy secret', async () => {
  const { app } = buildApp({}, {
    accountStore: createMemoryAccountStore(),
    idTokenVerifier: fakeVerifier(),
  });
  const { baseUrl, close } = await listen(app);
  try {
    const session = await exchange(baseUrl, 'token-ada');
    assert.equal(session.status, 200);

    // Session token works on a vault route even with AUTH_REQUIRED=false:
    // this is the bridge half of the client migration (deploy first, then
    // the APK may prefer session tokens) while existing secret-based
    // installs keep working unchanged.
    const withSession = await call(baseUrl, '/items', { token: session.body.accessToken });
    assert.equal(withSession.status, 200);

    const legacy = await call(baseUrl, '/items', { token: TEST_SECRET });
    assert.equal(legacy.status, 200);

    // A revoked session token no longer works anywhere.
    const out = await call(baseUrl, '/auth/logout', {
      method: 'POST',
      token: session.body.accessToken,
    });
    assert.equal(out.status, 204);
    const afterLogout = await call(baseUrl, '/items', { token: session.body.accessToken });
    assert.equal(afterLogout.status, 401);
  } finally {
    await close();
  }
});

test('default mode keeps legacy secret behaviour on vault routes', async () => {
  const { app } = buildApp({}, {
    accountStore: createMemoryAccountStore(),
    idTokenVerifier: fakeVerifier(),
  });
  const { baseUrl, close } = await listen(app);
  try {
    const legacy = await call(baseUrl, '/items', { token: TEST_SECRET });
    assert.equal(legacy.status, 200);
  } finally {
    await close();
  }
});

test('devices: current flag marks only the requesting session', async () => {
  const { app } = buildApp({}, {
    accountStore: createMemoryAccountStore(),
    idTokenVerifier: fakeVerifier(),
  });
  const { baseUrl, close } = await listen(app);
  try {
    const first = await exchange(baseUrl, 'token-ada');
    const second = await exchange(baseUrl, 'token-ada');
    const list = await call(baseUrl, '/auth/devices', { token: first.body.accessToken });
    assert.equal(list.status, 200);
    assert.equal(list.body.devices.length, 2);
    const currents = list.body.devices.filter((d) => d.current);
    assert.equal(currents.length, 1);
    assert.equal(currents[0].deviceLabel, 'Galaxy A14 5G');
    // No token material ever leaves the server in a device listing.
    for (const d of list.body.devices) {
      assert.equal(d.accessHash, undefined);
      assert.equal(d.refreshHash, undefined);
      assert.ok(d.id && d.createdAt && d.lastUsedAt);
    }
    // The second session sees ITSELF as current, not the first.
    const list2 = await call(baseUrl, '/auth/devices', { token: second.body.accessToken });
    const currents2 = list2.body.devices.filter((d) => d.current);
    assert.equal(currents2.length, 1);
    assert.notEqual(currents2[0].id, currents[0].id);
  } finally {
    await close();
  }
});

test('devices: revoke another device; current-session and cross-account guards', async () => {
  const { app } = buildApp({}, {
    accountStore: createMemoryAccountStore(),
    idTokenVerifier: fakeVerifier(),
  });
  const { baseUrl, close } = await listen(app);
  try {
    const ada1 = await exchange(baseUrl, 'token-ada');
    const ada2 = await exchange(baseUrl, 'token-ada');
    const grace = await exchange(baseUrl, 'token-grace');

    const list = await call(baseUrl, '/auth/devices', { token: ada1.body.accessToken });
    const other = list.body.devices.find((d) => !d.current);
    const mine = list.body.devices.find((d) => d.current);
    assert.ok(other && mine);

    // Revoking the requesting session itself is refused (use /logout).
    const selfRevoke = await call(baseUrl, `/auth/devices/${mine.id}`, {
      method: 'DELETE',
      token: ada1.body.accessToken,
    });
    assert.equal(selfRevoke.status, 400);

    // Another account cannot revoke (or even detect) this session.
    const foreign = await call(baseUrl, `/auth/devices/${mine.id}`, {
      method: 'DELETE',
      token: grace.body.accessToken,
    });
    assert.equal(foreign.status, 404);

    // Unauthenticated requests are refused outright.
    const anon = await call(baseUrl, `/auth/devices/${other.id}`, { method: 'DELETE' });
    assert.equal(anon.status, 401);

    // Legitimate revoke works and kills the other device's access.
    const revoked = await call(baseUrl, `/auth/devices/${other.id}`, {
      method: 'DELETE',
      token: ada1.body.accessToken,
    });
    assert.equal(revoked.status, 200);
    const killed = await call(baseUrl, '/auth/me', { token: ada2.body.accessToken });
    assert.equal(killed.status, 401);
    const after = await call(baseUrl, '/auth/devices', { token: ada1.body.accessToken });
    assert.equal(after.body.devices.length, 1);

    // Re-revoking the same id is a clean 404, not an error leak.
    const again = await call(baseUrl, `/auth/devices/${other.id}`, {
      method: 'DELETE',
      token: ada1.body.accessToken,
    });
    assert.equal(again.status, 404);
  } finally {
    await close();
  }
});

test('devices: revoke-others keeps the requesting session only', async () => {
  const { app } = buildApp({}, {
    accountStore: createMemoryAccountStore(),
    idTokenVerifier: fakeVerifier(),
  });
  const { baseUrl, close } = await listen(app);
  try {
    const keep = await exchange(baseUrl, 'token-ada');
    const elsewhere = await exchange(baseUrl, 'token-ada');
    const res = await call(baseUrl, '/auth/devices/revoke-others', {
      method: 'POST',
      token: keep.body.accessToken,
    });
    assert.equal(res.status, 200);
    assert.equal(res.body.revoked, 1);
    assert.equal((await call(baseUrl, '/auth/me', { token: keep.body.accessToken })).status, 200);
    assert.equal((await call(baseUrl, '/auth/me', { token: elsewhere.body.accessToken })).status, 401);
  } finally {
    await close();
  }
});

test('me exposes account status/quota metadata without recovery material', async () => {
  const { app } = buildApp({}, {
    accountStore: createMemoryAccountStore(),
    idTokenVerifier: fakeVerifier(),
  });
  const { baseUrl, close } = await listen(app);
  try {
    const good = await exchange(baseUrl, 'token-ada');
    const me = await call(baseUrl, '/auth/me', { token: good.body.accessToken });
    assert.equal(me.status, 200);
    assert.equal(me.body.account.status, 'active');
    assert.equal(me.body.account.quotaBytes, null);
    assert.ok(me.body.account.lastLoginAt);
    assert.equal(me.body.account.recoveryEnvelopeRef, undefined);
    assert.equal(me.body.account.recoveryEnvelopeSha256, undefined);
  } finally {
    await close();
  }
});
