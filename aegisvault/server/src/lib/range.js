/**
 * HTTP Range header parsing (RFC 9110 §14).
 * Supports `bytes=start-end`, `bytes=start-` and the `bytes=-suffix` form.
 */

/**
 * @param {string | undefined} header Raw Range header value
 * @param {number} size Resource size in bytes
 * @returns {{ unsatisfiable: false, start: number, end: number } | { unsatisfiable: true } | null}
 *   null when the header is absent or not a `bytes=` range (caller should send 200)
 */
export function parseRangeHeader(header, size) {
  if (!header || typeof header !== 'string') return null;
  const match = /^bytes=(.+)$/i.exec(header.trim());
  if (!match) return null;

  const spec = match[1].split(',')[0].trim();
  const parts = /^(\d*)-(\d*)$/.exec(spec);
  if (!parts) return null;

  const [, startRaw, endRaw] = parts;
  if (startRaw === '' && endRaw === '') return null;

  if (startRaw === '') {
    // Suffix range: last N bytes.
    const suffix = Number.parseInt(endRaw, 10);
    if (!Number.isFinite(suffix)) return null;
    if (suffix === 0) return { unsatisfiable: true };
    const start = Math.max(size - suffix, 0);
    return { start, end: size - 1, unsatisfiable: false };
  }

  const start = Number.parseInt(startRaw, 10);
  if (start >= size) return { unsatisfiable: true };

  let end;
  if (endRaw === '') {
    end = size - 1;
  } else {
    end = Number.parseInt(endRaw, 10);
    if (end < start) return null; // syntactically invalid -> ignore header
    end = Math.min(end, size - 1);
  }

  return { start, end, unsatisfiable: false };
}

/** Builds the Content-Range value for a 206 response. */
export function contentRange(start, end, size) {
  return `bytes ${start}-${end}/${size}`;
}

/** Builds the Content-Range value for a 416 response. */
export function unsatisfiedRange(size) {
  return `bytes */${size}`;
}

/**
 * Splits `bytes=0-1048575` into the chunk list a client expects.
 * Only used by tests and by the /stream debug endpoint.
 */
export function describeRange(header, size) {
  const parsed = parseRangeHeader(header, size);
  if (!parsed) return { status: 200, start: 0, end: size - 1, length: size };
  if (parsed.unsatisfiable) return { status: 416 };
  return {
    status: 206,
    start: parsed.start,
    end: parsed.end,
    length: parsed.end - parsed.start + 1,
  };
}
