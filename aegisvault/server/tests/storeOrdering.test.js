/**
 * Pagination stability for the metadata stores.
 *
 * The Android client's full sync pages through GET /items with
 * limit/offset and then replaces its whole local cache with the result.
 * That is only safe if pages are disjoint and complete, which requires a
 * deterministic total order — `created_at DESC` alone is not one when
 * rows share a millisecond timestamp (bulk uploads do). Every store must
 * tiebreak by id DESC so offset paging cannot overlap or skip rows.
 *
 * The Postgres and Supabase stores assert the same ORDER BY in their SQL;
 * this file exercises the behaviour end-to-end against the file store,
 * which shares the contract.
 */
import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { FileVaultStore } from '../src/store/FileVaultStore.js';

async function seed(store, count, createdAt) {
  const ids = [];
  for (let i = 0; i < count; i += 1) {
    const row = await store.create({
      encrypted_name: `enc-${i}`,
      category: 'OTHER',
      mime_type: 'application/octet-stream',
      size_bytes: 10 + i,
      iv_hex: '00'.repeat(16),
      tg_message_id: 1000 + i,
    });
    ids.push(row.id);
    // Force identical timestamps: the tiebreak is the only thing keeping
    // offset pages disjoint from here on.
    store.rows.get(row.id).created_at = createdAt;
  }
  return ids;
}

describe('store list ordering', () => {
  test('pages over equal timestamps are disjoint and complete', async () => {
    const store = new FileVaultStore();
    const ids = await seed(store, 5, '2026-12-25T10:00:00.000Z');

    const seen = [];
    for (let offset = 0; ; offset += 2) {
      const page = await store.list({ limit: 2, offset });
      seen.push(...page.map((row) => row.id));
      if (page.length < 2) break;
    }

    assert.deepEqual(new Set(seen), new Set(ids), 'every row appears exactly once across pages');
    assert.equal(seen.length, ids.length);

    // Deterministic total order: created_at DESC, then id DESC.
    const expected = [...ids].sort((a, b) => b.localeCompare(a));
    assert.deepEqual(seen, expected);
  });

  test('newer rows still sort first regardless of id', async () => {
    const store = new FileVaultStore();
    const stamp = '2026-12-25T10:00:00.000Z';
    const ids = await seed(store, 3, stamp);
    const newer = await store.create({
      encrypted_name: 'enc-newer',
      category: 'OTHER',
      mime_type: 'application/octet-stream',
      size_bytes: 1,
      iv_hex: '00'.repeat(16),
      tg_message_id: 9999,
    });
    store.rows.get(newer.id).created_at = '2026-12-25T11:00:00.000Z';

    const page = await store.list({ limit: 1, offset: 0 });
    assert.equal(page[0].id, newer.id);
    assert.ok(ids.includes(page[0].id) === false);
  });
});
