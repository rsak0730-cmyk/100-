/**
 * Random / comparison helpers shared by the API layer.
 * No key material ever lives here: the server only ever sees ciphertext and
 * IVs produced on the device.
 */
import { randomBytes, timingSafeEqual } from 'node:crypto';

export function randomToken(bytes = 16) {
  return randomBytes(bytes).toString('hex');
}

/**
 * Compares two secrets without leaking their length through early exits.
 * node:crypto.timingSafeEqual requires equal-length buffers, so both values
 * are copied into equally sized buffers first.
 */
export function safeEqual(a, b) {
  const left = Buffer.from(String(a ?? ''), 'utf8');
  const right = Buffer.from(String(b ?? ''), 'utf8');
  const length = Math.max(left.length, right.length, 1);
  const paddedLeft = Buffer.alloc(length);
  const paddedRight = Buffer.alloc(length);
  left.copy(paddedLeft);
  right.copy(paddedRight);
  const equal = timingSafeEqual(paddedLeft, paddedRight);
  return equal && left.length === right.length;
}
