import test from 'node:test';
import assert from 'node:assert/strict';

import {
  CATEGORIES,
  normaliseCategory,
  normaliseEncryptedName,
  normaliseFolderId,
  normaliseIvHex,
  normaliseMimeType,
  normalisePartIndex,
  normaliseTotalParts,
  normalisePatch,
  normaliseSizeBytes,
  normaliseTags,
  normaliseUuid,
} from '../src/lib/validation.js';

test('category must be a known value', () => {
  assert.equal(normaliseCategory('photos'), 'PHOTOS');
  assert.equal(normaliseCategory(undefined), 'OTHER');
  for (const category of CATEGORIES) assert.equal(normaliseCategory(category), category);
  assert.throws(() => normaliseCategory('SEXTAPES'), /category must be one of/);
});

test('encrypted names are kept opaque but bounded', () => {
  assert.equal(normaliseEncryptedName(' v1:abc:def '), 'v1:abc:def');
  assert.throws(() => normaliseEncryptedName(''), /required/);
  assert.throws(() => normaliseEncryptedName('x'.repeat(5000)), /exceeds/);
});

test('IV validation enforces exact hex length', () => {
  const iv = 'ab'.repeat(16);
  assert.equal(normaliseIvHex(iv, 'iv_hex'), iv);
  assert.throws(() => normaliseIvHex('ab', 'iv_hex'), /must be 16 bytes/);
  assert.throws(() => normaliseIvHex('zz'.repeat(16), 'iv_hex'), /hex/);
  assert.equal(normaliseIvHex(undefined, 'thumb_iv_hex', { bytes: 12, required: false }), null);
  assert.throws(() => normaliseIvHex(undefined, 'thumb_iv_hex', { bytes: 12 }), /required/);
});

test('mime type defaults and rejects junk', () => {
  assert.equal(normaliseMimeType(undefined), 'application/octet-stream');
  assert.equal(normaliseMimeType('video/mp4'), 'video/mp4');
  assert.throws(() => normaliseMimeType('not a mime'), /not a valid media type/);
});

test('tags accept JSON arrays and comma strings', () => {
  assert.deepEqual(normaliseTags('["a","b","a"]'), ['a', 'b']);
  assert.deepEqual(normaliseTags('a, b , c'), ['a', 'b', 'c']);
  assert.deepEqual(normaliseTags(undefined), []);
  assert.throws(() => normaliseTags('{"nope":1}'), /JSON array/);
  assert.throws(() => normaliseTags(JSON.stringify(Array.from({ length: 40 }, (_, i) => `t${i}`))), /At most/);
});

test('folder ids normalise null-ish values', () => {
  assert.equal(normaliseFolderId('null'), null);
  assert.equal(normaliseFolderId(''), null);
  assert.equal(normaliseFolderId(undefined), null);
  assert.equal(normaliseFolderId('tax-2024'), 'tax-2024');
});

test('size must be a non-negative safe integer', () => {
  assert.equal(normaliseSizeBytes('1024'), 1024);
  assert.equal(normaliseSizeBytes(0), 0);
  assert.throws(() => normaliseSizeBytes('-1'), /non-negative/);
  assert.throws(() => normaliseSizeBytes('1.5'), /non-negative/);
});

test('uuid validation', () => {
  const id = '3f1b2c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d';
  assert.equal(normaliseUuid(id), id);
  assert.throws(() => normaliseUuid('nope'), /must be a UUID/);
});

test('patch requires at least one mutable field', () => {
  assert.deepEqual(normalisePatch({ category: 'docs' }), { category: 'DOCS' });
  assert.throws(() => normalisePatch({}), /at least one/);
  assert.throws(() => normalisePatch({ mime_type: 'x/y' }), /at least one/);
});

test('split fields: absent means unsplit (null)', () => {
  assert.equal(normalisePartIndex(undefined), null);
  assert.equal(normalisePartIndex(''), null);
  assert.equal(normaliseTotalParts(null), null);
  assert.equal(normaliseTotalParts(undefined), null);
});

test('split fields: parses integers from form strings', () => {
  assert.equal(normalisePartIndex('0'), 0);
  assert.equal(normalisePartIndex('2'), 2);
  assert.equal(normaliseTotalParts('5'), 5);
});

test('split fields: rejects out-of-range values', () => {
  assert.throws(() => normalisePartIndex('-1'));
  assert.throws(() => normalisePartIndex('1.5'));
  assert.throws(() => normalisePartIndex('nope'));
  assert.throws(() => normaliseTotalParts('0'));
  assert.throws(() => normaliseTotalParts('-2'));
});
