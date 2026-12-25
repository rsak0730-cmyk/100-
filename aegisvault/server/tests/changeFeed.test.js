/**
 * Incremental sync change feed + store parity regressions.
 *
 * The Android client used to sync by offset-paging a full snapshot and
 * replacing its whole cache. Concurrent inserts/deletes shift OFFSET
 * pages, so a row could be skipped (or a deleted row resurrected) between
 * pages. The replacement is the cursor feed: rows changed since
 * (updated_at, id) plus hard-delete tombstones, merged in ascending
 * order. These tests pin the paging contract both stores share.
 */
import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { FileVaultStore } from '../src/store/FileVaultStore.js';
import { normaliseContentSha256, normaliseTags } from '../src/lib/validation.js';
import { buildApp, listen } from './helpers/buildApp.js';

async function seedItem(store, i, overrides = {}) {
  const row = await store.create({
    encrypted_name: `enc-${i}`,
    category: 'OTHER',
    mime_type: 'application/octet-stream',
    size_bytes: 10 + i,
    iv_hex: '00'.repeat(16),
    tg_message_id: 5000 + i,
    ...overrides,
  });
  return row;
}

describe('FileVaultStore.listChanges', () => {
  test('pages are disjoint, complete, and include tombstones in order', async () => {
    const store = new FileVaultStore();
    const a = await seedItem(store, 1);
    const b = await seedItem(store, 2);
    const c = await seedItem(store, 3);
    store.rows.get(a.id).updated_at = '2026-12-25T10:00:00.000Z';
    store.rows.get(b.id).updated_at = '2026-12-25T10:01:00.000Z';
    store.rows.get(c.id).updated_at = '2026-12-25T10:02:00.000Z';

    await store.remove(b.id);
    store.tombstones.set(b.id, '2026-12-25T10:03:00.000Z');

    const seen = [];
    let cursor = { afterUpdatedAt: '1970-01-01T00:00:00.000Z', afterId: '' };
    for (;;) {
      const page = await store.listChanges({ ...cursor, limit: 2 });
      seen.push(...page);
      if (page.length < 2) break;
      const last = page[page.length - 1];
      cursor = { afterUpdatedAt: last.changed_at, afterId: last.id };
    }

    assert.deepEqual(
      seen.map((e) => [e.id, e.deleted]),
      [
        [a.id, false],
        [c.id, false],
        [b.id, true],
      ],
    );
  });

  test('overlap cursor (empty id) re-includes the boundary timestamp', async () => {
    const store = new FileVaultStore();
    const a = await seedItem(store, 1);
    store.rows.get(a.id).updated_at = '2026-12-25T10:00:00.000Z';

    const page = await store.listChanges({
      afterUpdatedAt: '2026-12-25T10:00:00.000Z',
      afterId: '',
      limit: 10,
    });
    assert.equal(page.length, 1);
    assert.equal(page[0].id, a.id);

    const strict = await store.listChanges({
      afterUpdatedAt: '2026-12-25T10:00:00.000Z',
      afterId: a.id,
      limit: 10,
    });
    assert.equal(strict.length, 0);
  });

  test('trash filter parity: live list excludes trashed rows and vice versa', async () => {
    const store = new FileVaultStore();
    const live = await seedItem(store, 1);
    const gone = await seedItem(store, 2, { tg_message_id: 6002 });
    await store.setTrashed(gone.id, true);

    const liveList = await store.list({ trashed: false });
    const trashList = await store.list({ trashed: true });
    assert.deepEqual(liveList.map((r) => r.id), [live.id]);
    assert.deepEqual(trashList.map((r) => r.id), [gone.id]);

    const expired = await store.listExpiredTrash(30);
    assert.equal(expired.length, 0, 'just-trashed rows are not expired');
    store.rows.get(gone.id).updated_at = '2020-01-01T00:00:00.000Z';
    assert.equal((await store.listExpiredTrash(30)).length, 1);
  });

  test('create honours a caller-supplied id and records content_sha256/channel', async () => {
    const store = new FileVaultStore();
    const id = '11111111-1111-1111-1111-111111111111';
    const row = await seedItem(store, 9, {
      id,
      channel_id: '-1001234567890',
      content_sha256: 'f'.repeat(64),
    });
    assert.equal(row.id, id);
    assert.equal(row.channel_id, '-1001234567890');
    assert.equal(row.content_sha256, 'f'.repeat(64));
  });
});

describe('GET /items/changes', () => {
  test('streams cursor pages ending in a tombstone', async () => {
    const { app, store } = buildApp();
    const { baseUrl, auth, close } = await listen(app);
    try {
      const a = await seedItem(store, 1);
      const b = await seedItem(store, 2, { tg_message_id: 7002 });
      store.rows.get(a.id).updated_at = '2026-12-25T10:00:00.000Z';
      store.rows.get(b.id).updated_at = '2026-12-25T10:01:00.000Z';
      await store.remove(a.id);
      store.tombstones.set(a.id, '2026-12-25T10:02:00.000Z');

      const seen = [];
      let url = `${baseUrl}/items/changes?after=1970-01-01T00:00:00.000Z&after_id=&limit=1`;
      for (;;) {
        const res = await fetch(url, { headers: auth });
        assert.equal(res.status, 200);
        const body = await res.json();
        seen.push(...body.changes);
        if (!body.has_more) break;
        url =
          `${baseUrl}/items/changes?after=${encodeURIComponent(body.next_cursor.updated_at)}` +
          `&after_id=${encodeURIComponent(body.next_cursor.id)}&limit=1`;
      }
      assert.deepEqual(
        seen.map((e) => [e.id, e.deleted]),
        [
          [b.id, false],
          [a.id, true],
        ],
      );
    } finally {
      await close();
    }
  });

  test('rejects a malformed cursor timestamp', async () => {
    const { app } = buildApp();
    const { baseUrl, auth, close } = await listen(app);
    try {
      const res = await fetch(`${baseUrl}/items/changes?after=not-a-date`, { headers: auth });
      assert.equal(res.status, 400);
    } finally {
      await close();
    }
  });
});

describe('validation: encrypted tags + content hash', () => {
  test('a single encrypted tags element is exempt from the per-tag length cap', () => {
    const encrypted = `tags:v1:${'a'.repeat(16)}:${'b'.repeat(200)}`;
    assert.deepEqual(normaliseTags([encrypted]), [encrypted]);
    assert.deepEqual(normaliseTags(encrypted), [encrypted]);
  });

  test('plain tags still enforce their length cap', () => {
    assert.throws(() => normaliseTags(['x'.repeat(200)]), /limited to 128/);
  });

  test('content_sha256 normalises and rejects junk', () => {
    assert.equal(normaliseContentSha256('AB'.repeat(32)), 'ab'.repeat(32));
    assert.equal(normaliseContentSha256(''), null);
    assert.throws(() => normaliseContentSha256('xyz'), /64 hex/);
  });
});

describe('stats parity (file store)', () => {
  test('live counts only; trashed reported separately; bytes aliases totalBytes', async () => {
    const store = new FileVaultStore();
    await store.create({
      encrypted_name: 'a', category: 'PHOTOS', mime_type: 'image/jpeg',
      size_bytes: 100, iv_hex: '00', tg_message_id: 1,
    });
    const second = await store.create({
      encrypted_name: 'b', category: 'VIDEOS', mime_type: 'video/mp4',
      size_bytes: 250, iv_hex: '00', tg_message_id: 2,
    });
    await store.setTrashed(second.id, true);

    const stats = await store.stats();
    assert.equal(stats.items, 1);
    assert.equal(stats.totalBytes, 100);
    assert.equal(stats.bytes, 100);
    assert.equal(stats.trashed, 1);
    assert.equal(stats.byCategory.PHOTOS, 1);
    assert.equal(stats.byCategory.VIDEOS, 0);
  });
});
