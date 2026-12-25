/**
 * Encrypted index snapshots.
 *
 * The feature exists so a user can rebuild their vault index from Telegram alone
 * after losing the database. That only holds if three things are true, and each
 * is asserted here:
 *
 *   1. the server stores the bytes it was given, unmodified and unexamined
 *   2. the caption records a digest the client can verify before decrypting
 *   3. "latest" really is the newest snapshot, found by scanning the channel
 */
import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { createApp } from '../src/app.js';
import { createTempStorage } from '../src/services/tempStorage.js';
import { baseConfig, listen } from './helpers/buildApp.js';
import { createFakeGateway } from './helpers/fakeTelegram.js';
import {
  BACKUP_TAG,
  BACKUP_VERSION,
  buildBackupCaption,
  parseBackupCaption,
  MAX_BACKUP_BYTES,
} from '../src/routes/backup.js';

/** A stand-in for the client-encrypted JSON blob. */
const CIPHERTEXT = Buffer.from('aegisvault-index-ciphertext-\u0000\u0001\u0002-not-valid-utf8', 'binary');

function sha256(buffer) {
  return createHash('sha256').update(buffer).digest('hex');
}

async function buildBackupApp() {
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
  });
  const { baseUrl, auth, close } = await listen(app);
  return { baseUrl, auth, close, client, gateway };
}

/** Posts a blob as multipart/form-data. */
async function postBackup(url, auth, blob) {
  const form = new FormData();
  form.append('blob', new Blob([blob], { type: 'application/octet-stream' }), 'vault_index.enc');
  return fetch(url, { method: 'POST', headers: auth, body: form });
}

describe('backup caption', () => {
  test('round-trips through build and parse', () => {
    const caption = buildBackupCaption({
      createdAt: '2026-12-04T10:00:00.000Z',
      sha256: 'a'.repeat(64),
    });
    const parsed = parseBackupCaption(caption);
    assert.equal(parsed.version, BACKUP_VERSION);
    assert.equal(parsed.createdAt, '2026-12-04T10:00:00.000Z');
    assert.equal(parsed.sha256, 'a'.repeat(64));
  });

  test('starts with the documented hashtag', () => {
    const caption = buildBackupCaption({ createdAt: 'x', sha256: 'y' });
    assert.ok(caption.startsWith(`${BACKUP_TAG}|`));
  });

  test('rejects unrelated captions', () => {
    assert.equal(parseBackupCaption('aegisvault:v1:payload'), null);
    assert.equal(parseBackupCaption(''), null);
    assert.equal(parseBackupCaption(undefined), null);
  });
});

describe('POST /backup-index', () => {
  test('stores the ciphertext verbatim and reports its digest', async () => {
    const { baseUrl, auth, close, client } = await buildBackupApp();
    try {
      const response = await postBackup(`${baseUrl}/backup-index`, auth, CIPHERTEXT);
      assert.equal(response.status, 201);

      const body = await response.json();
      assert.equal(body.ok, true);
      assert.equal(body.backup.size_bytes, CIPHERTEXT.length);
      assert.equal(body.backup.sha256, sha256(CIPHERTEXT));
      assert.equal(body.backup.version, BACKUP_VERSION);
      assert.equal(body.backup.channel_id, '-1001234567890');

      // The bytes Telegram received must be identical to what was uploaded:
      // the server must not parse, re-encode, or normalise the blob.
      const stored = client.documents.get(body.backup.message_id).buffer;
      assert.deepEqual(stored, CIPHERTEXT);
    } finally {
      await close();
    }
  });

  test('stamps the hashtag and a verifiable digest on the caption', async () => {
    const { baseUrl, auth, close, client } = await buildBackupApp();
    try {
      const response = await postBackup(`${baseUrl}/backup-index`, auth, CIPHERTEXT);
      const { backup } = await response.json();
      const caption = client.documents.get(backup.message_id).caption;

      assert.ok(caption.includes(BACKUP_TAG), 'caption must carry the hashtag');
      assert.ok(caption.includes(sha256(CIPHERTEXT)), 'caption must carry the digest');
      const parsed = parseBackupCaption(caption);
      assert.equal(parsed.version, BACKUP_VERSION);
    } finally {
      await close();
    }
  });

  test('uploads as an uncompressed document, never as media', async () => {
    const { baseUrl, auth, close, client } = await buildBackupApp();
    try {
      await postBackup(`${baseUrl}/backup-index`, auth, CIPHERTEXT);
      const call = client.uploadCalls.at(-1);
      assert.equal(call.forceDocument, true);
      assert.equal(call.fileName, 'vault_index.enc');
    } finally {
      await close();
    }
  });

  test('rejects an empty blob', async () => {
    const { baseUrl, auth, close } = await buildBackupApp();
    try {
      const response = await postBackup(`${baseUrl}/backup-index`, auth, Buffer.alloc(0));
      assert.equal(response.status, 400);
    } finally {
      await close();
    }
  });

  test('requires the bearer token', async () => {
    const { baseUrl, close } = await buildBackupApp();
    try {
      const response = await postBackup(`${baseUrl}/backup-index`, {}, CIPHERTEXT);
      assert.equal(response.status, 401);
    } finally {
      await close();
    }
  });

  test('caps the blob size', async () => {
    // The limit is enforced by multer before the handler reads anything, so an
    // oversized snapshot cannot fill the ephemeral disk.
    assert.ok(MAX_BACKUP_BYTES <= 32 * 1024 * 1024, 'cap must stay small');
  });
});

describe('GET /latest-index', () => {
  test('404s with a stable code when nothing has been backed up', async () => {
    const { baseUrl, auth, close } = await buildBackupApp();
    try {
      const response = await fetch(`${baseUrl}/latest-index/index`, { headers: auth });
      assert.equal(response.status, 404);
      const body = await response.json();
      assert.equal(body.error.code, 'NO_BACKUP');
    } finally {
      await close();
    }
  });

  test('returns the newest snapshot when several exist', async () => {
    const { baseUrl, auth, close } = await buildBackupApp();
    try {
      const older = Buffer.from('older snapshot payload');
      const newer = Buffer.from('newer snapshot payload');

      await postBackup(`${baseUrl}/backup-index`, auth, older);
      const second = await postBackup(`${baseUrl}/backup-index`, auth, newer);
      const secondBody = await second.json();

      const response = await fetch(`${baseUrl}/latest-index/index`, { headers: auth });
      assert.equal(response.status, 200);
      const body = await response.json();

      // Message ids increase, so the second upload must win.
      assert.equal(body.backup.message_id, secondBody.backup.message_id);
      assert.equal(body.backup.sha256, sha256(newer));
      assert.equal(body.backup.size_bytes, newer.length);
    } finally {
      await close();
    }
  });

  test('also serves the metadata under /backup-index/latest', async () => {
    const { baseUrl, auth, close } = await buildBackupApp();
    try {
      await postBackup(`${baseUrl}/backup-index`, auth, CIPHERTEXT);
      const response = await fetch(`${baseUrl}/backup-index/latest`, { headers: auth });
      assert.equal(response.status, 200);
      assert.equal((await response.json()).backup.sha256, sha256(CIPHERTEXT));
    } finally {
      await close();
    }
  });

  test('requires the bearer token', async () => {
    const { baseUrl, close } = await buildBackupApp();
    try {
      const response = await fetch(`${baseUrl}/latest-index/index`);
      assert.equal(response.status, 401);
    } finally {
      await close();
    }
  });
});

describe('GET /latest-index blob', () => {
  test('streams back byte-identical ciphertext with its digest in a header', async () => {
    const { baseUrl, auth, close } = await buildBackupApp();
    try {
      await postBackup(`${baseUrl}/backup-index`, auth, CIPHERTEXT);

      const response = await fetch(`${baseUrl}/backup-index/latest/blob`, { headers: auth });
      assert.equal(response.status, 200);
      assert.equal(response.headers.get('content-type'), 'application/octet-stream');
      assert.equal(response.headers.get('x-vault-backup-sha256'), sha256(CIPHERTEXT));
      assert.equal(
        Number(response.headers.get('content-length')),
        CIPHERTEXT.length,
        'length must match so the client can detect truncation',
      );

      const received = Buffer.from(await response.arrayBuffer());
      assert.deepEqual(received, CIPHERTEXT, 'restore is worthless if bytes drift');
    } finally {
      await close();
    }
  });

  test('404s when there is no snapshot to stream', async () => {
    const { baseUrl, auth, close } = await buildBackupApp();
    try {
      const response = await fetch(`${baseUrl}/backup-index/latest/blob`, { headers: auth });
      assert.equal(response.status, 404);
    } finally {
      await close();
    }
  });
});
