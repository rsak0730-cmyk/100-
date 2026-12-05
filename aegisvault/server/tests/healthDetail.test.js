/**
 * A failing /health must say WHY.
 *
 * The Android "Test" button reads `error.message` from any non-2xx body. The
 * 503 used to carry only `checks`, so a bad channel or a down database showed
 * up in the app as a bare "HTTP 503".
 */
import { test, describe, after } from 'node:test';
import assert from 'node:assert/strict';
import { createApp } from '../src/app.js';
import { createTempStorage } from '../src/services/tempStorage.js';
import { describeChannelError } from '../src/telegram/TelegramGateway.js';
import { baseConfig, listen } from './helpers/buildApp.js';

function app({ probe, stats }) {
  const store = {
    kind: 'postgres',
    stats: stats ?? (async () => ({ items: 3, bytes: 0 })),
  };
  const gateway = {
    status: () => ({ connected: true, channel: '-100123' }),
    probe,
    async close() {},
  };
  return createApp({
    config: baseConfig(),
    store,
    gateway,
    tempStorage: createTempStorage({ ttlMs: 60_000 }),
  });
}

describe('/health failure detail', () => {
  const closers = [];
  after(async () => {
    await Promise.all(closers.map((close) => close()));
  });

  test('a bad Telegram channel returns 503 with error.message', async () => {
    const { baseUrl, auth, close } = await listen(
      app({
        probe: async () => {
          throw new Error('CHANNEL_INVALID: TG_CHANNEL_ID (-100123) is not visible');
        },
      }),
    );
    closers.push(close);

    const response = await fetch(`${baseUrl}/health?deep=1`, { headers: auth });
    assert.equal(response.status, 503);
    const body = await response.json();
    assert.equal(body.ok, false);
    assert.match(body.error.message, /CHANNEL_INVALID/);
    assert.equal(body.error.code, 'TELEGRAM_UNAVAILABLE');
  });

  test('a failing database is reported before Telegram', async () => {
    const { baseUrl, auth, close } = await listen(
      app({
        probe: async () => ({ latencyMs: 1 }),
        stats: async () => {
          throw new Error('connection refused');
        },
      }),
    );
    closers.push(close);

    const response = await fetch(`${baseUrl}/health`, { headers: auth });
    assert.equal(response.status, 503);
    const body = await response.json();
    assert.match(body.error.message, /Database check failed: connection refused/);
    assert.equal(body.error.code, 'STORE_UNAVAILABLE');
  });

  test('a healthy answer carries no error field', async () => {
    const { baseUrl, auth, close } = await listen(app({ probe: async () => ({ latencyMs: 2 }) }));
    closers.push(close);

    const response = await fetch(`${baseUrl}/health?deep=1`, { headers: auth });
    assert.equal(response.status, 200);
    const body = await response.json();
    assert.equal(body.ok, true);
    assert.equal(body.error, undefined);
  });
});

describe('describeChannelError', () => {
  test('maps Telegram codes to an actionable sentence', () => {
    assert.match(describeChannelError({ errorMessage: 'CHANNEL_INVALID' }, '-100123'), /resolve-channel/);
    assert.match(describeChannelError({ errorMessage: 'CHAT_WRITE_FORBIDDEN' }, '-100123'), /admin/);
    assert.match(describeChannelError(new Error('boom'), '-100123'), /boom/);
  });
});
