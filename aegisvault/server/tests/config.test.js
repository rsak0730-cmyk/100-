import test from 'node:test';
import assert from 'node:assert/strict';

import { loadConfig } from '../src/config.js';

const baseEnv = {
  PORT: '3000',
  VAULT_API_SECRET: 'a'.repeat(32),
  TG_API_ID: '12345',
  TG_API_HASH: 'abcdefabcdefabcdefabcdefabcdefab',
  TG_SESSION_STRING: '1BAA',
  TG_CHANNEL_ID: '-1001234567890',
  SUPABASE_URL: 'https://example.supabase.co',
  SUPABASE_SERVICE_ROLE_KEY: 'service-role-key',
};

function load(overrides) {
  return loadConfig({ ...baseEnv, ...overrides });
}

test('builds a complete config', () => {
  const config = load();
  assert.equal(config.port, 3000);
  assert.equal(config.telegram.apiId, 12345);
  assert.equal(config.telegram.channel.kind, 'id');
  assert.equal(config.telegram.channel.value, -1001234567890);
  assert.equal(config.limits.maxUploadMb, 1900);
  assert.equal(config.supabase.url, 'https://example.supabase.co');
});

test('accepts @username channels', () => {
  const config = load({ TG_CHANNEL_ID: '@my_private_vault' });
  assert.equal(config.telegram.channel.kind, 'username');
  assert.equal(config.telegram.channel.value, '@my_private_vault');
});

test('rejects positive channel ids', () => {
  assert.throws(() => load({ TG_CHANNEL_ID: '1234' }), /must be negative/);
});

test('rejects missing secrets', () => {
  assert.throws(() => load({ TG_API_ID: '' }), /TG_API_ID/);
  assert.throws(() => load({ SUPABASE_URL: '' }), /SUPABASE_URL/);
  assert.throws(() => load({ VAULT_API_SECRET: 'short' }), /at least 16/);
});

test('rejects malformed numbers', () => {
  assert.throws(() => load({ PORT: 'abc' }), /PORT/);
  assert.throws(() => load({ TG_API_ID: 'abc' }), /TG_API_ID/);
});

test('strips trailing slashes from the Supabase URL', () => {
  const config = load({ SUPABASE_URL: 'https://example.supabase.co///' });
  assert.equal(config.supabase.url, 'https://example.supabase.co');
});

test('does not leak injected env keys', () => {
  loadConfig({ ...baseEnv, AEGIS_TEST_ONLY_KEY: 'yes' });
  assert.equal(process.env.AEGIS_TEST_ONLY_KEY, undefined);
});
