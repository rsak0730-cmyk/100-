import test from 'node:test';
import assert from 'node:assert/strict';

import { parseRangeHeader, contentRange, describeRange } from '../src/lib/range.js';

test('parses a closed range', () => {
  assert.deepEqual(parseRangeHeader('bytes=0-99', 1000), { start: 0, end: 99, unsatisfiable: false });
});

test('clamps an end beyond the resource size', () => {
  assert.deepEqual(parseRangeHeader('bytes=900-99999', 1000), {
    start: 900,
    end: 999,
    unsatisfiable: false,
  });
});

test('open ended range runs to the last byte', () => {
  assert.deepEqual(parseRangeHeader('bytes=900-', 1000), {
    start: 900,
    end: 999,
    unsatisfiable: false,
  });
});

test('suffix range returns the tail', () => {
  assert.deepEqual(parseRangeHeader('bytes=-128', 1000), {
    start: 872,
    end: 999,
    unsatisfiable: false,
  });
});

test('oversized suffix range returns the whole file', () => {
  assert.deepEqual(parseRangeHeader('bytes=-5000', 1000), {
    start: 0,
    end: 999,
    unsatisfiable: false,
  });
});

test('start at or beyond size is unsatisfiable', () => {
  assert.deepEqual(parseRangeHeader('bytes=1000-', 1000), { unsatisfiable: true });
  assert.deepEqual(parseRangeHeader('bytes=5000-6000', 1000), { unsatisfiable: true });
});

test('zero-length suffix is unsatisfiable', () => {
  assert.deepEqual(parseRangeHeader('bytes=-0', 1000), { unsatisfiable: true });
});

test('absent or non-bytes headers are ignored', () => {
  assert.equal(parseRangeHeader(undefined, 1000), null);
  assert.equal(parseRangeHeader('items=0-10', 1000), null);
  assert.equal(parseRangeHeader('bytes=-', 1000), null);
});

test('reversed ranges are ignored (served as 200)', () => {
  assert.equal(parseRangeHeader('bytes=500-100', 1000), null);
});

test('multi-range uses the first spec', () => {
  assert.deepEqual(parseRangeHeader('bytes=0-9, 20-29', 1000), {
    start: 0,
    end: 9,
    unsatisfiable: false,
  });
});

test('content range formatting', () => {
  assert.equal(contentRange(0, 99, 1000), 'bytes 0-99/1000');
});

test('describeRange summarises status codes', () => {
  assert.deepEqual(describeRange(undefined, 1000), { status: 200, start: 0, end: 999, length: 1000 });
  assert.deepEqual(describeRange('bytes=0-9', 1000), { status: 206, start: 0, end: 9, length: 10 });
  assert.deepEqual(describeRange('bytes=9999-', 1000), { status: 416 });
});
