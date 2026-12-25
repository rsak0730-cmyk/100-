/**
 * Request validation helpers. Every failure produces a 400 with a
 * machine-readable `field` so the Android client can map errors to inputs.
 */
import { badRequest } from './errors.js';

// MUSIC is the app's audio bucket. AUDIO is kept so clients built before the
// music player existed keep uploading successfully.
export const CATEGORIES = ['PHOTOS', 'VIDEOS', 'MUSIC', 'DOCS', 'APKS', 'AUDIO', 'OTHER'];

export const MAX_NAME_LENGTH = 4096;
export const MAX_TAG_LENGTH = 128;
export const MAX_TAGS = 32;
export const MAX_FOLDER_LENGTH = 128;
export const MAX_MIME_LENGTH = 255;

export function normaliseCategory(raw) {
  if (raw === undefined || raw === null || raw === '') return 'OTHER';
  const value = String(raw).trim().toUpperCase();
  if (!CATEGORIES.includes(value)) {
    throw badRequest(`category must be one of ${CATEGORIES.join(', ')}`, { field: 'category' });
  }
  return value;
}

/**
 * `encrypted_name` is opaque ciphertext produced by the device
 * (v1:<iv-b64>:<ciphertext-b64>). We never decode it, only bound its size.
 */
export function normaliseEncryptedName(raw) {
  if (typeof raw !== 'string' || raw.trim().length === 0) {
    throw badRequest('encrypted_name is required', { field: 'encrypted_name' });
  }
  const value = raw.trim();
  if (value.length > MAX_NAME_LENGTH) {
    throw badRequest(`encrypted_name exceeds ${MAX_NAME_LENGTH} characters`, {
      field: 'encrypted_name',
    });
  }
  return value;
}

export function normaliseIvHex(raw, field, { bytes = 16, required = true } = {}) {
  if (raw === undefined || raw === null || raw === '') {
    if (required) throw badRequest(`${field} is required`, { field });
    return null;
  }
  const value = String(raw).trim().toLowerCase();
  if (!new RegExp(`^[0-9a-f]{${bytes * 2}}$`).test(value)) {
    throw badRequest(`${field} must be ${bytes} bytes of lowercase/uppercase hex`, { field });
  }
  return value;
}

export function normaliseMimeType(raw) {
  const value = typeof raw === 'string' ? raw.trim() : '';
  if (value.length === 0) return 'application/octet-stream';
  if (value.length > MAX_MIME_LENGTH) {
    throw badRequest(`mime_type exceeds ${MAX_MIME_LENGTH} characters`, { field: 'mime_type' });
  }
  if (!/^[\w.+-]+\/[\w.+-]+/.test(value)) {
    throw badRequest('mime_type is not a valid media type', { field: 'mime_type' });
  }
  return value;
}

/**
 * The Android client sends tags as a JSON array. Multipart forms may also
 * send a comma separated string, so both are accepted.
 */
export function normaliseTags(raw) {
  if (raw === undefined || raw === null || raw === '') return [];
  let list;
  if (Array.isArray(raw)) {
    list = raw;
  } else {
    const text = String(raw).trim();
    if (text.startsWith('{')) {
      throw badRequest('tags must be a JSON array of strings', { field: 'tags' });
    }
    if (text.startsWith('[')) {
      try {
        list = JSON.parse(text);
      } catch {
        throw badRequest('tags must be a JSON array of strings', { field: 'tags' });
      }
      if (!Array.isArray(list)) {
        throw badRequest('tags must be a JSON array of strings', { field: 'tags' });
      }
    } else {
      list = text.split(',');
    }
  }
  if (list.length > MAX_TAGS) {
    throw badRequest(`At most ${MAX_TAGS} tags per item`, { field: 'tags' });
  }
  const cleaned = [];
  for (const entry of list) {
    if (typeof entry !== 'string') {
      throw badRequest('Every tag must be a string', { field: 'tags' });
    }
    const tag = entry.trim();
    if (!tag) continue;
    // The device sends its tag list as ONE opaque encrypted element
    // (`tags:v1:<iv>:<ciphertext>`) so plaintext tag names never reach the
    // server. That element is ciphertext, not a tag name: exempt it from the
    // per-tag length cap (bounded by the field size instead).
    if (cleaned.length === 0 && list.length === 1 && tag.startsWith('tags:v1:')) {
      if (tag.length > 4096) {
        throw badRequest('Encrypted tags payload is too large', { field: 'tags' });
      }
      cleaned.push(tag);
      continue;
    }
    if (tag.length > MAX_TAG_LENGTH) {
      throw badRequest(`Tags are limited to ${MAX_TAG_LENGTH} characters`, { field: 'tags' });
    }
    if (!cleaned.includes(tag)) cleaned.push(tag);
  }
  if (cleaned.length > MAX_TAGS) {
    throw badRequest(`At most ${MAX_TAGS} tags per item`, { field: 'tags' });
  }
  return cleaned;
}

/** Optional plaintext SHA-256 hex sent with uploads for duplicate detection. */
export function normaliseContentSha256(raw) {
  if (raw === undefined || raw === null || String(raw).trim() === '') return null;
  const value = String(raw).trim().toLowerCase();
  if (!/^[0-9a-f]{64}$/.test(value)) {
    throw badRequest('content_sha256 must be 64 hex characters', { field: 'content_sha256' });
  }
  return value;
}

export function normaliseFolderId(raw, { required = false } = {}) {
  if (raw === undefined || raw === null) {
    if (required) throw badRequest('folder_id is required', { field: 'folder_id' });
    return null;
  }
  const value = String(raw).trim();
  if (value === '' || value === 'null') return null;
  if (value.length > MAX_FOLDER_LENGTH) {
    throw badRequest(`folder_id exceeds ${MAX_FOLDER_LENGTH} characters`, { field: 'folder_id' });
  }
  return value;
}

export function normaliseSizeBytes(raw) {
  if (raw === undefined || raw === null || raw === '') {
    throw badRequest('size_bytes is required', { field: 'size_bytes' });
  }
  const value = Number(raw);
  if (!Number.isSafeInteger(value) || value < 0) {
    throw badRequest('size_bytes must be a non-negative integer', { field: 'size_bytes' });
  }
  return value;
}

/**
 * Split-upload linkage (files over Telegram's per-document ceiling).
 * Both fields are optional individually-tolerant (absent = unsplit file)
 * but must arrive together; the pair check lives in the upload route.
 */
export function normalisePartIndex(raw) {
  if (raw === undefined || raw === null || raw === '') return null;
  const value = Number(raw);
  if (!Number.isSafeInteger(value) || value < 0 || value > 9999) {
    throw badRequest('part_index must be a non-negative integer', { field: 'part_index' });
  }
  return value;
}

export function normaliseTotalParts(raw) {
  if (raw === undefined || raw === null || raw === '') return null;
  const value = Number(raw);
  if (!Number.isSafeInteger(value) || value < 1 || value > 10000) {
    throw badRequest('total_parts must be a positive integer', { field: 'total_parts' });
  }
  return value;
}

export function normaliseMessageId(raw) {
  const value = Number(raw);
  if (!Number.isSafeInteger(value) || value <= 0) {
    throw badRequest('messageId must be a positive integer', { field: 'messageId' });
  }
  return value;
}

export function normaliseUuid(raw, field = 'id') {
  const value = String(raw ?? '').trim();
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(value)) {
    throw badRequest(`${field} must be a UUID`, { field });
  }
  return value;
}

/** Validates the PATCH payload; at least one mutable field is required. */
export function normalisePatch(body) {
  const patch = {};
  if (body.encrypted_name !== undefined) patch.encrypted_name = normaliseEncryptedName(body.encrypted_name);
  if (body.category !== undefined) patch.category = normaliseCategory(body.category);
  if (body.folder_id !== undefined) patch.folder_id = normaliseFolderId(body.folder_id);
  if (body.tags !== undefined) patch.tags = normaliseTags(body.tags);
  if (Object.keys(patch).length === 0) {
    throw badRequest('Provide at least one of encrypted_name, category, folder_id, tags');
  }
  return patch;
}
