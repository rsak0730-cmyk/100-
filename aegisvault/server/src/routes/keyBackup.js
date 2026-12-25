/**
 * Encrypted master-key backup — `POST /key-backup`, `GET /key-backup/latest`.
 *
 * Why this exists: the vault's master key is wrapped locally under a
 * PIN-derived key in Android Keystore-backed storage. Uninstalling the app
 * destroys that storage, and a reinstall would mint a fresh key — leaving
 * every previously uploaded (encrypted) file permanently undecryptable.
 *
 * This route parks a *separately wrapped* copy of the master key in the
 * primary Telegram channel so a reinstall can recover the ORIGINAL key:
 *
 *   blob = UTF-8 JSON envelope (client-built), containing only:
 *     - AES-256-GCM wraps of the master key under:
 *         · an Argon2id key derived from the vault password, and/or
 *         · a key derived from a high-entropy recovery key
 *     - non-secret KDF parameters, a key fingerprint (`key_id`), timestamps
 *
 * The server stores those bytes unexamined, exactly like /backup-index:
 * no password, recovery key, or master key (plain or wrapped under anything
 * the server could derive) ever reaches this route. The wraps are bound to
 * their purpose by GCM AAD on the client, so a ciphertext lifted from a file
 * payload cannot be replayed as a key backup or vice versa.
 *
 * Storage layout, in `TG_CHANNEL_ID` (always the primary channel — restore
 * must work when every other setting, including channel routing, is gone):
 *
 *   caption  `#VAULT_KEY_BACKUP|v1|<iso timestamp>|<sha256 of blob>`
 *   file     `vault_key_backup.enc` (application/octet-stream, forceDocument)
 *
 * "Latest" is the highest message id carrying the tag, found by scanning the
 * channel — deliberately independent of Postgres, for the same reason the
 * index backup is: the database may be the thing that was lost.
 */
import { Router } from 'express';
import multer from 'multer';
import path from 'node:path';
import { createHash } from 'node:crypto';
import { logger, errorContext } from '../lib/logger.js';
import { HttpError, badRequest, notFound } from '../lib/errors.js';

const log = logger.child({ mod: 'key-backup' });

/** Hashtag that marks a channel message as a master-key backup. */
export const KEY_BACKUP_TAG = '#VAULT_KEY_BACKUP';

/** Current envelope format. Bumped only when the client's JSON changes shape. */
export const KEY_BACKUP_VERSION = '1';

export const KEY_BACKUP_FILE_NAME = 'vault_key_backup.enc';

/**
 * Envelopes are a few hundred bytes of JSON. The cap is generous headroom for
 * future fields, and exists so a mistaken giant upload (or an attack) cannot
 * fill the channel.
 */
export const MAX_KEY_BACKUP_BYTES = 64 * 1024;

/**
 * Parses a caption into its parts.
 *
 * @param {string} caption
 * @returns {{ version: string, createdAt: string, sha256: string } | null}
 */
export function parseKeyBackupCaption(caption) {
  if (typeof caption !== 'string' || !caption.startsWith(KEY_BACKUP_TAG)) return null;
  const [, version, createdAt, sha256] = caption.split('|');
  return {
    version: version ?? '',
    createdAt: createdAt ?? '',
    sha256: sha256 ?? '',
  };
}

/** Builds the caption written when a key backup is uploaded. */
export function buildKeyBackupCaption({ createdAt, sha256 }) {
  return `${KEY_BACKUP_TAG}|${KEY_BACKUP_VERSION}|${createdAt}|${sha256}`;
}

export function createKeyBackupRouter({ gateway, tempStorage, config }) {
  const router = Router();

  /**
   * Uploads one encrypted master-key envelope.
   *
   * multipart/form-data:
   *   blob  (required) the client-encrypted JSON envelope
   *
   * The digest is computed here rather than trusted from the client, so a
   * corrupted spool shows up as a mismatch on restore instead of as a
   * confusing decryption failure.
   */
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
        cb(null, `keybackup-${Date.now()}${path.extname(file.originalname || '').slice(0, 12)}`);
      },
    }),
    limits: { fileSize: MAX_KEY_BACKUP_BYTES, files: 1, fields: 8, parts: 12 },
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
        throw badRequest('A `blob` field is required (the encrypted master-key backup)', { field: 'blob' });
      }
      if (blob.size === 0) {
        throw badRequest('The key backup blob is empty', { field: 'blob' });
      }
      if (blob.size > MAX_KEY_BACKUP_BYTES) {
        throw new HttpError(
          413,
          `The key backup must be under ${Math.round(MAX_KEY_BACKUP_BYTES / 1024)} KB`,
          { field: 'blob' },
        );
      }

      const sha256 = await hashFile(blob.path);
      const createdAt = new Date().toISOString();

      const uploaded = await gateway.uploadDocument({
        path: blob.path,
        fileName: KEY_BACKUP_FILE_NAME,
        size: blob.size,
        mimeType: 'application/octet-stream',
        caption: buildKeyBackupCaption({ createdAt, sha256 }),
        // Always the primary channel: restore must work when every other
        // setting is gone, so it must not depend on category routing.
        channelRef: await gateway.primaryChannel(),
      });

      log.info('master-key backup stored', {
        messageId: uploaded.messageId,
        bytes: blob.size,
        sha256: sha256.slice(0, 16),
      });

      await releaseFiles();

      res.status(201).json({
        ok: true,
        key_backup: {
          message_id: uploaded.messageId,
          size_bytes: blob.size,
          sha256,
          version: KEY_BACKUP_VERSION,
          created_at: createdAt,
          channel_id: (await gateway.primaryChannel()).display,
        },
      });
    } catch (error) {
      if (!(error instanceof HttpError)) log.error('key backup failed', errorContext(error));
      await releaseFiles();
      next(error);
    }
  });

  /**
   * Metadata about the newest key backup, without downloading it. The client
   * calls this to learn whether a restore is possible after a reinstall.
   */
  router.get('/latest', async (req, res, next) => {
    try {
      const latest = await findLatestKeyBackup(gateway);
      if (!latest) {
        throw notFound('No master-key backup has been stored yet', { code: 'NO_KEY_BACKUP' });
      }
      res.json({
        ok: true,
        key_backup: {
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
   * Streams the newest envelope back as an attachment. The payload is
   * client-encrypted JSON; GCM authentication (client-side) is what detects
   * tampering, and the caption digest detects truncation before that.
   */
  router.get('/latest/blob', async (req, res, next) => {
    try {
      const latest = await findLatestKeyBackup(gateway);
      if (!latest) {
        throw notFound('No master-key backup has been stored yet', { code: 'NO_KEY_BACKUP' });
      }

      res.set('Content-Type', 'application/octet-stream');
      res.set('Content-Length', String(latest.size));
      res.set('Content-Disposition', `attachment; filename="${KEY_BACKUP_FILE_NAME}"`);
      res.set('X-Vault-Key-Backup-Sha256', latest.sha256);
      res.set('X-Vault-Key-Backup-Created-At', latest.createdAt);
      res.set('Cache-Control', 'no-store');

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
        res.destroy(error);
        return;
      }
      next(error);
    }
  });

  return router;
}

/** SHA-256 of a file on disk, streamed so the blob is never buffered whole. */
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
 * Finds the newest `#VAULT_KEY_BACKUP` message in the primary channel by
 * scanning a bounded recent window, mirroring the index-backup lookup.
 *
 * @returns {Promise<{ messageId: number, size: number, version: string, createdAt: string, sha256: string } | null>}
 */
async function findLatestKeyBackup(gateway, { limit = 200 } = {}) {
  const messages = await gateway.recentMessages(limit);
  let best = null;

  for (const message of messages) {
    if (!message?.message) continue;
    const parsed = parseKeyBackupCaption(message.message);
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
    if (!best || candidate.messageId > best.messageId) best = candidate;
  }

  return best;
}
