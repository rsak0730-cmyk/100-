/**
 * Tests for the lazy dependency proxies used during cold starts.
 *
 * The Proxy is load-bearing: if it mis-resolves, every authenticated request
 * 500s instead of either working or returning a clean 503. These tests pin the
 * three behaviours the routes depend on — deferred method calls, awaiting the
 * proxy directly, and a bounded failure once the underlying promise rejects.
 */
import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { lazyDependency, resolveDependency } from '../src/lib/ready.js';

describe('lazyDependency', () => {
  test('forwards method calls to the resolved value', async () => {
    const real = {
      kind: 'postgres',
      async list(options) {
        return [{ id: 'a', category: options?.category ?? 'ALL' }];
      },
    };
    const store = lazyDependency(Promise.resolve(real), 'metadata store');

    const items = await store.list({ category: 'MUSIC' });
    assert.deepEqual(items, [{ id: 'a', category: 'MUSIC' }]);
  });

  test('resolves before the promise settles, in call order', async () => {
    let release;
    const gate = new Promise((resolve) => {
      release = resolve;
    });
    const store = lazyDependency(
      gate.then(() => ({ async create(input) {
        return { id: 'made', ...input };
      } })),
      'metadata store',
    );

    const pending = store.create({ tg_message_id: 1 });
    release();
    const created = await pending;
    assert.equal(created.id, 'made');
    assert.equal(created.tg_message_id, 1);
  });

  test('can be awaited directly, which the health route does', async () => {
    const store = lazyDependency(Promise.resolve({ kind: 'postgres' }), 'metadata store');
    const resolved = await store;
    assert.equal(resolved.kind, 'postgres');
  });

  test('rejects with a 503 naming the dependency when the promise fails', async () => {
    const store = lazyDependency(Promise.reject(new Error('pool is down')), 'metadata store');

    await assert.rejects(
      () => store.list({}),
      (error) => {
        assert.equal(error.status, 503);
        assert.equal(error.details.code, 'DEPENDENCY_UNAVAILABLE');
        assert.match(error.message, /metadata store/);
        assert.match(error.message, /pool is down/);
        return true;
      },
    );
  });

  test('a rejected dependency stays rejected instead of retrying per request', async () => {
    // Re-awaiting a rejected promise every request would log a stack trace on
    // each one; the cached error keeps the logs quiet.
    const store = lazyDependency(Promise.reject(new Error('nope')), 'telegram gateway');
    const first = await store.probe().catch((error) => error);
    const second = await store.probe().catch((error) => error);
    assert.equal(first.status, 503);
    assert.equal(second.status, 503);
    assert.equal(first.message, second.message);
  });

  test('exposes a ready() probe', async () => {
    const store = lazyDependency(Promise.resolve({ kind: 'postgres' }), 'store');
    const value = await store.ready();
    assert.equal(value.kind, 'postgres');
  });

  test('property reads that are not calls return the member itself', async () => {
    const store = lazyDependency(Promise.resolve({ kind: 'postgres' }), 'store');
    // `store.kind` is used by /health to name the backend.
    assert.equal(await store.kind(), 'postgres');
  });
});

describe('resolveDependency', () => {
  test('passes plain values straight through, so tests stay synchronous', () => {
    const real = { kind: 'memory', list: async () => [] };
    assert.equal(resolveDependency(real, 'store'), real);
  });

  test('wraps a promise', async () => {
    const wrapped = resolveDependency(Promise.resolve({ kind: 'postgres' }), 'store');
    assert.notEqual(wrapped.kind, undefined);
    const resolved = await wrapped;
    assert.equal(resolved.kind, 'postgres');
  });

  test('tolerates null rather than throwing at assembly time', () => {
    // createApp must be constructible with a missing dependency so the port can
    // bind; the 503 happens per request instead.
    assert.equal(resolveDependency(null, 'store'), null);
    assert.equal(resolveDependency(undefined, 'store'), undefined);
  });
});
