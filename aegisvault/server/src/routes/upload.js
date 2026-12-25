/**
 * POST /upload
 *
 * multipart/form-data:
 *   file            (required) encrypted payload, written straight to disk
 *   thumbnail       (optional) encrypted, < 25 KB thumbnail blob
 *   encrypted_name  (required) opaque AES-GCM ciphertext of the real filename
 *   category        (required) PHOTOS|VIDEOS|MUSIC|DOCS|APKS|AUDIO|OTHER
 *   folder_id       (optional) virtual folder id
 *   tags            (optional) JSON array or comma separated list
 *   mime_type       (required) original plaintext mime type
 *   size_bytes      (required) ciphertext length; must equal the file size
 *   iv_hex          (required) 16 byte AES-CTR IV, 32 hex chars
 *   thumb_iv_hex    (optional) 12 byte AES-GCM IV, 24 hex chars
 */
import { Router } from 'express';
import multer from 'multer';
import path from 'node:path';
import os from 'node:os';
import { logger, errorContext } from '../lib/logger.js';
import { HttpError } from '../lib/errors.js';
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

const log = logger.child({ mod: 'upload' });

const THUMB_LIMIT_BYTES = 256 * 1024; // hard cap; clients generate < 25 KB

export function createUploadRouter({ uploadService, config, tempStorage }) {
  const storage = multer.diskStorage({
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
      const safe = path.basename(file.originalname || 'blob').replace(/[^\w.-]+/g, '_');
      cb(null, `${file.fieldname}-${Date.now()}-${safe}`.slice(0, 180));
    },
  });

  const uploader = multer({
    storage,
    limits: {
      fileSize: config.limits.maxUploadBytes,
      files: 2,
      fields: 32,
      fieldSize: 64 * 1024,
      // Render buffers proxy bodies; keep the number of parts tiny.
      parts: 40,
    },
    fileFilter(req, file, cb) {
      if (file.fieldname === 'file' || file.fieldname === 'thumbnail') return cb(null, true);
      cb(new HttpError(400, `Unexpected file field "${file.fieldname}"`, { field: file.fieldname }));
    },
  }).fields([
    { name: 'file', maxCount: 1 },
    { name: 'thumbnail', maxCount: 1 },
  ]);

  const router = Router();

  router.post('/', (req, res, next) => {
    uploader(req, res, (error) => {
      if (error) {
        // multer has already written a partial file; drop the whole dir.
        if (req.uploadDir) {
          tempStorage
            .cleanup([req.uploadDir])
            .catch(() => {})
            .finally(() => next(error));
        } else {
          next(error);
        }
        return;
      }
      next();
    });
  }, async (req, res, next) => {
    const files = [];
    if (req.files?.file?.[0]) files.push(req.files.file[0].path);
    if (req.files?.thumbnail?.[0]) files.push(req.files.thumbnail[0].path);

    const releaseTempFiles = async () => {
      await tempStorage.cleanup(files);
      if (req.uploadDir) await tempStorage.removeDir(req.uploadDir);
    };

    try {
      const file = req.files?.file?.[0];
      const thumb = req.files?.thumbnail?.[0];

      if (!file) {
        throw new HttpError(400, 'A `file` field is required (multipart/form-data)', {
          field: 'file',
        });
      }
      if (thumb && thumb.size > THUMB_LIMIT_BYTES) {
        throw new HttpError(413, 'Thumbnail must be smaller than 256 KB', { field: 'thumbnail' });
      }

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
          required: Boolean(thumb),
        }),
        part_index: partIndex,
        total_parts: totalParts,
        content_sha256: normaliseContentSha256(req.body.content_sha256),
      };

      const item = await uploadService.processUpload({ file, thumb, fields });
      log.info('upload accepted', { id: item.id, bytes: item.size_bytes });

      // Free the ephemeral disk *before* answering: on Render the 1-2 GB of
      // spooled ciphertext must not linger while the client drains the JSON.
      await releaseTempFiles();
      res.status(201).json({ item });
    } catch (error) {
      if (!(error instanceof HttpError)) log.error('upload failed', errorContext(error));
      await releaseTempFiles();
      next(error);
    }
  });

  return router;
}
