/**
 * Contract tests for the PostgreSQL store, run against an in-process stand-in
 * for node-postgres.
 *
 * There is no database in CI, and the parts of this store that actually break in
 * production are not the network: they are the SQL strings, the parameter
 * ordering, and the row -> JSON mapping. A recording fake exercises exactly
 * those, and asserts on the statements that were emitted.
 *
 * The fake deliberately matches node-postgres' return shape: `query(sql,
 * values)` resolves to `{ rows }`, and `pg` is loaded *lazily* by db.js behind
 * `await import('pg')`, which is what makes it substitutable.
 */
import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { PostgresVaultStore, SCHEMA_SQL } from '../src/store/PostgresVaultStore.js';

/**
 * Records every statement and answers with canned, Postgres-shaped rows.
 */
function createRecordingPool(responder) {
  const calls = [];
  const pool = {
    calls,
    on() {
      /* pool.on('error', ...) is a no-op here */
    },
    async end() {},
    async query(sql, values = []) {
      calls.push({ sql, values });
      const result = await responder(sql, values, calls);
      return result ?? { rows: [] };
    },
  };
  return pool;
}

/** A row shaped exactly as node-postgres returns `vault_items`. */
function row(overrides = {}) {
  return {
    id: '11111111-1111-1111-1111-111111111111',
    encrypted_name: 'v1:abc:def',
    category: 'MUSIC',
    folder_id: null,
    tags: ['chill'],
    mime_type: 'audio/mpeg',
    size_bytes: 4096, // pg returns bigint as a string when configured; number otherwise
    iv_hex: 'aabbcc',
    thumb_iv_hex: null,
    tg_message_id: 501,
    thumb_message_id: 502,
    created_at: new Date('2026-01-02T03:04:05.000Z'),
    updated_at: new Date('2026-01-02T03:04:05.000Z'),
    ...overrides,
  };
}

describe('schema', () => {
  test('adds every newer column before any index references it (42703 regression)', () => {
    // Regression: on an existing table created by an older build,
    // CREATE TABLE IF NOT EXISTS is a no-op, so an index over a newer
    // column (owner_id) failed with 42703 before its ALTER ever ran —
    // the live bridge deployed with a permanently broken metadata store.
    const firstIndexAt = SCHEMA_SQL.indexOf('CREATE INDEX');
    assert.ok(firstIndexAt > 0);
    for (const column of ['channel_id', 'content_sha256', 'part_index', 'total_parts', 'is_trashed', 'owner_id']) {
      const alterAt = SCHEMA_SQL.indexOf(`ADD COLUMN IF NOT EXISTS ${column}`);
      assert.ok(alterAt > -1, `missing ALTER for ${column}`);
      assert.ok(alterAt < firstIndexAt, `ALTER for ${column} must precede the first CREATE INDEX`);
    }
    const ownerIndexAt = SCHEMA_SQL.indexOf('idx_vault_items_owner');
    const ownerAlterAt = SCHEMA_SQL.indexOf('ADD COLUMN IF NOT EXISTS owner_id');
    assert.ok(ownerAlterAt < ownerIndexAt, 'owner_id ALTER must precede its index');
  });

  test('is idempotent and creates the table before its indexes', () => {
    assert.match(SCHEMA_SQL, /CREATE TABLE IF NOT EXISTS vault_items/);
    assert.match(SCHEMA_SQL, /CREATE INDEX IF NOT EXISTS idx_vault_items_category/);
    assert.match(SCHEMA_SQL, /CREATE INDEX IF NOT EXISTS idx_vault_items_folder_id/);

    const tableAt = SCHEMA_SQL.indexOf('CREATE TABLE');
    const firstIndexAt = SCHEMA_SQL.indexOf('CREATE INDEX');
    assert.ok(tableAt < firstIndexAt, 'table must be created before its indexes');
  });

  test('declares every column the Android VaultItemDto deserialises', () => {
    // These names are the wire contract; renaming one breaks the app silently.
    for (const column of [
      'id',
      'encrypted_name',
      'category',
      'folder_id',
      'tags',
      'mime_type',
      'size_bytes',
      'iv_hex',
      'thumb_iv_hex',
      'tg_message_id',
      'thumb_message_id',
      'created_at',
      'updated_at',
    ]) {
      assert.ok(SCHEMA_SQL.includes(column), `missing column ${column}`);
    }
  });
});

describe('migrate', () => {
  test('runs the DDL once and caches the result', async () => {
    const pool = createRecordingPool(() => ({ rows: [] }));
    const store = new PostgresVaultStore(pool);

    await store.migrate();
    await store.migrate();
    await store.migrate();

    const schemaCalls = pool.calls.filter((call) => call.sql.includes('CREATE TABLE'));
    assert.equal(schemaCalls.length, 1, 'DDL must not be replayed on every request');
  });

  test('surfaces a DDL failure as SCHEMA_FAILED and stays un-migrated for retry', async () => {
    let failDdl = true;
    const pool = createRecordingPool(() => {
      if (failDdl) {
        const error = new Error('column "owner_id" does not exist');
        error.code = '42703';
        throw error;
      }
      return { rows: [] };
    });
    const store = new PostgresVaultStore(pool);

    await assert.rejects(() => store.migrate(), (error) => {
      assert.equal(error.status, 500);
      assert.equal(error.details.code, 'SCHEMA_FAILED');
      return true;
    });
    assert.equal(store.migrated, false, 'a failed migration must not be cached as done');

    // Once the database is fixed (e.g. corrected DDL deployed), the next
    // call retries instead of serving a permanently broken store.
    failDdl = false;
    await store.migrate();
    assert.equal(store.migrated, true);
  });

  test('heals itself when a later query reports a missing table', async () => {
    let schemaRuns = 0;
    const pool = createRecordingPool((sql) => {
      if (sql.includes('CREATE TABLE')) {
        schemaRuns += 1;
        return { rows: [] };
      }
      // Simulate a database that was reset underneath a running instance.
      const error = new Error('relation "vault_items" does not exist');
      error.code = '42P01';
      throw error;
    });
    const store = new PostgresVaultStore(pool);

    await store.migrate();
    await assert.rejects(() => store.getById('x'), (error) => error.status === 500);
    assert.equal(store.migrated, false, 'a missing table must invalidate the cache');

    await store.migrate();
    assert.equal(schemaRuns, 2, 'the DDL must be replayed once the table vanishes');
  });
});

describe('create', () => {
  test('inserts every column with parameters in a matching order', async () => {
    const pool = createRecordingPool(() => ({ rows: [row()] }));
    const store = new PostgresVaultStore(pool);

    const created = await store.create({
      id: '11111111-1111-1111-1111-111111111111',
      encrypted_name: 'v1:abc:def',
      category: 'MUSIC',
      folder_id: null,
      tags: ['chill'],
      mime_type: 'audio/mpeg',
      size_bytes: 4096,
      iv_hex: 'aabbcc',
      thumb_iv_hex: null,
      tg_message_id: 501,
      thumb_message_id: 502,
    });

    const insert = pool.calls.find((call) => call.sql.startsWith('INSERT INTO vault_items'));
    assert.ok(insert, 'expected an INSERT');
    // id + encrypted_name, category, folder_id, tags, mime_type, size_bytes,
    // iv_hex, thumb_iv_hex, tg_message_id, thumb_message_id, channel_id,
    // content_sha256, part_index, total_parts
    assert.equal(insert.values.length, 15, 'id + 14 payload columns');
    assert.equal(insert.values[0], '11111111-1111-1111-1111-111111111111');
    assert.deepEqual(insert.values[4], ['chill'], 'tags must bind as a JS array for text[]');
    // Placeholder count must equal the value count, or pg throws at runtime.
    const placeholders = insert.sql.match(/\$\d+/g) ?? [];
    assert.equal(placeholders.length, insert.values.length);
    assert.equal(created.tg_message_id, 501);

    // The added columns must be part of the INSERT, not silently dropped.
    for (const column of ['channel_id', 'content_sha256', 'part_index', 'total_parts']) {
      assert.ok(insert.sql.includes(column), `expected ${column} in the INSERT`);
    }
  });

  test('records the channel and part metadata for multi-channel and split uploads', async () => {
    const pool = createRecordingPool(() => ({ rows: [row()] }));
    const store = new PostgresVaultStore(pool);

    await store.create({
      encrypted_name: 'v1:abc:def',
      category: 'MUSIC',
      tags: [],
      mime_type: 'audio/mpeg',
      size_bytes: 4096,
      iv_hex: 'aa',
      tg_message_id: 77,
      channel_id: '-1001234567890',
      content_sha256: 'f'.repeat(64),
      part_index: 1,
      total_parts: 3,
    });

    const insert = pool.calls.find((call) => call.sql.startsWith('INSERT INTO vault_items'));
    assert.ok(insert.values.includes('-1001234567890'), 'channel_id must bind');
    assert.ok(insert.values.includes('f'.repeat(64)), 'content_sha256 must bind');
    assert.ok(insert.values.includes(1), 'part_index must bind');
    assert.ok(insert.values.includes(3), 'total_parts must bind');
  });

  test('omits the id when the database may generate it', async () => {
    const pool = createRecordingPool(() => ({ rows: [row()] }));
    const store = new PostgresVaultStore(pool);

    await store.create({
      encrypted_name: 'v1:abc:def',
      category: 'PHOTOS',
      tags: [],
      mime_type: 'image/jpeg',
      size_bytes: 10,
      iv_hex: 'aa',
      tg_message_id: 9,
    });

    const insert = pool.calls.find((call) => call.sql.startsWith('INSERT'));
    assert.ok(!insert.sql.includes('(id,'), 'id must be left to gen_random_uuid()');
    assert.equal(insert.values.length, 14);
  });

  test('a duplicate Telegram message returns the existing row instead of throwing', async () => {
    // First the INSERT conflicts (no rows returned), then the look-up succeeds.
    const pool = createRecordingPool((sql) => {
      if (sql.startsWith('INSERT')) return { rows: [] };
      return { rows: [row({ tg_message_id: 501 })] };
    });
    const store = new PostgresVaultStore(pool);

    const created = await store.create({
      encrypted_name: 'v1:abc:def',
      category: 'DOCS',
      tags: [],
      mime_type: 'text/plain',
      size_bytes: 1,
      iv_hex: 'aa',
      tg_message_id: 501,
    });

    assert.equal(created.tg_message_id, 501);
  });

  test('surfaces a permission error as a readable 500', async () => {
    const pool = createRecordingPool((sql) => {
      if (sql.includes('CREATE TABLE')) return { rows: [] };
      const error = new Error('permission denied for table vault_items');
      error.code = '42501';
      throw error;
    });
    const store = new PostgresVaultStore(pool);

    await assert.rejects(
      () =>
        store.create({
          encrypted_name: 'x',
          tags: [],
          mime_type: 'text/plain',
          size_bytes: 1,
          iv_hex: 'aa',
          tg_message_id: 1,
        }),
      (error) => error.status === 500 && error.details.code === 'PERMISSION_DENIED',
    );
  });
});

describe('list', () => {
  test('orders newest first and maps rows to the wire shape', async () => {
    const pool = createRecordingPool(() => ({
      rows: [row({ created_at: new Date('2026-01-02T03:04:05.000Z') })],
    }));
    const store = new PostgresVaultStore(pool);

    const items = await store.list({});
    const select = pool.calls.find((call) => call.sql.startsWith('SELECT *'));
    assert.match(select.sql, /ORDER BY created_at DESC/);

    const [item] = items;
    assert.equal(item.created_at, '2026-01-02T03:04:05.000Z', 'timestamps must be ISO strings');
    assert.deepEqual(item.tags, ['chill']);
    assert.equal(item.size_bytes, 4096);
  });

  test('builds one placeholder per filter, decrementing nothing', async () => {
    const pool = createRecordingPool(() => ({ rows: [] }));
    const store = new PostgresVaultStore(pool);

    await store.list({ category: 'MUSIC', folderId: 'f1', tag: 'chill' });
    const select = pool.calls.find((call) => call.sql.startsWith('SELECT *'));

    assert.match(select.sql, /category = \$1/);
    assert.match(select.sql, /folder_id = \$2/);
    assert.match(select.sql, /\$3 = ANY\(tags\)/);
    assert.deepEqual(select.values, ['MUSIC', 'f1', 'chill']);
  });

  test('folder_id=null means Unsorted, so the predicate is IS NULL', async () => {
    const pool = createRecordingPool(() => ({ rows: [] }));
    const store = new PostgresVaultStore(pool);

    await store.list({ folderId: null });
    const select = pool.calls.find((call) => call.sql.startsWith('SELECT *'));

    assert.match(select.sql, /folder_id IS NULL/);
    assert.equal(select.values.length, 0);
  });

  test('limit and offset bind after the filters', async () => {
    const pool = createRecordingPool(() => ({ rows: [] }));
    const store = new PostgresVaultStore(pool);

    await store.list({ category: 'DOCS', limit: 10, offset: 20 });
    const select = pool.calls.find((call) => call.sql.startsWith('SELECT *'));

    assert.match(select.sql, /category = \$1 ORDER BY created_at DESC, id DESC LIMIT \$2 OFFSET \$3/);
    assert.deepEqual(select.values, ['DOCS', 10, 20]);
  });
});

describe('getByTelegramMessageId', () => {
  test('queries by message id (payload first) so the stream route can find a mime type', async () => {
    const pool = createRecordingPool(() => ({ rows: [row({ tg_message_id: 501 })] }));
    const store = new PostgresVaultStore(pool);

    const item = await store.getByTelegramMessageId(501);
    const select = pool.calls.find((call) => call.sql.includes('tg_message_id = $1'));
    assert.match(select.sql, /tg_message_id = \$1 OR thumb_message_id = \$1/);
    assert.deepEqual(select.values, [501, null]);
    assert.equal(item.tg_message_id, 501);
  });

  test('scopes by channel when the client supplies one', async () => {
    const pool = createRecordingPool(() => ({ rows: [row({ tg_message_id: 501 })] }));
    const store = new PostgresVaultStore(pool);

    await store.getByTelegramMessageId(501, '-100999');
    const select = pool.calls.find((call) => call.sql.includes('channel_id = $2'));
    assert.ok(select, 'expected a channel-scoped query');
    assert.deepEqual(select.values, [501, '-100999']);
  });
});

describe('update', () => {
  test('only assigns the columns that were supplied', async () => {
    const pool = createRecordingPool(() => ({ rows: [row({ tags: ['a', 'b'] })] }));
    const store = new PostgresVaultStore(pool);

    await store.update('11111111-1111-1111-1111-111111111111', { tags: ['a', 'b'] });
    const update = pool.calls.find((call) => call.sql.startsWith('UPDATE'));

    assert.match(update.sql, /SET tags = \$1, updated_at = now\(\)/);
    assert.ok(!update.sql.includes('encrypted_name'), 'an absent field must not be overwritten');
    assert.deepEqual(update.values, [['a', 'b'], '11111111-1111-1111-1111-111111111111']);
  });

  test('treats folder_id: null as an explicit move to Unsorted', async () => {
    const pool = createRecordingPool(() => ({ rows: [row({ folder_id: null })] }));
    const store = new PostgresVaultStore(pool);

    await store.update('11111111-1111-1111-1111-111111111111', { folder_id: null });
    const update = pool.calls.find((call) => call.sql.startsWith('UPDATE'));

    assert.match(update.sql, /folder_id = \$1/);
    assert.deepEqual(update.values[0], null);
  });

  test('404s when no row matched', async () => {
    const pool = createRecordingPool(() => ({ rows: [] }));
    const store = new PostgresVaultStore(pool);

    await assert.rejects(
      () => store.update('missing', { category: 'DOCS' }),
      (error) => error.status === 404,
    );
  });
});

describe('remove', () => {
  test('returns the deleted row so the caller can delete its Telegram messages', async () => {
    const pool = createRecordingPool(() => ({
      rows: [row({ tg_message_id: 501, thumb_message_id: 502 })],
    }));
    const store = new PostgresVaultStore(pool);

    const removed = await store.remove('11111111-1111-1111-1111-111111111111');
    assert.equal(removed.tg_message_id, 501);
    assert.equal(removed.thumb_message_id, 502);
  });

  test('404s for an unknown id rather than pretending success', async () => {
    const pool = createRecordingPool(() => ({ rows: [] }));
    const store = new PostgresVaultStore(pool);

    await assert.rejects(() => store.remove('nope'), (error) => error.status === 404);
  });
});

describe('stats', () => {
  test('canonical shape: live counts, byte sum, categories, trashed separate', async () => {
    const pool = createRecordingPool((sql) => {
      if (sql.includes('GROUP BY category')) {
        return { rows: [{ category: 'VIDEOS', count: 4 }, { category: 'MUSIC', count: 3 }] };
      }
      if (sql.includes('COUNT(*)')) {
        return { rows: [{ items: 7, bytes: '123456', trashed: 2 }] };
      }
      return { rows: [] };
    });
    const store = new PostgresVaultStore(pool);

    const stats = await store.stats();
    assert.equal(stats.items, 7);
    assert.equal(stats.totalBytes, 123456, 'bigint strings must become numbers');
    assert.equal(stats.bytes, 123456, 'bytes aliases totalBytes for older consumers');
    assert.equal(stats.trashed, 2);
    assert.equal(stats.byCategory.VIDEOS, 4);
    assert.equal(stats.byCategory.MUSIC, 3);
    assert.equal(stats.byCategory.PHOTOS, 0);
  });
});
