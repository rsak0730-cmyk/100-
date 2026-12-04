/**
 * Category -> channel routing.
 *
 * The invariant that matters: an item must always be read back from the channel
 * it was written to, even after the operator changes the overrides. That is why
 * uploads persist `channel_id` and reads resolve through `byId` first.
 */
import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { createChannelRouter, CATEGORY_GROUPS } from '../src/telegram/channelRouter.js';

const DEFAULT = { kind: 'id', value: -1001111111111, display: '-1001111111111' };
const MUSIC = { kind: 'id', value: -1002222222222, display: '-1002222222222' };
const DOCS = { kind: 'username', value: '@docs', display: '@docs' };

/**
 * Mirrors the shape `config.telegram.channelOverrides` really has: keyed by
 * *category*, so pointing TG_CHANNEL_MUSIC at a channel yields both MUSIC and
 * AUDIO entries. A fixture keyed by env-var name would not exercise the router.
 */
const musicOverrides = { MUSIC, AUDIO: MUSIC };
const docOverrides = { DOCS, APKS: DOCS };
const allOverrides = { ...musicOverrides, ...docOverrides };

function router(overrides = {}) {
  return createChannelRouter({ channel: DEFAULT, channelOverrides: overrides });
}

describe('createChannelRouter', () => {
  test('falls back to TG_CHANNEL_ID when no overrides exist', () => {
    const channels = router();
    for (const category of ['PHOTOS', 'VIDEOS', 'MUSIC', 'DOCS', 'APKS', 'OTHER']) {
      assert.equal(channels.forCategory(category).display, DEFAULT.display);
    }
  });

  test('routes each category to its override', () => {
    const channels = router(allOverrides);
    assert.equal(channels.forCategory('MUSIC').display, MUSIC.display);
    assert.equal(channels.forCategory('AUDIO').display, MUSIC.display);
    assert.equal(channels.forCategory('DOCS').display, DOCS.display);
    assert.equal(channels.forCategory('APKS').display, DOCS.display);
  });

  test('unoverridden categories still use the default', () => {
    const channels = router(musicOverrides);
    assert.equal(channels.forCategory('PHOTOS').display, DEFAULT.display);
    assert.equal(channels.forCategory('VIDEOS').display, DEFAULT.display);
    assert.equal(channels.forCategory('OTHER').display, DEFAULT.display);
  });

  test('is case-insensitive and tolerates a missing category', () => {
    const channels = router(musicOverrides);
    assert.equal(channels.forCategory('music').display, MUSIC.display);
    assert.equal(channels.forCategory(undefined).display, DEFAULT.display);
    assert.equal(channels.forCategory('').display, DEFAULT.display);
  });

  test('returns the recorded channel for an existing item', () => {
    const channels = router(allOverrides);
    assert.equal(channels.byId(MUSIC.display).display, MUSIC.display);
    // A bigint column may surface as a number; resolution must still match.
    assert.equal(channels.byId(Number(MUSIC.display)).display, MUSIC.display);
  });

  test('reconstructs a channel that is no longer configured', () => {
    // The important case: an override is removed after items were uploaded to
    // it. Those items must still stream, so the recorded id is honoured.
    const channels = router(musicOverrides);
    const removed = channels.byId('-1009999999999');
    assert.equal(removed.display, '-1009999999999');
    assert.equal(removed.kind, 'id');
    assert.equal(removed.value, -1009999999999);
  });

  test('reconstructs a username channel', () => {
    const channels = router({});
    const resolved = channels.byId('@legacy');
    assert.equal(resolved.kind, 'username');
    assert.equal(resolved.value, '@legacy');
  });

  test('returns null for rows written before multi-channel routing', () => {
    const channels = router();
    assert.equal(channels.byId(null), null);
    assert.equal(channels.byId(undefined), null);
    assert.equal(channels.byId(''), null);
  });

  test('lists every distinct configured channel once', () => {
    const channels = router(allOverrides);
    const displays = channels.all().map((ref) => ref.display).sort();
    assert.deepEqual(displays, [DEFAULT.display, DOCS.display, MUSIC.display].sort());
  });

  test('exposes the default channel', () => {
    assert.equal(router().fallback.display, DEFAULT.display);
  });

  test('every category belongs to a known group', () => {
    for (const category of ['PHOTOS', 'VIDEOS', 'MUSIC', 'AUDIO', 'DOCS', 'APKS']) {
      assert.ok(CATEGORY_GROUPS[category], `${category} must map to a group`);
    }
  });
});
