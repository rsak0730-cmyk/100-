/**
 * The 30-day trash.
 *
 * Soft delete is the difference between "I tapped delete on the wrong photo" and
 * permanent data loss, so the properties worth pinning are:
 *
 *   - trashing never touches Telegram, so restore is instant and lossless
 *   - a trashed item disappears from the live list but stays in the trash view
 *   - purging is the only thing that deletes messages, and it deletes the row
 *     only after Telegram confirms
 */
import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { createApp } from '../src/app.js';
import { createTempStorage } from '../src/services/tempStorage.js';
import { baseConfig, listen } from './helpers/buildApp.js';
import { createFakeGateway } from './helpers/fakeTelegram.js';

/** A store with just enough surface for the items router. */
function createTrashStore(initial = []) {
  const rows = new Map(initial.map((row) => [row.id, { ...row }]));
  return {
    kind: 'memory',
    async list({ trashed = false, limit } = {}) {
      const matching = [...rows.values()].filter((row) => Boolean(row.is_trashed) === trashed);
      return limit ? matching.slice(0, limit) : matching;
    },
    async listExpiredTrash() {
      // The route's default window; the fake returns everything trashed so the
      // purge path is exercised without a clock.
      return [...rows.values()].filter((row) => row.is_trashed);
    },
    async getById(id) {
      return rows.get(id) ?? null;
    },
    async getByTelegramMessageId(messageId) {
      return [...rows.values()].find((row) => row.tg_message_id === messageId) ?? null;
    },
    async create(input) {
      rows.set(input.id, input);
      return input;
    },
    async update(id, patch) {
      const row = rows.get(id);
      if (!row) return null;
      Object.assign(row, patch);
      return row;
    },
    async setTrashed(id, trashed) {
      const row = rows.get(id);
      if (!row) return null;
      row.is_trashed = trashed;
      return row;
    },
    async remove(id) {
      return rows.delete(id) ? id : null;
    },
    async stats() {
      return { items: rows.size, bytes: 0 };
    },
  };
}

function row(overrides = {}) {
  return {
    id: '11111111-1111-1111-1111-111111111111',
    encrypted_name: 'v1:abc:def',
    category: 'PHOTOS',
    folder_id: null,
    tags: [],
    mime_type: 'image/jpeg',
    size_bytes: 10,
    iv_hex: 'aa',
    thumb_iv_hex: null,
    tg_message_id: 111,
    thumb_message_id: null,
    created_at: '2026-12-01T00:00:00.000Z',
    updated_at: '2026-12-01T00:00:00.000Z',
    is_trashed: false,
    ...overrides,
  };
}

async function build(store) {
  const { client, gateway } = createFakeGateway();
  const app = createApp({
    config: baseConfig(),
    store,
    gateway,
    tempStorage: createTempStorage({ ttlMs: 60_000 }),
  });
  const { baseUrl, auth, close } = await listen(app);
  return { baseUrl, auth, close, client, gateway };
}

describe('trash', () => {
  test('trashing hides the item from the live list without touching Telegram', async () => {
    const store = createTrashStore([row()]);
    const { baseUrl, auth, close, client } = await build(store);
    try {
      const trashed = await fetch(`${baseUrl}/items/${row().id}/trash`, {
        method: 'POST',
        headers: auth,
      });
      assert.equal(trashed.status, 200);
      assert.equal((await trashed.json()).item.is_trashed, true);

      const live = await (await fetch(`${baseUrl}/items`, { headers: auth })).json();
      assert.deepEqual(live.items, [], 'a trashed item must not appear in the vault');

      const trash = await (await fetch(`${baseUrl}/items?trashed=1`, { headers: auth })).json();
      assert.equal(trash.items.length, 1, 'it must appear in the trash view');
      assert.equal(trash.items[0].is_trashed, true);

      // The entire point of a soft delete: nothing was deleted remotely.
      assert.deepEqual(client.deleted, []);
    } finally {
      await close();
    }
  });

  test('restoring brings the item back', async () => {
    const store = createTrashStore([row({ is_trashed: true })]);
    const { baseUrl, auth, close } = await build(store);
    try {
      const restored = await fetch(`${baseUrl}/items/${row().id}/restore`, {
        method: 'POST',
        headers: auth,
      });
      assert.equal(restored.status, 200);
      assert.equal((await restored.json()).item.is_trashed, false);

      const live = await (await fetch(`${baseUrl}/items`, { headers: auth })).json();
      assert.equal(live.items.length, 1);
    } finally {
      await close();
    }
  });

  test('trashing an unknown id is a 404', async () => {
    const store = createTrashStore([]);
    const { baseUrl, auth, close } = await build(store);
    try {
      const response = await fetch(
        `${baseUrl}/items/22222222-2222-2222-2222-222222222222/trash`,
        { method: 'POST', headers: auth },
      );
      assert.equal(response.status, 404);
    } finally {
      await close();
    }
  });

  test('purging deletes the Telegram messages, then the row', async () => {
    const store = createTrashStore([
      row({ tg_message_id: 111, thumb_message_id: 222, is_trashed: true }),
    ]);
    const { baseUrl, auth, close, client } = await build(store);
    try {
      const response = await fetch(`${baseUrl}/items/trash/purge?force=1`, {
        method: 'POST',
        headers: { ...auth, 'x-purge-confirm-count': '1' },
      });
      assert.equal(response.status, 200);
      const body = await response.json();
      assert.equal(body.purged, 1);
      assert.deepEqual(body.ids, [row().id]);

      // Both the payload and the thumbnail must be removed, or the channel
      // slowly fills with orphaned thumbnails.
      assert.ok(client.deleted.includes(111), 'payload message must be deleted');
      assert.ok(client.deleted.includes(222), 'thumbnail message must be deleted');
      assert.equal(await store.getById(row().id), null, 'the row must be gone');
    } finally {
      await close();
    }
  });

  test('purging without the confirmation count deletes nothing', async () => {
    const store = createTrashStore([row({ is_trashed: true })]);
    const { baseUrl, auth, close, client } = await build(store);
    try {
      // The bare-POST shape an unattended cron/script sends. On 2026-12-26
      // exactly this shape purged 11 items unattended; it must be a 409 now.
      const response = await fetch(`${baseUrl}/items/trash/purge?force=1`, {
        method: 'POST',
        headers: auth,
      });
      assert.equal(response.status, 409);
      const body = await response.json();
      assert.equal(body.error.code, 'PURGE_CONFIRMATION_REQUIRED');
      assert.equal(body.error.count, 1);
      assert.deepEqual(client.deleted, [], 'no Telegram message may be deleted');
      assert.notEqual(await store.getById(row().id), null, 'the row must survive');
    } finally {
      await close();
    }
  });

  test('purging with a mismatched confirmation count deletes nothing', async () => {
    const store = createTrashStore([row({ is_trashed: true })]);
    const { baseUrl, auth, close, client } = await build(store);
    try {
      const response = await fetch(`${baseUrl}/items/trash/purge?force=1`, {
        method: 'POST',
        headers: { ...auth, 'x-purge-confirm-count': '5' },
      });
      assert.equal(response.status, 409);
      assert.deepEqual(client.deleted, []);
      assert.notEqual(await store.getById(row().id), null, 'the row must survive');
    } finally {
      await close();
    }
  });

  test('a dry-run purge reports the count and deletes nothing', async () => {
    const store = createTrashStore([row({ is_trashed: true })]);
    const { baseUrl, auth, close, client } = await build(store);
    try {
      const response = await fetch(`${baseUrl}/items/trash/purge?force=1&dryRun=1`, {
        method: 'POST',
        headers: auth,
      });
      assert.equal(response.status, 200);
      const body = await response.json();
      assert.equal(body.count, 1);
      assert.equal(body.dryRun, true);
      assert.deepEqual(client.deleted, [], 'a dry run must not touch Telegram');
      assert.notEqual(await store.getById(row().id), null, 'a dry run must not delete rows');
    } finally {
      await close();
    }
  });

  test('purging an empty trash is a no-op, not an error', async () => {
    const store = createTrashStore([row()]);
    const { baseUrl, auth, close } = await build(store);
    try {
      const response = await fetch(`${baseUrl}/items/trash/purge?force=1`, {
        method: 'POST',
        headers: auth,
      });
      assert.equal(response.status, 200);
      assert.equal((await response.json()).purged, 0);
    } finally {
      await close();
    }
  });

  test('trash endpoints require the bearer token', async () => {
    const store = createTrashStore([row()]);
    const { baseUrl, close } = await build(store);
    try {
      for (const path of ['/items?trashed=1', `/items/${row().id}/trash`]) {
        const response = await fetch(`${baseUrl}${path}`, { method: path.includes('trash') ? 'POST' : 'GET' });
        assert.equal(response.status, 401, `${path} must be authenticated`);
      }
    } finally {
      await close();
    }
  });
});
