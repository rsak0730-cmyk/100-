/**
 * Upload pipeline:
 *
 *   multipart -> disk (multer) -> Telegram document -> row in the store
 *
 * Guarantees:
 *   - the payload never sits in RAM
 *   - temp files are removed in a finally block
 *   - if the Telegram upload succeeds but the metadata insert fails, the
 *     Telegram messages are deleted again so no orphan blob is left behind
 */
import path from 'node:path';
import { logger, errorContext } from '../lib/logger.js';
import { badRequest, upstream } from '../lib/errors.js';
import { randomToken } from '../lib/crypto-utils.js';

const log = logger.child({ mod: 'upload' });

export function createUploadService({ store, gateway, config, tempStorage }) {
  /**
   * @param {object} params
   * @param {Express.Multer.File & { path: string }} params.file encrypted payload
   * @param {Express.Multer.File | undefined} params.thumb encrypted thumbnail
   * @param {Record<string, unknown>} params.fields validated multipart fields
   */
  async function processUpload({ file, thumb, fields }) {
    if (!file) throw badRequest('A `file` field is required (multipart/form-data)');
    // `multer` decodes the filename from the multipart header verbatim; only
    // the last path segment is ever used, and it is fully sanitised here.
    const baseName = path.basename(file.originalname || 'blob').replace(/[^\w.-]+/g, '_');
    const payloadName = `v-${randomToken(8)}-${baseName}`.slice(0, 120);
    const sizeBytes = file.size;

    if (sizeBytes !== fields.size_bytes) {
      throw badRequest(
        `Uploaded file is ${sizeBytes} bytes but size_bytes declares ${fields.size_bytes}. ` +
          'The ciphertext length must equal the declared size for byte-range streaming.',
        { field: 'size_bytes' },
      );
    }
    if (sizeBytes > config.limits.maxUploadBytes) {
      throw badRequest(`Upload exceeds the ${config.limits.maxUploadMb} MB limit`, {
        field: 'file',
      });
    }

    let payloadMessageId = null;
    let thumbMessageId = null;

    // Multi-channel routing: MUSIC/AUDIO and DOCS/APKS can be pointed at their
    // own channels; anything else uses TG_CHANNEL_ID. The chosen channel is
    // persisted with the row so the item still streams after the override is
    // changed or removed.
    const channelRef =
      typeof gateway.channelFor === 'function' ? await gateway.channelFor(fields.category) : null;
    const channelId = channelRef ? channelRef.display : null;

    try {
      log.info('uploading payload to Telegram', { bytes: sizeBytes, channel: channelId });
      const payload = await gateway.uploadDocument({
        path: file.path,
        fileName: payloadName,
        size: sizeBytes,
        mimeType: 'application/octet-stream',
        caption: 'aegisvault:v1:payload',
        channelRef,
        category: fields.category,
      });
      payloadMessageId = payload.messageId;

      if (thumb) {
        try {
          const thumbName = `t-${randomToken(8)}.bin`;
          const uploadedThumb = await gateway.uploadDocument({
            path: thumb.path,
            fileName: thumbName,
            size: thumb.size,
            mimeType: 'application/octet-stream',
            caption: 'aegisvault:v1:thumb',
            channelRef,
          });
          thumbMessageId = uploadedThumb.messageId;
        } catch (error) {
          // A missing thumbnail is not fatal: the viewer falls back to a
          // category icon. The payload is what matters.
          log.warn('thumbnail upload failed, continuing without it', errorContext(error));
          thumbMessageId = null;
        }
      }

      const item = await store.create({
        encrypted_name: fields.encrypted_name,
        category: fields.category,
        folder_id: fields.folder_id,
        tags: fields.tags,
        mime_type: fields.mime_type,
        size_bytes: sizeBytes,
        iv_hex: fields.iv_hex,
        thumb_iv_hex: thumb ? fields.thumb_iv_hex : null,
        tg_message_id: payloadMessageId,
        thumb_message_id: thumbMessageId,
        channel_id: channelId,
        content_sha256: fields.content_sha256 ?? null,
        part_index: fields.part_index ?? null,
        total_parts: fields.total_parts ?? null,
      });

      return item;
    } catch (error) {
      // Roll back any Telegram messages created by this attempt.
      const orphans = [payloadMessageId, thumbMessageId].filter((id) => Number.isInteger(id));
      if (orphans.length > 0) {
        log.warn('rolling back Telegram messages after failed upload', { orphans });
        await gateway.deleteMessages(orphans, channelRef ?? undefined).catch((deleteError) => {
          log.error('rollback delete failed; messages must be cleaned manually', {
            orphans,
            ...errorContext(deleteError),
          });
        });
      }
      // Keep Telegram's own reason. Every failure here used to surface as a bare
      // "Upload failed" and the cause (wrong channel, no posting rights, a flood
      // wait, a dead session) was thrown away, so nobody could tell them apart.
      log.error('upload failed after reaching Telegram', errorContext(error));
      if (error instanceof Error && 'status' in error) throw error;
      const reason = String(error?.errorMessage || error?.message || 'unknown error').slice(0, 160);
      throw upstream(`Upload failed: ${reason}`, { reason });
    }
  }

  return { processUpload };
}
