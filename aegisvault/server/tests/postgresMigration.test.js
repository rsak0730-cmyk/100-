/**
 * Real-PostgreSQL migration tests for PostgresVaultStore.
 *
 * Regression context: the embedded SCHEMA_SQL created indexes over newer
 * columns (owner_id, channel_id, ...) BEFORE the ALTERs that add those
 * columns to an older table. On the live database (table created by an
 * earlier build, so CREATE TABLE IF NOT EXISTS was a no-op) the run died
 * with 42703 undefined_column and the metadata store never initialized —
 * while /ping kept reporting the service healthy.
 *
 * These tests run against a real Postgres (CI provisions one via a
 * service container; locally they skip unless TEST_POSTGRES_URL (or
 * DATABASE_URL) is set). They cover: fresh-database init, upgrade of a
 * pre-owner_id schema with data preserved, and idempotent re-runs.
 * No credentials are printed; the URL is only ever read from the env.
 */
import { test } from 'node:test';
import assert from 'node:assert/strict';
import pg from 'pg';

import { PostgresVaultStore } from '../src/store/PostgresVaultStore.js';

const PG_URL = process.env.TEST_POSTGRES_URL || process.env.DATABASE_URL || '';
const SKIP = !PG_URL;
console.log(`::notice::postgres-migration tests configured=${!SKIP}`);

async function resetSchema(pool) {
  await pool.query('DROP TABLE IF EXISTS vault_items, vault_tombstones CASCADE');
}

async function columnNames(pool) {
  const { rows } = await pool.query(
    "SELECT column_name FROM information_schema.columns WHERE table_name = 'vault_items'",
  );
  return new Set(rows.map((r) => r.column_name));
}

async function indexNames(pool) {
  const { rows } = await pool.query(
    "SELECT indexname FROM pg_indexes WHERE tablename = 'vault_items'",
  );
  return new Set(rows.map((r) => r.indexname));
}

/** The pre-upgrade shape: no channel_id/owner_id/content_sha256/parts/is_trashed. */
const OLD_SCHEMA_SQL = `
CREATE TABLE vault_items (
  id             uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  encrypted_name text        NOT NULL,
  category       text        NOT NULL DEFAULT 'OTHER',
  folder_id      text,
  tags           text[]      NOT NULL DEFAULT '{}',
  mime_type      text        NOT NULL DEFAULT 'application/octet-stream',
  size_bytes     bigint      NOT NULL DEFAULT 0,
  iv_hex         text        NOT NULL DEFAULT '',
  tg_message_id  bigint      NOT NULL,
  created_at     timestamptz NOT NULL DEFAULT now(),
  updated_at     timestamptz NOT NULL DEFAULT now()
);
INSERT INTO vault_items (encrypted_name, category, tg_message_id, size_bytes)
VALUES ('v1:legacy:payload', 'VIDEOS', 424242, 987654);
`;

test('fresh database: migrate creates the full schema and round-trips a row', { skip: SKIP }, async () => {
  const pool = new pg.Pool({ connectionString: PG_URL });
  try {
    await resetSchema(pool);
    const store = new PostgresVaultStore(pool);
    await store.migrate();

    const columns = await columnNames(pool);
    for (const column of ['owner_id', 'channel_id', 'content_sha256', 'part_index', 'total_parts', 'is_trashed']) {
      assert.ok(columns.has(column), `fresh schema must include ${column}`);
    }
    const indexes = await indexNames(pool);
    assert.ok(indexes.has('idx_vault_items_owner'), 'owner index must exist');

    const created = await store.create({
      encrypted_name: 'v1:fresh:payload',
      category: 'MUSIC',
      tags: ['chill'],
      mime_type: 'audio/mpeg',
      size_bytes: 12345,
      iv_hex: 'aabb',
      tg_message_id: 777001,
      channel_id: '-1001234567890',
    });
    assert.ok(created.id);
    const fetched = await store.getById(created.id);
    assert.equal(fetched.encrypted_name, 'v1:fresh:payload');
    assert.equal(Number(fetched.tg_message_id), 777001);

    // Idempotent: a second migrate on the same store is a no-op.
    await store.migrate();
  } finally {
    await resetSchema(pool).catch(() => {});
    await pool.end();
  }
});

test('upgrade: pre-owner_id table migrates without losing its rows', { skip: SKIP }, async () => {
  const pool = new pg.Pool({ connectionString: PG_URL });
  try {
    await resetSchema(pool);
    await pool.query(OLD_SCHEMA_SQL);
    assert.equal((await columnNames(pool)).has('owner_id'), false, 'fixture must start pre-owner_id');

    const store = new PostgresVaultStore(pool);
    // The regression: this used to throw 42703 (owner_id does not exist).
    await store.migrate();

    const columns = await columnNames(pool);
    for (const column of ['owner_id', 'channel_id', 'content_sha256', 'part_index', 'total_parts', 'is_trashed']) {
      assert.ok(columns.has(column), `upgrade must add ${column}`);
    }
    const indexes = await indexNames(pool);
    assert.ok(indexes.has('idx_vault_items_owner'), 'owner index must exist after upgrade');

    // Data preserved, untouched (no invented ownership either).
    const { rows } = await pool.query(
      'SELECT encrypted_name, tg_message_id, owner_id FROM vault_items',
    );
    assert.equal(rows.length, 1);
    assert.equal(rows[0].encrypted_name, 'v1:legacy:payload');
    assert.equal(Number(rows[0].tg_message_id), 424242);
    assert.equal(rows[0].owner_id, null);

    // And the store serves the upgraded table normally.
    const items = await store.list();
    assert.equal(items.length, 1);
    assert.equal(Number(items[0].tg_message_id), 424242);
    assert.equal(items[0].is_trashed, false);

    // Re-running the migration on the upgraded schema stays a no-op.
    await store.migrate();
    const again = await store.list();
    assert.equal(again.length, 1);
  } finally {
    await resetSchema(pool).catch(() => {});
    await pool.end();
  }
});
