/**
 * Encrypted master-key backups.
 *
 * The feature exists so a reinstall can recover the ORIGINAL vault master key
 * instead of minting a new one and orphaning every stored file. The properties
 * that must hold, mirroring the index-backup guarantees:
 *
 *   1. the server stores the envelope bytes unmodified and unexamined
 *   2. the caption records a digest the client can verify before unwrapping
 *   3. "latest" really is the newest backup, found by scanning the channel
 *   4. the route is authenticated like every other vault route
 */
import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { createApp } from '../src/app.js';
import { createTempStorage } from '../src/services/tempStorage.js';
import { baseConfig, listen } from './helpers/buildApp.js';
import { createFakeGateway } from './helpers/fakeTelegram.js';
import { createMemoryKeyBackupStore } from '../src/store/KeyBackupStore.js';
import {
  KEY_BACKUP_TAG,
  KEY_BACKUP_VERSION,
  KEY_BACKUP_FILE_NAME,
  MAX_KEY_BACKUP_BYTES,
  buildKeyBackupCaption,
  parseKeyBackupCaption,
} from '../src/routes/keyBackup.js';

/** A stand-in for the client-built encrypted envelope (JSON ciphertexts). */
const ENVELOPE = Buffer.from(
  JSON.stringify({ format: 'aegisvault-key-backup', version: 1, key_id: '0123456789abcdef' }),
  'utf8',
);

function sha256(buffer) {
  return createHash('sha256').update(buffer).digest('hex');
}

async function buildKeyBackupApp({ keyBackupStore } = {}) {
  const { client, gateway } = createFakeGateway();
  const store = {
    kind: 'memory',
    async list() {
      return [];
    },
    async getById() {
      return null;
    },
    async getByTelegramMessageId() {
      return null;
    },
    async create(input) {
      return { id: 'x', ...input };
    },
    async update() {
      return null;
    },
    async remove() {
      return null;
    },
    async stats() {
      return { items: 0, bytes: 0 };
    },
  };

  const app = createApp({
    config: baseConfig(),
    store,
    gateway,
    tempStorage: createTempStorage({ ttlMs: 60_000 }),
    ...(keyBackupStore ? { keyBackupStore } : {}),
  });
  const { baseUrl, auth, close } = await listen(app);
  return { baseUrl, auth, close, client, gateway };
}

/** Posts a blob as multipart/form-data. */
async function postKeyBackup(url, auth, blob, filename = KEY_BACKUP_FILE_NAME) {
  const form = new FormData();
  form.append('blob', new Blob([blob], { type: 'application/octet-stream' }), filename);
  return fetch(url, { method: 'POST', headers: auth, body: form });
}

describe('key backup caption', () => {
  test('round-trips through build and parse', () => {
    const caption = buildKeyBackupCaption({
      createdAt: '2026-12-25T10:00:00.000Z',
      sha256: 'b'.repeat(64),
    });
    const parsed = parseKeyBackupCaption(caption);
    assert.equal(parsed.version, KEY_BACKUP_VERSION);
    assert.equal(parsed.createdAt, '2026-12-25T10:00:00.000Z');
    assert.equal(parsed.sha256, 'b'.repeat(64));
  });

  test('starts with the documented hashtag and rejects unrelated captions', () => {
    const caption = buildKeyBackupCaption({ createdAt: 'x', sha256: 'y' });
    assert.ok(caption.startsWith(`${KEY_BACKUP_TAG}|`));
    assert.equal(parseKeyBackupCaption('#VAULT_INDEX_BACKUP|1|x|y'), null);
    assert.equal(parseKeyBackupCaption(''), null);
    assert.equal(parseKeyBackupCaption(undefined), null);
  });
});

describe('POST /key-backup', () => {
  test('stores the envelope verbatim and reports its digest', async () => {
    const { baseUrl, auth, close, client } = await buildKeyBackupApp();
    try {
      const response = await postKeyBackup(`${baseUrl}/key-backup`, auth, ENVELOPE);
      assert.equal(response.status, 201);

      const body = await response.json();
      assert.equal(body.ok, true);
      assert.equal(body.key_backup.size_bytes, ENVELOPE.length);
      assert.equal(body.key_backup.sha256, sha256(ENVELOPE));
      assert.equal(body.key_backup.version, KEY_BACKUP_VERSION);
      assert.equal(body.key_backup.channel_id, '-1001234567890');

      const stored = client.documents.get(body.key_backup.message_id).buffer;
      assert.deepEqual(stored, ENVELOPE);
    } finally {
      await close();
    }
  });

  test('stamps the hashtag and digest on the caption, uploads as a document', async () => {
    const { baseUrl, auth, close, client } = await buildKeyBackupApp();
    try {
      const response = await postKeyBackup(`${baseUrl}/key-backup`, auth, ENVELOPE);
      const { key_backup } = await response.json();
      const caption = client.documents.get(key_backup.message_id).caption;

      assert.ok(caption.includes(KEY_BACKUP_TAG), 'caption must carry the hashtag');
      assert.ok(caption.includes(sha256(ENVELOPE)), 'caption must carry the digest');

      const call = client.uploadCalls.at(-1);
      assert.equal(call.forceDocument, true);
      assert.equal(call.fileName, KEY_BACKUP_FILE_NAME);
    } finally {
      await close();
    }
  });

  test('rejects an oversized envelope', async () => {
    const { baseUrl, auth, close } = await buildKeyBackupApp();
    try {
      const oversized = Buffer.alloc(MAX_KEY_BACKUP_BYTES + 1, 0x61);
      const response = await postKeyBackup(`${baseUrl}/key-backup`, auth, oversized);
      assert.equal(response.status, 413);
    } finally {
      await close();
    }
  });

  test('requires authentication', async () => {
    const { baseUrl, close } = await buildKeyBackupApp();
    try {
      const response = await postKeyBackup(`${baseUrl}/key-backup`, {}, ENVELOPE);
      assert.equal(response.status, 401);
    } finally {
      await close();
    }
  });
});

describe('GET /key-backup/latest', () => {
  test('404s with NO_KEY_BACKUP before anything is stored', async () => {
    const { baseUrl, auth, close } = await buildKeyBackupApp();
    try {
      const response = await fetch(`${baseUrl}/key-backup/latest`, { headers: auth });
      assert.equal(response.status, 404);
      const body = await response.json();
      assert.equal(body.error?.code, 'NO_KEY_BACKUP');
    } finally {
      await close();
    }
  });

  test('returns the newest backup after an upload', async () => {
    const { baseUrl, auth, close } = await buildKeyBackupApp();
    try {
      const first = await (await postKeyBackup(`${baseUrl}/key-backup`, auth, ENVELOPE)).json();
      const secondEnvelope = Buffer.from(`${ENVELOPE.toString('utf8')} `, 'utf8');
      const second = await (await postKeyBackup(`${baseUrl}/key-backup`, auth, secondEnvelope)).json();
      assert.ok(second.key_backup.message_id > first.key_backup.message_id);

      const response = await fetch(`${baseUrl}/key-backup/latest`, { headers: auth });
      assert.equal(response.status, 200);
      const body = await response.json();
      assert.equal(body.key_backup.message_id, second.key_backup.message_id);
      assert.equal(body.key_backup.sha256, sha256(secondEnvelope));
    } finally {
      await close();
    }
  });

  test('streams the exact envelope bytes back', async () => {
    const { baseUrl, auth, close } = await buildKeyBackupApp();
    try {
      await postKeyBackup(`${baseUrl}/key-backup`, auth, ENVELOPE);
      const response = await fetch(`${baseUrl}/key-backup/latest/blob`, { headers: auth });
      assert.equal(response.status, 200);
      assert.equal(response.headers.get('x-vault-key-backup-sha256'), sha256(ENVELOPE));
      const bytes = Buffer.from(await response.arrayBuffer());
      assert.deepEqual(bytes, ENVELOPE);
    } finally {
      await close();
    }
  });
});

describe('dedicated backend record', () => {
  test('rotates current into previous transactionally', async () => {
    const { baseUrl, auth, close } = await buildKeyBackupApp();
    try {
      const envB = Buffer.from(
        JSON.stringify({ format: 'aegisvault-key-backup', version: 1, key_id: 'fedcba9876543210' }),
        'utf8',
      );
      const first = await (await postKeyBackup(`${baseUrl}/key-backup`, auth, ENVELOPE)).json();
      assert.equal(first.key_backup.record_version, 1);
      assert.equal(first.key_backup.source, 'database');

      const second = await (await postKeyBackup(`${baseUrl}/key-backup`, auth, envB)).json();
      assert.equal(second.key_backup.record_version, 2);
      assert.equal(second.key_backup.rotated, true);

      const latestRes = await fetch(`${baseUrl}/key-backup/latest/blob`, { headers: auth });
      assert.equal(latestRes.headers.get('x-vault-key-backup-source'), 'database');
      assert.deepEqual(Buffer.from(await latestRes.arrayBuffer()), envB);

      const prevRes = await fetch(`${baseUrl}/key-backup/previous/blob`, { headers: auth });
      assert.equal(prevRes.status, 200);
      assert.equal(prevRes.headers.get('x-vault-key-backup-sha256'), sha256(ENVELOPE));
      assert.deepEqual(Buffer.from(await prevRes.arrayBuffer()), ENVELOPE);

      const prevMeta = await (await fetch(`${baseUrl}/key-backup/previous`, { headers: auth })).json();
      assert.equal(prevMeta.key_backup.record_version, 1);
    } finally {
      await close();
    }
  });

  test('re-uploading identical bytes does not rotate or evict previous', async () => {
    const { baseUrl, auth, close } = await buildKeyBackupApp();
    try {
      const envB = Buffer.from('{"v":2}', 'utf8');
      await postKeyBackup(`${baseUrl}/key-backup`, auth, ENVELOPE);
      await postKeyBackup(`${baseUrl}/key-backup`, auth, envB);
      const again = await (await postKeyBackup(`${baseUrl}/key-backup`, auth, envB)).json();
      assert.equal(again.key_backup.record_version, 2);
      assert.equal(again.key_backup.rotated, false);

      const prevRes = await fetch(`${baseUrl}/key-backup/previous/blob`, { headers: auth });
      assert.deepEqual(Buffer.from(await prevRes.arrayBuffer()), ENVELOPE);
    } finally {
      await close();
    }
  });

  test('previous 404s before any rotation', async () => {
    const { baseUrl, auth, close } = await buildKeyBackupApp();
    try {
      await postKeyBackup(`${baseUrl}/key-backup`, auth, ENVELOPE);
      const response = await fetch(`${baseUrl}/key-backup/previous/blob`, { headers: auth });
      assert.equal(response.status, 404);
      const body = await response.json();
      assert.equal(body.error?.code, 'NO_KEY_BACKUP');
    } finally {
      await close();
    }
  });

  test('telegram failure still stores the backup (database is authoritative)', async () => {
    const { baseUrl, auth, close, gateway } = await buildKeyBackupApp();
    try {
      const realUpload = gateway.uploadDocument;
      gateway.uploadDocument = async () => {
        throw new Error('telegram unreachable');
      };
      const response = await postKeyBackup(`${baseUrl}/key-backup`, auth, ENVELOPE);
      assert.equal(response.status, 201);
      const body = await response.json();
      assert.equal(body.key_backup.message_id, null);

      const blobRes = await fetch(`${baseUrl}/key-backup/latest/blob`, { headers: auth });
      assert.equal(blobRes.status, 200);
      assert.deepEqual(Buffer.from(await blobRes.arrayBuffer()), ENVELOPE);
      gateway.uploadDocument = realUpload;
    } finally {
      await close();
    }
  });

  test('falls back to the telegram channel when the record is empty', async () => {
    const blackholeStore = {
      kind: 'stub',
      async put() {
        return { record: { version: 0 }, rotated: false };
      },
      async getCurrent() {
        return null;
      },
      async getPrevious() {
        return null;
      },
    };
    const { baseUrl, auth, close } = await buildKeyBackupApp({ keyBackupStore: blackholeStore });
    try {
      await postKeyBackup(`${baseUrl}/key-backup`, auth, ENVELOPE);
      const meta = await (await fetch(`${baseUrl}/key-backup/latest`, { headers: auth })).json();
      assert.equal(meta.key_backup.source, 'telegram');
      assert.equal(meta.key_backup.sha256, sha256(ENVELOPE));

      const blobRes = await fetch(`${baseUrl}/key-backup/latest/blob`, { headers: auth });
      assert.equal(blobRes.headers.get('x-vault-key-backup-source'), 'telegram');
      assert.deepEqual(Buffer.from(await blobRes.arrayBuffer()), ENVELOPE);
    } finally {
      await close();
    }
  });
});

describe('memory key backup store', () => {
  test('rotates, dedupes identical puts, and copies bytes defensively', async () => {
    const store = createMemoryKeyBackupStore();
    const a = Buffer.from('aaaaaaaa');
    const b = Buffer.from('bbbbbbbb');

    const first = await store.put(a, 'sha-a', 11);
    assert.equal(first.rotated, true);
    assert.equal(first.record.version, 1);

    const dupe = await store.put(a, 'sha-a', 12);
    assert.equal(dupe.rotated, false);
    assert.equal(dupe.record.version, 1);
    assert.equal(dupe.record.telegramMessageId, 12);

    const second = await store.put(b, 'sha-b', 13);
    assert.equal(second.record.version, 2);
    assert.deepEqual((await store.getPrevious()).bytes, a);
    assert.deepEqual((await store.getCurrent()).bytes, b);

    // Mutating a returned buffer must not corrupt the store.
    (await store.getCurrent()).bytes.fill(0x7a);
    assert.deepEqual((await store.getCurrent()).bytes, b);
  });
});
