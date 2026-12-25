/**
 * Cold-start behaviour.
 *
 * Render's free tier sleeps the instance and wakes it on the first request. The
 * platform also kills a service that does not open its port quickly, so the
 * bridge deliberately listens *before* the database and Telegram are connected.
 *
 * These tests hold both dependencies open and assert that:
 *   - /ping answers immediately (that is what wakes the app on unlock)
 *   - an authenticated route returns 503 naming the dependency, not a hang
 *   - once the dependencies resolve, the same routes start working with no
 *     restart
 */
import { test, describe, after } from 'node:test';
import assert from 'node:assert/strict';
import { createApp } from '../src/app.js';
import { createTempStorage } from '../src/services/tempStorage.js';
import { baseConfig, listen } from './helpers/buildApp.js';

/** A promise plus the handles to settle it, for staging a slow start. */
function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

function minimalStore() {
  return {
    kind: 'postgres',
    async list() {
      return [];
    },
    async getById() {
      return null;
    },
    async getByTelegramMessageId() {
      return null;
    },
    async create() {
      throw new Error('not used');
    },
    async update() {
      throw new Error('not used');
    },
    async remove() {
      throw new Error('not used');
    },
    async stats() {
      return { items: 0, bytes: 0 };
    },
  };
}

function minimalGateway() {
  return {
    status: () => ({ connected: false, channel: '-100' }),
    async probe() {
      return { latencyMs: 1 };
    },
    async close() {},
  };
}

describe('cold start', () => {
  const closers = [];
  after(async () => {
    await Promise.all(closers.map((close) => close()));
  });

  test('/ping answers while the store and Telegram are still connecting', async () => {
    const storeGate = deferred();
    const gatewayGate = deferred();
    const config = baseConfig();

    const app = createApp({
      config,
      tempStorage: createTempStorage({ ttlMs: 60_000 }),
      store: storeGate.promise,
      gateway: gatewayGate.promise,
    });

    const { baseUrl, close } = await listen(app);
    closers.push(close);

    const startedAt = Date.now();
    const response = await fetch(`${baseUrl}/ping`);
    const elapsed = Date.now() - startedAt;

    assert.equal(response.status, 200);
    const body = await response.json();
    assert.equal(body.ok, true);
    assert.equal(body.service, 'aegisvault-bridge');
    assert.ok(elapsed < 1000, `ping must be instant, took ${elapsed}ms`);

    // Settle the gates so the process can exit cleanly.
    storeGate.resolve(minimalStore());
    gatewayGate.resolve(minimalGateway());
  });

  test('an authenticated route returns 503 naming the dependency, not a hang', async () => {
    const storeGate = deferred();
    const config = baseConfig();

    const app = createApp({
      config,
      tempStorage: createTempStorage({ ttlMs: 60_000 }),
      store: storeGate.promise,
      gateway: Promise.resolve(minimalGateway()),
    });
    const { baseUrl, auth, close } = await listen(app);
    closers.push(close);

    const pending = fetch(`${baseUrl}/items`, { headers: auth });

    // Give the request a moment to arrive, then fail the store the way a bad
    // DATABASE_URL would.
    await new Promise((resolve) => setTimeout(resolve, 25));
    storeGate.reject(new Error('password authentication failed'));

    const response = await pending;
    assert.equal(response.status, 503);
    const body = await response.json();
    assert.equal(body.error.code, 'DEPENDENCY_UNAVAILABLE');
    assert.match(body.error.message, /metadata store/);
    assert.match(body.error.message, /password authentication failed/);
  });

  test('the same route works once the dependency resolves', async () => {
    const storeGate = deferred();
    const config = baseConfig();

    const app = createApp({
      config,
      tempStorage: createTempStorage({ ttlMs: 60_000 }),
      store: storeGate.promise,
      gateway: Promise.resolve(minimalGateway()),
    });
    const { baseUrl, auth, close } = await listen(app);
    closers.push(close);

    const first = fetch(`${baseUrl}/items`, { headers: auth });
    await new Promise((resolve) => setTimeout(resolve, 25));
    storeGate.resolve(minimalStore());

    const response = await first;
    assert.equal(response.status, 200);
    const body = await response.json();
    assert.deepEqual(body.items, []);
  });
});
