/**
 * Normalises the value stored in TG_CHANNEL_ID into something teleproto can
 * resolve: either `{ kind: 'username' }` for @public channels or
 * `{ kind: 'id' }` for private -100... channels.
 */

export function resolveChannelRef(raw) {
  const value = String(raw ?? '').trim();
  if (!value) throw new Error('TG_CHANNEL_ID is empty');
  if (value.startsWith('@')) {
    return { kind: 'username', value, display: value };
  }
  if (/^-?\d+$/.test(value)) {
    const numeric = Number(value);
    if (!Number.isSafeInteger(numeric)) {
      throw new Error(
        `TG_CHANNEL_ID "${value}" exceeds Number.MAX_SAFE_INTEGER; pass it as -100... digits`,
      );
    }
    if (numeric >= 0) {
      throw new Error(
        `TG_CHANNEL_ID "${value}" must be a marked channel id (-100...) so teleproto can resolve the peer`,
      );
    }
    if (!String(numeric).startsWith('-100')) {
      throw new Error(
        `TG_CHANNEL_ID "${value}" looks like a legacy basic group id; only -100... channels are supported`,
      );
    }
    return { kind: 'id', value: numeric, display: String(numeric) };
  }
  throw new Error(
    `TG_CHANNEL_ID "${value}" is neither a -100... numeric id nor an @username`,
  );
}
