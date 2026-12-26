/**
 * Deleting a file in the Telegram app must also remove it from the vault.
 *
 * The metadata lives in Supabase and the bytes in Telegram, so a message deleted from
 * the channel left a row that still listed an item whose every open was a 502, forever.
 * The app kept re-requesting its thumbnail on every refresh. These pin the two ways the
 * server notices: an explicit reconcile. A stream request for a vanished message answers
 * 410 but deliberately keeps the row — a lookup miss can be transient (wrong channel,
 * lost session), and the row is the only pointer to the file.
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
  return { app, client, store };
}

async function seed(client, store, name) {
  const payload = Buffer.from(`payload-${name}-`.repeat(50));
  const messageId = client.putDocument(payload, { mimeType: 'image/jpeg' });
  const row = await store.create({
    encrypted_name: `v1:iv:${name}`,
    category: 'PHOTOS',
    tags: [],
    mime_type: 'image/jpeg',
    size_bytes: payload.length,
    iv_hex: 'cc'.repeat(16),
    tg_message_id: messageId,
  });
  return { messageId, row };
}

describe('items deleted from the Telegram channel', () => {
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

  const post = (baseUrl, auth, path) => fetch(`${baseUrl}${path}`, { method: 'POST', headers: auth });

  test('reconcile removes only the rows whose message is gone', async () => {
    const { baseUrl, auth, client, store } = await boot();
    const kept = await seed(client, store, 'kept');
    const gone = await seed(client, store, 'gone');
    client.documents.delete(gone.messageId); // deleted in the Telegram app

    const res = await post(baseUrl, auth, '/items/reconcile');
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.checked, 2);
    assert.equal(body.removed, 1);
    assert.deepEqual(body.ids, [gone.row.id]);

    const remaining = await store.list({ limit: 50 });
    assert.deepEqual(remaining.map((item) => item.id), [kept.row.id]);
  });

  test('reconcile with nothing deleted changes nothing', async () => {
    const { baseUrl, auth, client, store } = await boot();
    await seed(client, store, 'a');
    await seed(client, store, 'b');

    const body = await (await post(baseUrl, auth, '/items/reconcile')).json();
    assert.equal(body.removed, 0);
    assert.equal((await store.list({ limit: 50 })).length, 2);
  });

  test('dryRun reports the candidates and deletes nothing', async () => {
    const { baseUrl, auth, client, store } = await boot();
    await seed(client, store, 'kept');
    const gone = await seed(client, store, 'gone');
    client.documents.delete(gone.messageId);

    const body = await (await post(baseUrl, auth, '/items/reconcile?dryRun=1')).json();
    assert.equal(body.dryRun, true);
    assert.equal(body.removed, 1);
    assert.equal((await store.list({ limit: 50 })).length, 2, 'dry run must not delete');
  });

  test('reconcile refuses to wipe the vault when Telegram reports every item gone', async () => {
    const { baseUrl, auth, client, store } = await boot();
    const a = await seed(client, store, 'a');
    const b = await seed(client, store, 'b');
    // A wrong channel, a lost session or an API hiccup looks exactly like this.
    client.documents.delete(a.messageId);
    client.documents.delete(b.messageId);

    const res = await post(baseUrl, auth, '/items/reconcile');
    assert.equal(res.status, 409);
    assert.equal((await store.list({ limit: 50 })).length, 2, 'nothing may be removed');
  });

  test('streaming a vanished message answers 410 and keeps the row for reconcile', async () => {
    const { baseUrl, auth, client, store } = await boot();
    const kept = await seed(client, store, 'kept');
    const gone = await seed(client, store, 'gone');
    client.documents.delete(gone.messageId);

    const res = await fetch(`${baseUrl}/stream/${gone.messageId}`, { headers: auth });
    assert.equal(res.status, 410);
    const body = await res.json();
    assert.equal(body.error.code, 'MESSAGE_GONE');
    assert.equal((await store.list({ limit: 50 })).length, 2, 'a stream miss must not delete metadata');

    // Reconcile is the one path allowed to drop the dead row.
    const rec = await post(baseUrl, auth, '/items/reconcile');
    assert.equal(rec.status, 200);
    const remaining = await store.list({ limit: 50 });
    assert.deepEqual(remaining.map((item) => item.id), [kept.row.id]);
  });

  test('reconcile refuses when most items look deleted', async () => {
    const { baseUrl, auth, client, store } = await boot();
    await seed(client, store, 'kept');
    for (let i = 0; i < 5; i++) {
      const seeded = await seed(client, store, `gone-${i}`);
      client.documents.delete(seeded.messageId);
    }

    // A partially wrong channel map looks like this: most items "missing",
    // one still reachable. The all-gone guard alone would wave it through.
    const res = await post(baseUrl, auth, '/items/reconcile');
    assert.equal(res.status, 409);
    const body = await res.json();
    assert.equal(body.error.code, 'RECONCILE_REFUSED');
    assert.equal(body.error.checked, 6);
    assert.equal(body.error.missing, 5);
    assert.equal((await store.list({ limit: 50 })).length, 6, 'nothing may be removed');
  });

  test('reconcile force overrides the majority guard', async () => {
    const { baseUrl, auth, client, store } = await boot();
    const kept = await seed(client, store, 'kept');
    for (let i = 0; i < 5; i++) {
      const seeded = await seed(client, store, `gone-${i}`);
      client.documents.delete(seeded.messageId);
    }

    const res = await post(baseUrl, auth, '/items/reconcile?force=1');
    assert.equal(res.status, 200);
    assert.equal((await res.json()).removed, 5);
    const remaining = await store.list({ limit: 50 });
    assert.deepEqual(remaining.map((item) => item.id), [kept.row.id]);
  });

  test('reconcile still cleans up three missing items from a small vault', async () => {
    const { baseUrl, auth, client, store } = await boot();
    const kept = await seed(client, store, 'kept');
    for (let i = 0; i < 3; i++) {
      const seeded = await seed(client, store, `gone-${i}`);
      client.documents.delete(seeded.messageId);
    }

    // Three is the small-cleanup allowance: above half the vault, but never
    // a bulk wipe, so it proceeds without force.
    const res = await post(baseUrl, auth, '/items/reconcile');
    assert.equal(res.status, 200);
    assert.equal((await res.json()).removed, 3);
    const remaining = await store.list({ limit: 50 });
    assert.deepEqual(remaining.map((item) => item.id), [kept.row.id]);
  });
});
