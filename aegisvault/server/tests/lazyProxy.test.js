/**
 * The app as production runs it: behind the lazy dependency proxy.
 *
 * index.js hands createApp *promises* for the store and gateway (the port has to
 * open before Postgres and Telegram are ready), and createApp wraps them in
 * lazyDependency. Every method on that proxy returns a Promise, and every property
 * read returns an async function. The plain objects in helpers/buildApp.js bypass
 * the proxy entirely, so bugs that only exist behind it were invisible to the tests
 * and shipped:
 *
 *  - stream.js did `for await (const chunk of gateway.iterRange(...))` over a
 *    Promise: "iterator is not async iterable", so EVERY stream, thumbnail and
 *    download returned 500;
 *  - `gateway.channel.display` was undefined, so uploads never recorded their channel
 *    and the index backup crashed;
 *  - `gateway.status()` and `gateway.channelFor()` were Promises used as values.
 */
import { test, describe, after } from 'node:test';
import assert from 'node:assert/strict';
import { createApp } from '../src/app.js';
import { FileVaultStore } from '../src/store/FileVaultStore.js';
import { createTempStorage } from '../src/services/tempStorage.js';
import { createFakeGateway } from './helpers/fakeTelegram.js';
import { baseConfig, listen } from './helpers/buildApp.js';

function lazyApp() {
  const config = baseConfig();
  const store = new FileVaultStore();
  const { client, gateway } = createFakeGateway();
  const tempStorage = createTempStorage({ ttlMs: config.limits.tempDirTtlMs });
  const app = createApp({
    config,
    store: Promise.resolve(store),
    gateway: Promise.resolve(gateway),
    tempStorage,
  });
  return { app, client, store, gateway };
}

describe('routes behind the lazy proxy', () => {
  const closers = [];
  after(async () => {
    await Promise.all(closers.map((close) => close()));
  });

  async function boot() {
    const built = lazyApp();
    const server = await listen(built.app);
    closers.push(server.close);
    return { ...built, ...server };
  }

  test('GET /stream returns the bytes instead of a 500', async () => {
    const { baseUrl, auth, client, store } = await boot();
    const payload = Buffer.from('lazy-proxy-stream-'.repeat(200));
    const messageId = client.putDocument(payload, { mimeType: 'audio/mpeg' });
    await store.create({
      encrypted_name: 'v1:iv:ct',
      category: 'MUSIC',
      tags: [],
      mime_type: 'audio/mpeg',
      size_bytes: payload.length,
      iv_hex: 'aa'.repeat(16),
      tg_message_id: messageId,
    });

    const res = await fetch(`${baseUrl}/stream/${messageId}`, { headers: auth });
    assert.equal(res.status, 200);
    const body = Buffer.from(await res.arrayBuffer());
    assert.ok(body.equals(payload), 'the streamed body must equal what was stored');
  });

  test('GET /stream honours a Range request', async () => {
    const { baseUrl, auth, client, store } = await boot();
    const payload = Buffer.from('0123456789'.repeat(500));
    const messageId = client.putDocument(payload, { mimeType: 'video/mp4' });
    await store.create({
      encrypted_name: 'v1:iv:ct',
      category: 'VIDEOS',
      tags: [],
      mime_type: 'video/mp4',
      size_bytes: payload.length,
      iv_hex: 'bb'.repeat(16),
      tg_message_id: messageId,
    });

    const res = await fetch(`${baseUrl}/stream/${messageId}`, {
      headers: { ...auth, range: 'bytes=100-299' },
    });
    assert.equal(res.status, 206);
    const body = Buffer.from(await res.arrayBuffer());
    assert.ok(body.equals(payload.subarray(100, 300)));
  });

  test('the gateway accessors return real values through the proxy', async () => {
    const { gateway } = lazyApp();
    const { lazyDependency } = await import('../src/lib/ready.js');
    const lazy = lazyDependency(Promise.resolve(gateway), 'Telegram');

    // A property read is an async function behind the proxy: this is the trap.
    assert.equal(typeof lazy.channel, 'function');

    const primary = await lazy.primaryChannel();
    assert.equal(primary.display, '-1001234567890');

    const routed = await lazy.channelFor('PHOTOS');
    assert.equal(routed.display, '-1001234567890');
    assert.notEqual(typeof routed.then, 'function', 'channelFor must resolve to a channel, not a Promise');
  });

  test('/health reports Telegram status instead of a Promise', async () => {
    const { baseUrl, auth } = await boot();
    const res = await fetch(`${baseUrl}/health`, { headers: auth });
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.ok, true);
  });
});
