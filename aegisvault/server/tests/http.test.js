import test from 'node:test';
import assert from 'node:assert/strict';

import { buildApp, listen } from './helpers/buildApp.js';

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

/** Builds a minimal valid multipart body containing one encrypted file. */
function buildMultipart({ bytes, fields, filename = 'blob.bin', thumbBytes }) {
  const boundary = '----aegisvaulttest' + Math.random().toString(16).slice(2);
  const parts = [];
  for (const [key, value] of Object.entries(fields)) {
    parts.push(
      Buffer.from(
        `--${boundary}\r\nContent-Disposition: form-data; name="${key}"\r\n\r\n${value}\r\n`,
      ),
    );
  }
  parts.push(
    Buffer.from(
      `--${boundary}\r\nContent-Disposition: form-data; name="file"; filename="${filename}"\r\n` +
        'Content-Type: application/octet-stream\r\n\r\n',
    ),
  );
  parts.push(Buffer.from(bytes));
  parts.push(Buffer.from('\r\n'));
  if (thumbBytes) {
    parts.push(
      Buffer.from(
        `--${boundary}\r\nContent-Disposition: form-data; name="thumbnail"; filename="thumb.bin"\r\n` +
          'Content-Type: application/octet-stream\r\n\r\n',
      ),
    );
    parts.push(Buffer.from(thumbBytes));
    parts.push(Buffer.from('\r\n'));
  }
  parts.push(Buffer.from(`--${boundary}--\r\n`));
  return {
    body: Buffer.concat(parts),
    contentType: `multipart/form-data; boundary=${boundary}`,
  };
}

function validFields(size, { thumb } = {}) {
  return {
    encrypted_name: 'v1:AAAAAAAAAAAAAAAA:AQIDBA==',
    category: 'VIDEOS',
    folder_id: 'travel',
    tags: JSON.stringify(['trip', '2024']),
    mime_type: 'video/mp4',
    size_bytes: String(size),
    iv_hex: '11'.repeat(16),
    ...(thumb ? { thumb_iv_hex: '22'.repeat(12) } : {}),
  };
}

async function withServer(fn, overrides) {
  const ctx = buildApp(overrides);
  const server = await listen(ctx.app);
  try {
    await fn({ ...ctx, ...server });
  } finally {
    await server.close();
  }
}

test('GET /ping is public and instant', async () => {
  await withServer(async ({ baseUrl }) => {
    const started = Date.now();
    const res = await fetch(`${baseUrl}/ping`);
    const body = await res.json();
    assert.equal(res.status, 200);
    assert.equal(body.ok, true);
    assert.equal(body.service, 'aegisvault-bridge');
    assert.ok(Date.now() - started < 1000);
  });
});

test('protected routes reject missing or wrong secrets', async () => {
  await withServer(async ({ baseUrl }) => {
    for (const path of ['/items', '/health', '/stream/1000']) {
      const missing = await fetch(`${baseUrl}${path}`);
      assert.equal(missing.status, 401, `${path} without token`);
      assert.match(missing.headers.get('www-authenticate') ?? '', /Bearer/);

      const wrong = await fetch(`${baseUrl}${path}`, {
        headers: { authorization: 'Bearer nope-nope-nope-nope' },
      });
      assert.equal(wrong.status, 401, `${path} with wrong token`);
    }
  });
});

test('GET /items starts empty and returns a stable envelope', async () => {
  await withServer(async ({ baseUrl, auth }) => {
    const res = await fetch(`${baseUrl}/items`, { headers: auth });
    assert.equal(res.status, 200);
    assert.deepEqual(await res.json(), { items: [], count: 0, limit: 500, offset: 0 });
  });
});

test('POST /upload stores the blob and returns the created row', async () => {
  await withServer(async ({ baseUrl, auth, client, store }) => {
    const payload = Buffer.from('ENCRYPTED-CIPHERTEXT-'.repeat(20));
    const { body, contentType } = buildMultipart({
      bytes: payload,
      fields: validFields(payload.length),
    });
    const res = await fetch(`${baseUrl}/upload`, {
      method: 'POST',
      headers: { ...auth, 'content-type': contentType },
      body,
    });
    const json = await res.json();
    assert.equal(res.status, 201, JSON.stringify(json));
    assert.match(json.item.id, UUID_RE);
    assert.equal(json.item.category, 'VIDEOS');
    assert.equal(json.item.size_bytes, payload.length);
    assert.deepEqual(json.item.tags, ['trip', '2024']);
    assert.equal(json.item.mime_type, 'video/mp4');
    assert.ok(json.item.tg_message_id >= 1000);

    // forceDocument must always be used for ciphertext.
    assert.equal(client.uploadCalls.length, 1);
    assert.equal(client.uploadCalls[0].forceDocument, true);
    assert.equal(client.uploadCalls[0].size, payload.length);

    // The store is the source of truth for /items.
    const list = await (await fetch(`${baseUrl}/items`, { headers: auth })).json();
    assert.equal(list.count, 1);
    assert.equal(list.items[0].id, json.item.id);
    assert.equal((await store.stats()).totalBytes, payload.length);
  });
});

test('POST /upload accepts an optional encrypted thumbnail', async () => {
  await withServer(async ({ baseUrl, auth, client }) => {
    const payload = Buffer.from('x'.repeat(9000));
    const thumb = Buffer.from('THUMBNAIL-CIPHERTEXT');
    const { body, contentType } = buildMultipart({
      bytes: payload,
      thumbBytes: thumb,
      fields: validFields(payload.length, { thumb: true }),
    });
    const res = await fetch(`${baseUrl}/upload`, {
      method: 'POST',
      headers: { ...auth, 'content-type': contentType },
      body,
    });
    const json = await res.json();
    assert.equal(res.status, 201, JSON.stringify(json));
    assert.ok(json.item.thumb_message_id > 0);
    assert.equal(json.item.thumb_iv_hex, '22'.repeat(12));
    assert.equal(client.uploadCalls.length, 2);
  });
});

test('POST /upload rejects a mismatched size_bytes', async () => {
  await withServer(async ({ baseUrl, auth, client }) => {
    const payload = Buffer.from('1234567890');
    const { body, contentType } = buildMultipart({
      bytes: payload,
      fields: validFields(payload.length + 5),
    });
    const res = await fetch(`${baseUrl}/upload`, {
      method: 'POST',
      headers: { ...auth, 'content-type': contentType },
      body,
    });
    const json = await res.json();
    assert.equal(res.status, 400);
    assert.match(json.error.message, /must equal the declared size/);
    assert.equal(client.uploadCalls.length, 0);
  });
});

test('POST /upload validates metadata before touching Telegram', async () => {
  await withServer(async ({ baseUrl, auth, client }) => {
    const payload = Buffer.from('abc');
    const fields = { ...validFields(payload.length), iv_hex: 'nothex' };
    const { body, contentType } = buildMultipart({ bytes: payload, fields });
    const res = await fetch(`${baseUrl}/upload`, {
      method: 'POST',
      headers: { ...auth, 'content-type': contentType },
      body,
    });
    assert.equal(res.status, 400);
    assert.equal(client.uploadCalls.length, 0);
  });
});

test('GET /stream serves a full body with 200 and correct headers', async () => {
  await withServer(async ({ baseUrl, auth, client, store }) => {
    const payload = Buffer.from('ABCDEFGHIJ'.repeat(400)); // 4000 bytes
    const messageId = client.putDocument(payload, { mimeType: 'video/mp4' });
    await store.create({
      encrypted_name: 'v1:iv:ct',
      category: 'VIDEOS',
      tags: [],
      mime_type: 'video/mp4',
      size_bytes: payload.length,
      iv_hex: 'aa'.repeat(16),
      tg_message_id: messageId,
    });

    const res = await fetch(`${baseUrl}/stream/${messageId}`, { headers: auth });
    assert.equal(res.status, 200);
    assert.equal(res.headers.get('accept-ranges'), 'bytes');
    assert.equal(res.headers.get('content-length'), String(payload.length));
    assert.equal(res.headers.get('content-type'), 'video/mp4');
    assert.equal(res.headers.get('x-vault-iv-hex'), 'aa'.repeat(16));
    assert.ok(res.headers.get('etag'));
    const body = Buffer.from(await res.arrayBuffer());
    assert.equal(body.length, payload.length);
    assert.ok(body.equals(payload));
  });
});

test('GET /stream honours Range and returns 206 slices', async () => {
  await withServer(async ({ baseUrl, auth, client }) => {
    const payload = Buffer.from(Array.from({ length: 10000 }, (_, i) => i % 251));
    const messageId = client.putDocument(payload);

    // Range entirely inside the first 4 KiB-aligned chunk.
    const small = await fetch(`${baseUrl}/stream/${messageId}`, {
      headers: { ...auth, range: 'bytes=10-109' },
    });
    assert.equal(small.status, 206);
    assert.equal(small.headers.get('content-range'), 'bytes 10-109/10000');
    assert.equal(small.headers.get('content-length'), '100');
    assert.ok(Buffer.from(await small.arrayBuffer()).equals(payload.subarray(10, 110)));

    // Range that crosses the 4 KiB alignment boundary.
    const crossing = await fetch(`${baseUrl}/stream/${messageId}`, {
      headers: { ...auth, range: 'bytes=4000-9000' },
    });
    assert.equal(crossing.status, 206);
    assert.equal(crossing.headers.get('content-range'), 'bytes 4000-9000/10000');
    assert.ok(Buffer.from(await crossing.arrayBuffer()).equals(payload.subarray(4000, 9001)));

    // Suffix range.
    const tail = await fetch(`${baseUrl}/stream/${messageId}`, {
      headers: { ...auth, range: 'bytes=-50' },
    });
    assert.equal(tail.status, 206);
    assert.equal(tail.headers.get('content-range'), 'bytes 9950-9999/10000');
    assert.ok(Buffer.from(await tail.arrayBuffer()).equals(payload.subarray(9950)));
  });
});

test('GET /stream returns 416 for an unsatisfiable range', async () => {
  await withServer(async ({ baseUrl, auth, client }) => {
    const messageId = client.putDocument(Buffer.from('tiny'));
    const res = await fetch(`${baseUrl}/stream/${messageId}`, {
      headers: { ...auth, range: 'bytes=9999-' },
    });
    assert.equal(res.status, 416);
    assert.equal(res.headers.get('content-range'), 'bytes */4');
  });
});

test('HEAD /stream returns headers only', async () => {
  await withServer(async ({ baseUrl, auth, client }) => {
    const payload = Buffer.from('x'.repeat(7000));
    const messageId = client.putDocument(payload);
    const res = await fetch(`${baseUrl}/stream/${messageId}`, { method: 'HEAD', headers: auth });
    assert.equal(res.status, 200);
    assert.equal(res.headers.get('content-length'), '7000');
    assert.equal((await res.arrayBuffer()).byteLength, 0);
  });
});

test('GET /stream supports conditional requests via ETag', async () => {
  await withServer(async ({ baseUrl, auth, client }) => {
    const messageId = client.putDocument(Buffer.from('etag-body'));
    const first = await fetch(`${baseUrl}/stream/${messageId}`, { headers: auth });
    const etag = first.headers.get('etag');
    await first.arrayBuffer();
    const second = await fetch(`${baseUrl}/stream/${messageId}`, {
      headers: { ...auth, 'if-none-match': etag },
    });
    assert.equal(second.status, 304);
  });
});

test('GET /stream resolves the item channel and never deletes the row on a miss', async () => {
  await withServer(async ({ baseUrl, auth, client, store, gateway }) => {
    const payload = Buffer.from('channel-aware');
    const messageId = client.putDocument(payload, { mimeType: 'video/mp4' });
    const row = await store.create({
      encrypted_name: 'v1:iv:ct',
      category: 'VIDEOS',
      tags: [],
      mime_type: 'video/mp4',
      size_bytes: payload.length,
      iv_hex: 'aa'.repeat(16),
      tg_message_id: messageId,
      channel_id: '-100777',
    });

    const seen = [];
    const realChannelForItem = typeof gateway.channelForItem === 'function'
      ? gateway.channelForItem.bind(gateway)
      : null;
    const realLocation = gateway.getDocumentLocation.bind(gateway);
    gateway.channelForItem = (channelId) => {
      seen.push(['channelForItem', channelId]);
      return realChannelForItem ? realChannelForItem(channelId) : undefined;
    };
    gateway.getDocumentLocation = (id, ref) => {
      seen.push(['getDocumentLocation', ref?.display ?? null]);
      return realLocation(id, ref);
    };

    const res = await fetch(`${baseUrl}/stream/${messageId}`, { headers: auth });
    assert.equal(res.status, 200);
    assert.ok(Buffer.from(await res.arrayBuffer()).equals(payload));
    assert.deepEqual(seen[0], ['channelForItem', '-100777']);
    assert.ok(
      seen.some(([name, ref]) => name === 'getDocumentLocation' && ref !== null),
      'a resolved channel ref is passed to the Telegram lookup',
    );

    // B3 regression: a message missing from Telegram must 410 WITHOUT
    // deleting the metadata row (the row is the only pointer to the file).
    const orphan = await store.create({
      encrypted_name: 'v1:iv:ct',
      category: 'VIDEOS',
      tags: [],
      mime_type: 'video/mp4',
      size_bytes: 10,
      iv_hex: 'bb'.repeat(16),
      tg_message_id: 424242,
      channel_id: '-100777',
    });
    const missing = await fetch(`${baseUrl}/stream/424242`, { headers: auth });
    assert.equal(missing.status, 410);
    assert.ok(await store.getById(orphan.id), 'stream miss must not delete the metadata row');
    assert.ok(await store.getById(row.id), 'unrelated rows are untouched too');
  });
});

test('POST /upload stores split linkage and validates the part pair', async () => {
  await withServer(async ({ baseUrl, auth }) => {
    const payload = Buffer.from('part-zero-bytes');
    const post = (fields) => {
      const { body, contentType } = buildMultipart({ bytes: payload, fields });
      return fetch(`${baseUrl}/upload`, {
        method: 'POST',
        headers: { ...auth, 'content-type': contentType },
        body,
      });
    };

    const ok = await post({ ...validFields(payload.length), part_index: '0', total_parts: '3' });
    assert.equal(ok.status, 201);
    const created = await ok.json();
    assert.equal(created.item.part_index, 0);
    assert.equal(created.item.total_parts, 3);

    const unpaired = await post({ ...validFields(payload.length), part_index: '1' });
    assert.equal(unpaired.status, 400);

    const outOfRange = await post({ ...validFields(payload.length), part_index: '3', total_parts: '3' });
    assert.equal(outOfRange.status, 400);
  });
});

test('PATCH /items/:id re-organises without touching Telegram', async () => {
  await withServer(async ({ baseUrl, auth, client }) => {
    const payload = Buffer.from('patch-me');
    const { body, contentType } = buildMultipart({ bytes: payload, fields: validFields(payload.length) });
    const created = await (
      await fetch(`${baseUrl}/upload`, {
        method: 'POST',
        headers: { ...auth, 'content-type': contentType },
        body,
      })
    ).json();
    const uploadsBefore = client.uploadCalls.length;

    const res = await fetch(`${baseUrl}/items/${created.item.id}`, {
      method: 'PATCH',
      headers: { ...auth, 'content-type': 'application/json' },
      body: JSON.stringify({ folder_id: 'archive', tags: ['done'], category: 'docs' }),
    });
    const json = await res.json();
    assert.equal(res.status, 200, JSON.stringify(json));
    assert.equal(json.item.folder_id, 'archive');
    assert.deepEqual(json.item.tags, ['done']);
    assert.equal(json.item.category, 'DOCS');
    assert.equal(client.uploadCalls.length, uploadsBefore);

    const invalid = await fetch(`${baseUrl}/items/${created.item.id}`, {
      method: 'PATCH',
      headers: { ...auth, 'content-type': 'application/json' },
      body: JSON.stringify({}),
    });
    assert.equal(invalid.status, 400);
  });
});

test('GET /items filters by category, folder and tag', async () => {
  await withServer(async ({ baseUrl, auth, store }) => {
    await store.create({
      encrypted_name: 'a', category: 'PHOTOS', folder_id: 'f1', tags: ['sun'], mime_type: 'image/jpeg',
      size_bytes: 10, iv_hex: '00'.repeat(16), tg_message_id: 1,
    });
    await store.create({
      encrypted_name: 'b', category: 'DOCS', folder_id: 'f2', tags: ['tax'], mime_type: 'application/pdf',
      size_bytes: 20, iv_hex: '00'.repeat(16), tg_message_id: 2,
    });

    const photos = await (await fetch(`${baseUrl}/items?category=photos`, { headers: auth })).json();
    assert.equal(photos.count, 1);
    assert.equal(photos.items[0].encrypted_name, 'a');

    const folder = await (await fetch(`${baseUrl}/items?folder_id=f2`, { headers: auth })).json();
    assert.equal(folder.count, 1);
    assert.equal(folder.items[0].encrypted_name, 'b');

    const tag = await (await fetch(`${baseUrl}/items?tag=tax`, { headers: auth })).json();
    assert.equal(tag.count, 1);

    const bad = await fetch(`${baseUrl}/items?category=nope`, { headers: auth });
    assert.equal(bad.status, 400);
  });
});

test('DELETE /items/:id removes Telegram messages and the row', async () => {
  await withServer(async ({ baseUrl, auth, client, store }) => {
    const payload = Buffer.from('delete-me');
    const messageId = client.putDocument(payload);
    const item = await store.create({
      encrypted_name: 'v1:x:y', category: 'OTHER', tags: [], mime_type: 'application/octet-stream',
      size_bytes: payload.length, iv_hex: 'bb'.repeat(16), tg_message_id: messageId,
    });

    const res = await fetch(`${baseUrl}/items/${item.id}`, { method: 'DELETE', headers: auth });
    const json = await res.json();
    assert.equal(res.status, 200, JSON.stringify(json));
    assert.equal(json.deleted, true);
    assert.deepEqual(json.telegram.deleted, [messageId]);
    assert.ok(client.deleted.includes(messageId));

    const gone = await fetch(`${baseUrl}/items/${item.id}`, { headers: auth });
    assert.equal(gone.status, 404);
  });
});

test('DELETE /items/:id is 404 for unknown ids and 400 for bad ids', async () => {
  await withServer(async ({ baseUrl, auth }) => {
    const unknown = await fetch(`${baseUrl}/items/3f1b2c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d`, {
      method: 'DELETE',
      headers: auth,
    });
    assert.equal(unknown.status, 404);
    const bad = await fetch(`${baseUrl}/items/not-a-uuid`, { method: 'DELETE', headers: auth });
    assert.equal(bad.status, 400);
  });
});

test('GET /health reports store status and memory', async () => {
  await withServer(async ({ baseUrl, auth }) => {
    const res = await fetch(`${baseUrl}/health`, { headers: auth });
    const json = await res.json();
    assert.equal(res.status, 200);
    assert.equal(json.store, 'memory');
    assert.equal(json.checks.store, 'ok');
    assert.ok(json.memoryMb >= 0);
  });
});

test('unknown routes return a JSON 404', async () => {
  await withServer(async ({ baseUrl }) => {
    const res = await fetch(`${baseUrl}/nope`);
    assert.equal(res.status, 404);
    const json = await res.json();
    assert.equal(json.error.code, 'NOT_FOUND');
  });
});

test('CORS preflight exposes Range headers', async () => {
  await withServer(async ({ baseUrl }) => {
    const res = await fetch(`${baseUrl}/stream/1000`, {
      method: 'OPTIONS',
      headers: {
        origin: 'https://example.com',
        'access-control-request-method': 'GET',
        'access-control-request-headers': 'authorization,range',
      },
    });
    assert.ok([200, 204].includes(res.status));
    assert.match(res.headers.get('access-control-allow-headers') ?? '', /Range/i);
    assert.match(res.headers.get('access-control-expose-headers') ?? '', /Content-Range/i);
  });
});

test('POST /upload deletes its temp spool files before responding', async () => {
  const fs = await import('node:fs');
  await withServer(async ({ baseUrl, auth, tempStorage }) => {
    const payload = Buffer.from('spooled'.repeat(500));
    const { body, contentType } = buildMultipart({
      bytes: payload,
      fields: validFields(payload.length),
    });
    const res = await fetch(`${baseUrl}/upload`, {
      method: 'POST',
      headers: { ...auth, 'content-type': contentType },
      body,
    });
    assert.equal(res.status, 201);

    // Nothing should be left on the ephemeral disk once the response is sent.
    const leftover = fs.existsSync(tempStorage.root)
      ? fs.readdirSync(tempStorage.root).flatMap((dir) =>
          fs.readdirSync(`${tempStorage.root}/${dir}`),
        )
      : [];
    assert.deepEqual(leftover, []);
  });
});
