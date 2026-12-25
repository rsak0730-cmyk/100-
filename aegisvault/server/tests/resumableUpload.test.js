/**
 * Resumable chunked uploads: init -> chunks (absolute offsets, idempotent
 * re-sends) -> status -> complete. The spool must reassemble byte-exactly,
 * gaps must 409, premature completes must 409 without losing the session,
 * and a completed session must not be completable twice.
 */
import test from 'node:test';
import assert from 'node:assert/strict';

import { buildApp, listen } from './helpers/buildApp.js';

async function withServer(fn, overrides) {
  const ctx = buildApp(overrides);
  const server = await listen(ctx.app);
  try {
    await fn({ ...ctx, ...server });
  } finally {
    await server.close();
  }
}

function completeFields(size, extra = {}) {
  return {
    encrypted_name: 'v1:AAAAAAAAAAAAAAAA:AQIDBA==',
    category: 'VIDEOS',
    folder_id: 'travel',
    tags: JSON.stringify(['trip']),
    mime_type: 'video/mp4',
    size_bytes: String(size),
    iv_hex: '11'.repeat(16),
    ...extra,
  };
}

function buildCompleteBody(fields, thumbBytes) {
  const boundary = '----aegistest' + Math.random().toString(16).slice(2);
  const parts = [];
  for (const [key, value] of Object.entries(fields)) {
    parts.push(
      Buffer.from(
        `--${boundary}\r\nContent-Disposition: form-data; name="${key}"\r\n\r\n${value}\r\n`,
      ),
    );
  }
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

async function initSession(baseUrl, auth, size) {
  const res = await fetch(`${baseUrl}/uploads/sessions`, {
    method: 'POST',
    headers: { ...auth, 'content-type': 'application/json' },
    body: JSON.stringify({ size_bytes: size }),
  });
  assert.equal(res.status, 201);
  const json = await res.json();
  assert.equal(json.received_bytes, 0);
  assert.equal(json.size_bytes, size);
  assert.ok(json.upload_id);
  return json.upload_id;
}

async function putChunk(baseUrl, auth, id, start, bytes, total) {
  const end = start + bytes.length - 1;
  return fetch(`${baseUrl}/uploads/sessions/${id}/chunks`, {
    method: 'PUT',
    headers: {
      ...auth,
      'content-type': 'application/octet-stream',
      'content-range': `bytes ${start}-${end}/${total}`,
    },
    body: bytes,
  });
}

async function getStatus(baseUrl, auth, id) {
  return fetch(`${baseUrl}/uploads/sessions/${id}`, { headers: auth });
}

async function complete(baseUrl, auth, id, fields, thumbBytes) {
  const { body, contentType } = buildCompleteBody(fields, thumbBytes);
  return fetch(`${baseUrl}/uploads/sessions/${id}/complete`, {
    method: 'POST',
    headers: { ...auth, 'content-type': contentType },
    body,
  });
}

test('init, chunks, status and complete store the reassembled payload', async () => {
  await withServer(async ({ baseUrl, auth, client }) => {
    const payload = Buffer.from('0123456789abcdef'); // 16 bytes
    const id = await initSession(baseUrl, auth, payload.length);

    let res = await putChunk(baseUrl, auth, id, 0, payload.subarray(0, 8), payload.length);
    assert.equal(res.status, 200);
    assert.equal((await res.json()).received_bytes, 8);

    res = await getStatus(baseUrl, auth, id);
    assert.equal(res.status, 200);
    assert.equal((await res.json()).received_bytes, 8);

    res = await putChunk(baseUrl, auth, id, 8, payload.subarray(8), payload.length);
    assert.equal(res.status, 200);
    assert.equal((await res.json()).received_bytes, 16);

    res = await complete(baseUrl, auth, id, completeFields(payload.length));
    assert.equal(res.status, 201);
    const { item } = await res.json();
    assert.equal(item.size_bytes, 16);
    assert.equal(client.uploadCalls.length, 1);
    assert.equal(client.uploadCalls[0].size, 16);

    // Completed sessions are gone: no double-complete, no stale status.
    res = await getStatus(baseUrl, auth, id);
    assert.equal(res.status, 404);
    res = await complete(baseUrl, auth, id, completeFields(payload.length));
    assert.equal(res.status, 404);
  });
});

test('re-sent and overlapping chunks are idempotent', async () => {
  await withServer(async ({ baseUrl, auth }) => {
    const payload = Buffer.from('0123456789');
    const id = await initSession(baseUrl, auth, payload.length);

    // First send, then the identical re-send (lost response simulation).
    let res = await putChunk(baseUrl, auth, id, 0, payload.subarray(0, 4), payload.length);
    assert.equal((await res.json()).received_bytes, 4);
    res = await putChunk(baseUrl, auth, id, 0, payload.subarray(0, 4), payload.length);
    assert.equal(res.status, 200);
    assert.equal((await res.json()).received_bytes, 4);

    // Overlapping resume: bytes 2..6 where 0..3 are spooled -> only 4..6 append.
    res = await putChunk(baseUrl, auth, id, 2, payload.subarray(2, 6), payload.length);
    assert.equal(res.status, 200);
    assert.equal((await res.json()).received_bytes, 6);

    res = await putChunk(baseUrl, auth, id, 6, payload.subarray(6), payload.length);
    assert.equal((await res.json()).received_bytes, 10);

    res = await complete(baseUrl, auth, id, completeFields(payload.length));
    assert.equal(res.status, 201);
  });
});

test('a chunk with a gap is rejected with 409 and the correct offset', async () => {
  await withServer(async ({ baseUrl, auth }) => {
    const id = await initSession(baseUrl, auth, 10);
    const res = await putChunk(baseUrl, auth, id, 5, Buffer.from('56789'), 10);
    assert.equal(res.status, 409);
    const status = await getStatus(baseUrl, auth, id);
    assert.equal((await status.json()).received_bytes, 0);
  });
});

test('complete before all bytes arrive is 409 and keeps the session', async () => {
  await withServer(async ({ baseUrl, auth }) => {
    const payload = Buffer.from('0123456789');
    const id = await initSession(baseUrl, auth, payload.length);
    await putChunk(baseUrl, auth, id, 0, payload.subarray(0, 4), payload.length);

    let res = await complete(baseUrl, auth, id, completeFields(payload.length));
    assert.equal(res.status, 409);

    // Session survives: finish the upload and complete for real.
    res = await putChunk(baseUrl, auth, id, 4, payload.subarray(4), payload.length);
    assert.equal(res.status, 200);
    res = await complete(baseUrl, auth, id, completeFields(payload.length));
    assert.equal(res.status, 201);
  });
});

test('content-range total must match the declared session size', async () => {
  await withServer(async ({ baseUrl, auth }) => {
    const id = await initSession(baseUrl, auth, 10);
    const res = await putChunk(baseUrl, auth, id, 0, Buffer.from('0123'), 99);
    assert.equal(res.status, 400);
  });
});

test('malformed content-range and unknown sessions are rejected', async () => {
  await withServer(async ({ baseUrl, auth }) => {
    const id = await initSession(baseUrl, auth, 4);
    const bad = await fetch(`${baseUrl}/uploads/sessions/${id}/chunks`, {
      method: 'PUT',
      headers: { ...auth, 'content-type': 'application/octet-stream', 'content-range': 'banana' },
      body: Buffer.from('0123'),
    });
    assert.equal(bad.status, 400);

    const missing = await getStatus(baseUrl, auth, 'no-such-session');
    assert.equal(missing.status, 404);
  });
});

test('abort deletes the spool and is idempotent', async () => {
  await withServer(async ({ baseUrl, auth }) => {
    const id = await initSession(baseUrl, auth, 4);
    await putChunk(baseUrl, auth, id, 0, Buffer.from('0123'), 4);

    let res = await fetch(`${baseUrl}/uploads/sessions/${id}`, { method: 'DELETE', headers: auth });
    assert.equal(res.status, 204);
    res = await getStatus(baseUrl, auth, id);
    assert.equal(res.status, 404);

    res = await fetch(`${baseUrl}/uploads/sessions/${id}`, { method: 'DELETE', headers: auth });
    assert.equal(res.status, 204);
  });
});

test('split part fields survive complete', async () => {
  await withServer(async ({ baseUrl, auth, store }) => {
    const payload = Buffer.from('partdata');
    const id = await initSession(baseUrl, auth, payload.length);
    await putChunk(baseUrl, auth, id, 0, payload, payload.length);

    const res = await complete(
      baseUrl,
      auth,
      id,
      completeFields(payload.length, { part_index: '1', total_parts: '3' }),
    );
    assert.equal(res.status, 201);
    const { item } = await res.json();
    assert.equal(item.part_index, 1);
    assert.equal(item.total_parts, 3);
    const stored = await store.getById(item.id);
    assert.equal(stored.part_index, 1);
  });
});

test('resumable routes require auth', async () => {
  await withServer(async ({ baseUrl }) => {
    const res = await fetch(`${baseUrl}/uploads/sessions`, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ size_bytes: 10 }),
    });
    assert.equal(res.status, 401);
  });
});

test('producer fingerprint round-trips through init and status', async () => {
  await withServer(async ({ baseUrl, auth }) => {
    // With a producer: echoed at init and on later status reads. This is
    // the value clients check before appending to a restored session, so
    // two different byte producers can never splice one spool.
    let res = await fetch(`${baseUrl}/uploads/sessions`, {
      method: 'POST',
      headers: { ...auth, 'content-type': 'application/json' },
      body: JSON.stringify({ size_bytes: 16, producer: 'v2:abc123:part-0' }),
    });
    assert.equal(res.status, 201);
    const withProducer = await res.json();
    assert.equal(withProducer.producer, 'v2:abc123:part-0');

    res = await getStatus(baseUrl, auth, withProducer.upload_id);
    assert.equal((await res.json()).producer, 'v2:abc123:part-0');

    // Without one (older clients): null, never a guessed string.
    res = await fetch(`${baseUrl}/uploads/sessions`, {
      method: 'POST',
      headers: { ...auth, 'content-type': 'application/json' },
      body: JSON.stringify({ size_bytes: 16 }),
    });
    const without = await res.json();
    assert.equal(without.producer, null);
    res = await getStatus(baseUrl, auth, without.upload_id);
    assert.equal((await res.json()).producer, null);

    // Garbage producers (whitespace / oversized / non-string) are dropped
    // to null rather than rejected: mixed-version fleets must keep working.
    for (const bad of ['has space', 'x'.repeat(200), 42]) {
      res = await fetch(`${baseUrl}/uploads/sessions`, {
        method: 'POST',
        headers: { ...auth, 'content-type': 'application/json' },
        body: JSON.stringify({ size_bytes: 16, producer: bad }),
      });
      assert.equal(res.status, 201);
      assert.equal((await res.json()).producer, null);
    }
  });
});
