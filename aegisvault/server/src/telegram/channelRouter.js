/**
 * Picks the Telegram channel for a category.
 *
 * A single channel works for a small vault, but Telegram caps what one chat can
 * usefully hold and rate-limits per chat, so large libraries are better split:
 * music in one channel, documents in another. `TG_CHANNEL_MEDIA`,
 * `TG_CHANNEL_MUSIC` and `TG_CHANNEL_DOCS` are optional; anything without an
 * override falls back to `TG_CHANNEL_ID`.
 *
 * The mapping lives here rather than in the upload route so that the channel an
 * item was written to can be re-derived when it is read or deleted. Items record
 * their `channel_id` in Postgres precisely because this function is allowed to
 * change between deploys: a file uploaded while MUSIC pointed at channel A must
 * still stream from channel A after that override is removed.
 */

/** Categories that map to each override. */
export const CATEGORY_GROUPS = Object.freeze({
  PHOTOS: 'MEDIA',
  VIDEOS: 'MEDIA',
  MUSIC: 'MUSIC',
  AUDIO: 'MUSIC',
  DOCS: 'DOCS',
  APKS: 'DOCS',
});

/**
 * Builds the category -> channel resolver.
 *
 * @param {object} telegramConfig the frozen `config.telegram` block
 * @returns {{ forCategory: (category?: string) => object, byId: (channelId: string | null | undefined) => object | null, all: () => object[] }}
 */
export function createChannelRouter(telegramConfig) {
  const fallback = telegramConfig.channel;
  const overrides = telegramConfig.channelOverrides ?? {};

  /** Every distinct channel, keyed by its string id/username, for lookup. */
  const known = new Map();
  const remember = (ref) => {
    if (!ref) return ref;
    const key = ref.display;
    if (!known.has(key)) known.set(key, ref);
    return known.get(key);
  };
  remember(fallback);
  for (const ref of Object.values(overrides)) remember(ref);

  return {
    /**
     * The channel a new upload of `category` should go to.
     *
     * @param {string} [category]
     * @returns {{ kind: string, value: unknown, display: string }}
     */
    forCategory(category) {
      const key = String(category ?? '').toUpperCase();
      return overrides[key] ?? fallback;
    },

    /**
     * The channel an existing item was stored in.
     *
     * `channelId` is the value persisted with the row. Returns null when it is
     * absent, which tells the caller to fall back to the default channel: rows
     * written before multi-channel routing simply have no value.
     *
     * @param {string | number | null | undefined} channelId
     */
    byId(channelId) {
      if (channelId === null || channelId === undefined || channelId === '') return null;
      const key = String(channelId);
      if (known.has(key)) return known.get(key);
      // Numeric ids arrive from Postgres as either text or a number depending on
      // the driver's bigint settings, so compare by *value* not by spelling.
      // String(Number(...)) is unsafe here: -1002222222222 exceeds the exact
      // integer range of a double, so the round-trip changes the digits.
      const asNumber = Number(key);
      if (Number.isSafeInteger(asNumber)) {
        for (const ref of known.values()) {
          if (typeof ref.value === 'number' && ref.value === asNumber) return ref;
        }
      }
      // A channel that is no longer configured but was recorded with a row.
      // Numeric ids are still resolvable; usernames must be re-added to config.
      if (/^-?\d+$/.test(key)) {
        return { kind: 'id', value: Number(key), display: key };
      }
      return { kind: 'username', value: key, display: key };
    },

    /** The default channel. */
    get fallback() {
      return fallback;
    },

    /** All configured channels, for /health. */
    all() {
      return [...known.values()];
    },
  };
}
