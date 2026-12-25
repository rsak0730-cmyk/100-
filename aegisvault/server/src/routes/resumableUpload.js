/**
 * Resumable chunked uploads.
 *
 *   POST   /uploads/sessions                 { size_bytes } -> { upload_id, received_bytes, size_bytes }
 *   GET    /uploads/sessions/:id             -> { upload_id, received_bytes, size_bytes }
 *   PUT    /uploads/sessions/:id/chunks      Content-Range: bytes <start>-<end>/<total>, raw octet-stream
 *   POST   /uploads/sessions/:id/complete    multipart fields (+ optional thumbnail), like POST /upload minus `file`
 *   DELETE /uploads/sessions/:id             abort + drop the spool
 *
 * Why: a single-shot POST /upload loses everything on a dropped connection —
 * a 1.9 GB part restarts from byte zero. Here the ciphertext spools on the
 * bridge disk chunk by chunk; the client asks GET for the server's byte
 * count after any failure and resumes exactly there. Chunks are addressed by
 * absolute offset, so a re-sent chunk whose bytes are already spooled is
 * accepted idempotently (only the missing suffix is appended) — a response
 * lost in flight costs one status poll, not a re-upload.
 *
 * The spool lives in the shared temp root as `session-<id>/payload.bin` with
 * a tiny `meta.json` ({ size_bytes }). Every chunk touches the directory,
 * which is what keeps the temp sweeper (mtime-based TTL) from reclaiming a
 * live session; an abandoned session is reclaimed by that same sweeper once
 * it has been idle past the TTL, and the client treats the resulting 404 as
 * "start a new session". Sessions therefore survive client restarts and
 * connection drops, but not idle expiry or a bridge restart (ephemeral disk)
 * — both degrade to a fresh session, never to silent corruption: complete
 * refuses unless the spooled length equals the declared size exactly.
 *
 * Session ids and offsets are not secrets (the payload is ciphertext), but
 * every route sits behind the same bearer auth as /upload.
 */
import { Router } from 'express';
import multer from 'multer';
import fs from 'node:fs/promises';
import path from 'node:path';
import express from 'express';
import { logger } from '../lib/logger.js';
import { HttpError, badRequest, notFound } from '../lib/errors.js';
import { randomToken } from '../lib/crypto-utils.js';
import {
  normaliseCategory,
  normaliseContentSha256,
  normalisePartIndex,
  normaliseTotalParts,
  normaliseEncryptedName,
  normaliseFolderId,
  normaliseIvHex,
  normaliseMimeType,
  normaliseSizeBytes,
  normaliseTags,
} from '../lib/validation.js';

const log = logger.child({ mod: 'resumable-upload' });

/** Hard cap per chunk request; the Android client sends 4 MiB chunks. */
const MAX_CHUNK_BYTES = 16 * 1024 * 1024;
const THUMB_LIMIT_BYTES = 256 * 1024; // mirrors routes/upload.js
const SESSION_ID_RE = /^[A-Za-z0-9_-]{8,128}$/;
const CONTENT_RANGE_RE = /^bytes (\d+)-(\d+)\/(\d+)$/;

export function createResumableUploadRouter({ uploadService, config, tempStorage }) {
  // Per-session promise-chain mutex: chunks for one session are applied in
  // arrival order even if a client pipelines them. Different sessions are
  // unaffected (the reference client sends sequentially anyway).
  const locks = new Map();
  function withSessionLock(id, fn) {
    const previous = locks.get(id) ?? Promise.resolve();
    const run = previous.then(fn, fn);
    locks.set(
      id,
      run.catch(() => {}),
    );
    return run;
  }

  const sessionDir = (id) => path.join(tempStorage.root, `session-${id}`);
  const spoolPath = (dir) => path.join(dir, 'payload.bin');
  const metaPath = (dir) => path.join(dir, 'meta.json');

  async function readMeta(dir) {
    try {
      const raw = await fs.readFile(metaPath(dir), 'utf8');
      const meta = JSON.parse(raw);
      if (!Number.isSafeInteger(meta.size_bytes) || meta.size_bytes < 0) return null;
      return meta;
    } catch {
      return null;
    }
  }

  async function spoolSize(dir) {
    try {
      const stat = await fs.stat(spoolPath(dir));
      return stat.size;
    } catch {
      return 0;
    }
  }

  async function touch(dir) {
    // The temp sweeper reclaims dirs idle past its TTL; every chunk keeps
    // the session's mtime fresh so a live (if slow) upload is never swept.
    const now = new Date();
    await fs.utimes(dir, now, now).catch(() => {});
  }

  async function requireSession(id) {
    if (!SESSION_ID_RE.test(id ?? '')) throw notFound('Upload session not found');
    const dir = sessionDir(id);
    const meta = await readMeta(dir);
    if (!meta) throw notFound('Upload session not found');
    return { dir, meta };
  }

  // Complete accepts the same text fields as POST /upload plus an optional
  // thumbnail file; the payload itself is already spooled server-side.
  const completeUploader = multer({
    storage: multer.memoryStorage(),
    limits: {
      fileSize: THUMB_LIMIT_BYTES,
      files: 1,
      fields: 32,
      fieldSize: 64 * 1024,
      parts: 40,
    },
    fileFilter(req, file, cb) {
      if (file.fieldname === 'thumbnail') return cb(null, true);
      cb(new HttpError(400, `Unexpected file field "${file.fieldname}"`, { field: file.fieldname }));
    },
  }).fields([{ name: 'thumbnail', maxCount: 1 }]);

  const router = Router();

  router.post('/sessions', async (req, res, next) => {
    try {
      const sizeBytes = normaliseSizeBytes(req.body?.size_bytes);
      if (sizeBytes <= 0) {
        throw badRequest('size_bytes must be positive', { field: 'size_bytes' });
      }
      if (sizeBytes > config.limits.maxUploadBytes) {
        throw badRequest(`Upload exceeds the ${config.limits.maxUploadMb} MB limit`, {
          field: 'size_bytes',
        });
      }
      // Producer fingerprint: an opaque client-computed tag identifying the
      // exact byte producer (format + per-file nonce + part) that will fill
      // this spool. Clients compare it before appending to a restored
      // session, so bytes from two different producers (e.g. an app update
      // mid-upload, or a restarted attempt with a fresh nonce) can never be
      // spliced into one payload. Optional and lenient: older clients send
      // nothing and get `producer: null` back, which newer clients treat as
      // "not resumable" and restart cleanly.
      const rawProducer = req.body?.producer;
      const producer =
        typeof rawProducer === 'string' && rawProducer.length > 0 &&
        rawProducer.length <= 128 && !/\s/.test(rawProducer)
          ? rawProducer
          : null;
      const id = randomToken(12);
      const dir = sessionDir(id);
      await fs.mkdir(dir, { recursive: true });
      await fs.writeFile(
        metaPath(dir),
        JSON.stringify({ size_bytes: sizeBytes, created_at: Date.now(), producer }),
      );
      await fs.writeFile(spoolPath(dir), Buffer.alloc(0), { flag: 'wx' });
      await touch(dir);
      res.status(201).json({
        upload_id: id, received_bytes: 0, size_bytes: sizeBytes, producer,
      });
    } catch (error) {
      next(error);
    }
  });

  router.get('/sessions/:id', async (req, res, next) => {
    try {
      const { dir, meta } = await requireSession(req.params.id);
      res.json({
        upload_id: req.params.id,
        received_bytes: await spoolSize(dir),
        size_bytes: meta.size_bytes,
        producer: typeof meta.producer === 'string' ? meta.producer : null,
      });
    } catch (error) {
      next(error);
    }
  });

  router.put(
    '/sessions/:id/chunks',
    express.raw({ type: 'application/octet-stream', limit: MAX_CHUNK_BYTES }),
    async (req, res, next) => {
      try {
        const { id } = req.params;
        const match = CONTENT_RANGE_RE.exec(req.get('content-range') ?? '');
        if (!match) {
          throw badRequest('Content-Range must look like "bytes <start>-<end>/<total>"', {
            field: 'content-range',
          });
        }
        const start = Number(match[1]);
        const end = Number(match[2]);
        const total = Number(match[3]);
        if (!Buffer.isBuffer(req.body)) {
          throw badRequest('Chunk body must be application/octet-stream', { field: 'body' });
        }
        if (end < start || end - start + 1 !== req.body.length) {
          throw badRequest('Content-Range does not match the chunk length', {
            field: 'content-range',
          });
        }
        const { dir, meta } = await requireSession(id);
        if (total !== meta.size_bytes) {
          throw badRequest(`Chunk total ${total} does not match the declared size ${meta.size_bytes}`, {
            field: 'content-range',
          });
        }
        if (end >= meta.size_bytes) {
          throw badRequest('Chunk extends past the declared size', { field: 'content-range' });
        }

        const result = await withSessionLock(id, async () => {
          const received = await spoolSize(dir);
          if (start > received) {
            throw new HttpError(409, `Chunk starts at ${start} but only ${received} bytes are spooled`, {
              code: 'OFFSET_MISMATCH',
            });
          }
          // start <= received: a re-send (or an overlapping resume). Append
          // only the bytes the spool does not have yet — idempotent.
          const suffix = start < received ? req.body.subarray(received - start) : req.body;
          if (suffix.length > 0) await fs.appendFile(spoolPath(dir), suffix);
          await touch(dir);
          return {
            upload_id: id,
            received_bytes: await spoolSize(dir),
            size_bytes: meta.size_bytes,
          };
        });
        res.json(result);
      } catch (error) {
        next(error);
      }
    },
  );

  router.post('/sessions/:id/complete', (req, res, next) => {
    completeUploader(req, res, (error) => (error ? next(error) : next()));
  }, async (req, res, next) => {
    const { id } = req.params;
    let dir;
    try {
      ({ dir } = await requireSession(id));
      const meta = await readMeta(dir);
      const received = await spoolSize(dir);

      const thumbFile = req.files?.thumbnail?.[0];
      const thumb = thumbFile
        ? {
            path: await writeThumbSpool(dir, thumbFile),
            size: thumbFile.size,
            originalname: 'thumb.bin',
          }
        : undefined;

      const partIndex = normalisePartIndex(req.body.part_index);
      const totalParts = normaliseTotalParts(req.body.total_parts);
      if ((partIndex === null) !== (totalParts === null)) {
        throw new HttpError(400, 'part_index and total_parts must be sent together', {
          field: 'part_index',
        });
      }
      if (partIndex !== null && partIndex >= totalParts) {
        throw new HttpError(400, 'part_index must be less than total_parts', {
          field: 'part_index',
        });
      }

      const fields = {
        encrypted_name: normaliseEncryptedName(req.body.encrypted_name),
        category: normaliseCategory(req.body.category),
        folder_id: normaliseFolderId(req.body.folder_id),
        tags: normaliseTags(req.body.tags),
        mime_type: normaliseMimeType(req.body.mime_type),
        size_bytes: normaliseSizeBytes(req.body.size_bytes),
        iv_hex: normaliseIvHex(req.body.iv_hex, 'iv_hex', { bytes: 16 }),
        thumb_iv_hex: normaliseIvHex(req.body.thumb_iv_hex, 'thumb_iv_hex', {
          bytes: 12,
          required: Boolean(thumbFile),
        }),
        part_index: partIndex,
        total_parts: totalParts,
        content_sha256: normaliseContentSha256(req.body.content_sha256),
      };

      if (fields.size_bytes !== meta.size_bytes) {
        throw badRequest('size_bytes does not match the session size', { field: 'size_bytes' });
      }
      if (received !== fields.size_bytes) {
        // Session kept: the client can send the missing chunks and complete again.
        throw new HttpError(409, `Only ${received} of ${fields.size_bytes} bytes are spooled`, {
          code: 'INCOMPLETE',
        });
      }

      const item = await uploadService.processUpload({
        file: { path: spoolPath(dir), size: received, originalname: 'payload.bin' },
        thumb,
        fields,
      });
      log.info('resumable upload completed', { id, bytes: received });
      await tempStorage.removeDir(dir);
      locks.delete(id);
      res.status(201).json({ item });
    } catch (error) {
      if (!(error instanceof HttpError)) log.error('resumable complete failed', { id, error: String(error) });
      next(error);
    }
  });

  router.delete('/sessions/:id', async (req, res, next) => {
    try {
      const { id } = req.params;
      if (SESSION_ID_RE.test(id ?? '')) {
        await withSessionLock(id, async () => {
          await tempStorage.removeDir(sessionDir(id));
        });
        locks.delete(id);
      }
      res.status(204).end();
    } catch (error) {
      next(error);
    }
  });

  async function writeThumbSpool(dir, thumbFile) {
    // processUpload reads the thumbnail from disk like the payload; the
    // multipart thumbnail arrives in memory (<=256 KB), so land it beside
    // the payload spool (and inside the session dir the sweeper owns).
    const thumbPath = path.join(dir, `thumb-${Date.now()}.bin`);
    await fs.writeFile(thumbPath, thumbFile.buffer);
    return thumbPath;
  }

  return router;
}
