/**
 * Encrypted index snapshots — `POST /backup-index`, `GET /latest-index`.
 *
 * The whole design rests on one property: the server must never be able to read
 * the index. The Android client encrypts its Room metadata (items, folders,
 * playlists, IVs, Telegram message ids) with the key derived from the user's
 * Master PIN before it reaches this route, so the blob that lands in Telegram is
 * opaque here.
 *
 * That makes restore a pure client-side operation: with the Master PIN the app
 * can rebuild its entire local index from Telegram alone, even if Postgres is
 * wiped. The server only stores and returns bytes — it holds no key, and cannot
 * help or hinder a restore.
 *
 * Storage layout, in `TG_CHANNEL_ID`:
 *
 *   caption  `#VAULT_INDEX_BACKUP|v1|<iso timestamp>|<sha256 of ciphertext>`
 *   file     `vault_index.enc` (application/octet-stream, forceDocument)
 *
 * The caption carries a hashtag so the channel stays searchable/legible, a
 * version for future format changes, a timestamp because message ids are not
 * monotonic across channels, and a digest so the client can detect a truncated
 * download before it tries to decrypt.
 *
 * "Latest" is the highest message id carrying a `#VAULT_INDEX_BACKUP` caption.
 * Searching the channel rather than keeping a pointer row in Postgres is
 * deliberate: the point of the feature is to survive losing the database, so the
 * index must not depend on a row in it.
 */
import { Router } from 'express';
import multer from 'multer';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { logger, errorContext } from '../lib/logger.js';
import { HttpError, badRequest, notFound } from '../lib/errors.js';

const log = logger.child({ mod: 'backup' });

/** Hashtag that marks a channel message as an index snapshot. */
export const BACKUP_TAG = '#VAULT_INDEX_BACKUP';

/** Current snapshot format. Bumped only when the client's JSON changes shape. */
export const BACKUP_VERSION = '1';

/** Snapshots are metadata only; anything larger is a mistake or an attack. */
export const MAX_BACKUP_BYTES = 8 * 1024 * 1024;

export const BACKUP_FILE_NAME = 'vault_index.enc';

/**
 * Parses a caption into its parts.
 *
 * @param {string} caption
 * @returns {{ version: string, createdAt: string, sha256: string } | null}
 */
export function parseBackupCaption(caption) {
  if (typeof caption !== 'string' || !caption.startsWith(BACKUP_TAG)) return null;
  const [, version, createdAt, sha256] = caption.split('|');
  return {
    version: version ?? '',
    createdAt: createdAt ?? '',
    sha256: sha256 ?? '',
  };
}

/** Builds the caption written when a snapshot is uploaded. */
export function buildBackupCaption({ createdAt, sha256 }) {
  return `${BACKUP_TAG}|${BACKUP_VERSION}|${createdAt}|${sha256}`;
}

export function createBackupRouter({ gateway, tempStorage, config }) {
  const router = Router();

  /**
   * The brief names the retrieval endpoint `GET /latest-index`, while upload
   * lives under `/backup-index`. Both spellings are served: the router is
   * mounted twice in app.js, once at each prefix, and this alias keeps the
   * documented `/latest-index` path working regardless of mount point.
   */
  router.get('/index', async (req, res, next) => {
    try {
      const latest = await findLatestBackup(gateway);
      if (!latest) {
        throw notFound('No index snapshot has been backed up yet', { code: 'NO_BACKUP' });
      }
      res.json({
        ok: true,
        backup: {
          message_id: latest.messageId,
          size_bytes: latest.size,
          version: latest.version,
          created_at: latest.createdAt,
          sha256: latest.sha256,
          channel_id: (await gateway.primaryChannel()).display,
        },
      });
    } catch (error) {
      next(error);
    }
  });

  /**
   * Uploads one encrypted snapshot.
   *
   * multipart/form-data:
   *   blob  (required) the client-encrypted JSON index
   *
   * The digest is computed here rather than trusted from the client, so a
   * corrupted spool shows up as a mismatch on restore instead of as a confusing
   * decryption failure.
   */
  // Disk storage, like /upload: a snapshot is small, but spooling keeps peak
  // RAM flat and gives the handler a real file to hash and re-read.
  const uploader = multer({
    storage: multer.diskStorage({
      destination(req, file, cb) {
        tempStorage
          .makeRequestDir()
          .then((dir) => {
            req.uploadDir = dir;
            cb(null, dir);
          })
          .catch((error) => cb(error));
      },
      filename(req, file, cb) {
        cb(null, `backup-${Date.now()}${path.extname(file.originalname || '').slice(0, 12)}`);
      },
    }),
    limits: { fileSize: MAX_BACKUP_BYTES, files: 1, fields: 8, parts: 12 },
    fileFilter(req, file, cb) {
      if (file.fieldname === 'blob') return cb(null, true);
      cb(badRequest(`Unexpected file field "${file.fieldname}"`, { field: file.fieldname }));
    },
  }).fields([{ name: 'blob', maxCount: 1 }]);

  const acceptBlob = (req, res, next) => {
    uploader(req, res, (error) => {
      if (error) {
        if (req.uploadDir) {
          tempStorage
            .cleanup([])
            .then(() => tempStorage.removeDir(req.uploadDir))
            .catch(() => {})
            .finally(() => next(error));
          return;
        }
        next(error);
        return;
      }
      next();
    });
  };

  router.post('/', acceptBlob, async (req, res, next) => {
    const files = req.files?.blob?.map((file) => file.path) ?? [];
    const releaseFiles = async () => {
      await tempStorage.cleanup(files);
      if (req.uploadDir) await tempStorage.removeDir(req.uploadDir);
    };

    try {
      const blob = req.files?.blob?.[0];
      if (!blob) {
        throw badRequest('A `blob` field is required (the encrypted index)', { field: 'blob' });
      }
      if (blob.size === 0) {
        throw badRequest('The index blob is empty', { field: 'blob' });
      }
      if (blob.size > MAX_BACKUP_BYTES) {
        throw new HttpError(
          413,
          `The index blob must be under ${Math.round(MAX_BACKUP_BYTES / 1024 / 1024)} MB`,
          { field: 'blob' },
        );
      }

      // Hash the spooled file. The client may send its own digest; ours is the
      // one recorded, because ours is derived from the bytes actually stored.
      const sha256 = await hashFile(blob.path);
      const createdAt = new Date().toISOString();

      const uploaded = await gateway.uploadDocument({
        path: blob.path,
        fileName: BACKUP_FILE_NAME,
        size: blob.size,
        mimeType: 'application/octet-stream',
        caption: buildBackupCaption({ createdAt, sha256 }),
        // Always the primary channel: the index has to be findable when every
        // other setting is gone, so it must not depend on category routing.
        channelRef: await gateway.primaryChannel(),
      });

      log.info('index snapshot stored', {
        messageId: uploaded.messageId,
        bytes: blob.size,
        sha256: sha256.slice(0, 16),
      });

      // Free ephemeral disk before the client drains the response.
      await releaseFiles();

      res.status(201).json({
        ok: true,
        backup: {
          message_id: uploaded.messageId,
          size_bytes: blob.size,
          sha256,
          version: BACKUP_VERSION,
          created_at: createdAt,
          channel_id: (await gateway.primaryChannel()).display,
        },
      });
    } catch (error) {
      if (!(error instanceof HttpError)) log.error('index backup failed', errorContext(error));
      await releaseFiles();
      next(error);
    }
  });

  /**
   * Metadata about the newest snapshot, without downloading it.
   *
   * The client calls this first to decide whether a restore is worth starting.
   */
  router.get('/latest', async (req, res, next) => {
    try {
      const latest = await findLatestBackup(gateway);
      if (!latest) {
        throw notFound('No index snapshot has been backed up yet', { code: 'NO_BACKUP' });
      }
      res.json({
        ok: true,
        backup: {
          message_id: latest.messageId,
          size_bytes: latest.size,
          version: latest.version,
          created_at: latest.createdAt,
          sha256: latest.sha256,
          channel_id: (await gateway.primaryChannel()).display,
        },
      });
    } catch (error) {
      next(error);
    }
  });

  /**
   * Streams the newest snapshot back.
   *
   * Sent as an octet-stream attachment rather than JSON: the payload is
   * ciphertext, and the client wants the exact bytes it will hand to AES-GCM.
   * GCM is authenticated, so tampering fails the tag check on the phone.
   */
  router.get('/latest/blob', async (req, res, next) => {
    try {
      const latest = await findLatestBackup(gateway);
      if (!latest) {
        throw notFound('No index snapshot has been backed up yet', { code: 'NO_BACKUP' });
      }

      res.set('Content-Type', 'application/octet-stream');
      res.set('Content-Length', String(latest.size));
      res.set('Content-Disposition', `attachment; filename="${BACKUP_FILE_NAME}"`);
      res.set('X-Vault-Backup-Sha256', latest.sha256);
      res.set('X-Vault-Backup-Created-At', latest.createdAt);
      res.set('Cache-Control', 'no-store');

      // Small enough to stream through without Range support: snapshots are
      // metadata, capped at MAX_BACKUP_BYTES. `iterRange` resolves the document
      // handle (and a fresh file reference) itself when given a message id.
      const chunks = await gateway.iterRange(latest.messageId, 0, latest.size, {
        channelRef: await gateway.primaryChannel(),
      });
      for await (const chunk of chunks) {
        if (!res.write(chunk)) {
          await new Promise((resolve) => res.once('drain', resolve));
        }
      }
      res.end();
    } catch (error) {
      if (res.headersSent) {
        // Mid-stream failure: the length header is already out, so the only
        // honest signal left is to destroy the socket.
        res.destroy(error);
        return;
      }
      next(error);
    }
  });

  return router;
}

/** SHA-256 of a file on disk, streamed so a large blob is never buffered. */
async function hashFile(filePath) {
  const { createReadStream } = await import('node:fs');
  const hash = createHash('sha256');
  await new Promise((resolve, reject) => {
    createReadStream(filePath)
      .on('data', (chunk) => hash.update(chunk))
      .on('end', resolve)
      .on('error', reject);
  });
  return hash.digest('hex');
}

/**
 * Finds the newest `#VAULT_INDEX_BACKUP` message in the primary channel.
 *
 * Scans a bounded window backwards from the head of the channel. A channel is
 * append-only for this purpose and snapshots are taken at most weekly, so the
 * newest one is always within the first page or two; the bound exists only so a
 * channel that was never used for backups cannot cost an unbounded scan.
 *
 * @returns {Promise<{ messageId: number, size: number, version: string, createdAt: string, sha256: string } | null>}
 */
async function findLatestBackup(gateway, { limit = 200 } = {}) {
  const messages = await gateway.recentMessages(limit);
  let best = null;

  for (const message of messages) {
    if (!message?.message) continue;
    const parsed = parseBackupCaption(message.message);
    if (!parsed) continue;
    const document = message.document ?? message.media?.document;
    if (!document) continue;

    const candidate = {
      messageId: message.id,
      size: Number(document.size),
      version: parsed.version,
      createdAt: parsed.createdAt,
      sha256: parsed.sha256,
    };
    // Message ids are monotonic within a chat, so the highest one is newest.
    if (!best || candidate.messageId > best.messageId) best = candidate;
  }

  return best;
}
