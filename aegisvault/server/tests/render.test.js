/**
 * Guards the deployment contract.
 *
 * `render.yaml` is the only file that actually deploys this service, and a typo
 * in it fails at deploy time on Render rather than in CI. These tests parse it
 * with a deliberately tiny YAML reader (no dependency) and assert the properties
 * the blueprint promises: a free Node web service, the documented build and
 * start commands, a health check that answers without auth, and every secret
 * marked `sync: false` so it is never committed.
 */
import { test, describe } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const here = path.dirname(fileURLToPath(import.meta.url));

/**
 * Two blueprints exist and both matter:
 *   - `aegisvault/server/render.yaml`, used when the service is connected alone
 *   - `render.yaml` at the repository root, used when the whole monorepo is
 *     connected to Render
 * They must declare the same secrets, so the suite checks both.
 */
const serverBlueprint = readFileSync(path.join(here, '..', 'render.yaml'), 'utf8');
const rootBlueprint = readFileSync(path.join(here, '..', '..', '..', 'render.yaml'), 'utf8');
const blueprint = rootBlueprint;

/** Returns the `key:` / `sync:` pairs declared under envVars. */
function envVars(source) {
  const entries = [];
  let current = null;
  for (const line of source.split('\n')) {
    const keyMatch = /^\s*-\s*key:\s*(\S+)\s*$/.exec(line);
    if (keyMatch) {
      current = { key: keyMatch[1], value: null, sync: null };
      entries.push(current);
      continue;
    }
    if (!current) continue;
    const valueMatch = /^\s*value:\s*"?([^"#]*)"?\s*$/.exec(line);
    if (valueMatch) current.value = valueMatch[1].trim();
    const syncMatch = /^\s*sync:\s*(\S+)\s*$/.exec(line);
    if (syncMatch) current.sync = syncMatch[1];
  }
  return entries;
}

describe('render.yaml', () => {
  test('declares exactly one free Node web service', () => {
    const serviceBlocks = blueprint.match(/^\s*-\s*type:\s*web$/gm) ?? [];
    assert.equal(serviceBlocks.length, 1, 'expected a single web service');
    assert.match(blueprint, /runtime:\s*node/);
    assert.match(blueprint, /plan:\s*free/);
  });

  test('uses the documented build and start commands', () => {
    assert.match(blueprint, /buildCommand:\s*npm install/);
    assert.match(blueprint, /startCommand:\s*node index\.js/);
  });

  test('health-checks the unauthenticated wake endpoint', () => {
    // /ping must be the probe: it is the only route that answers before
    // Postgres and Telegram are connected.
    assert.match(blueprint, /healthCheckPath:\s*\/ping/);
  });

  test('points at the server directory inside the monorepo', () => {
    assert.match(blueprint, /rootDir:\s*aegisvault\/server/);
  });

  test('marks every secret as sync: false so none is committed', () => {
    const secrets = [
      'TG_API_ID',
      'TG_API_HASH',
      'TG_SESSION_STRING',
      'TG_CHANNEL_ID',
      'DATABASE_URL',
      'SUPABASE_URL',
      'SUPABASE_SERVICE_ROLE_KEY',
      'VAULT_API_SECRET',
    ];
    for (const [label, source] of [
      ['root', rootBlueprint],
      ['aegisvault/server', serverBlueprint],
    ]) {
      const entries = envVars(source);
      for (const name of secrets) {
        const entry = entries.find((candidate) => candidate.key === name);
        assert.ok(entry, `${label} render.yaml must declare ${name}`);
        assert.equal(entry.sync, 'false', `${label}: ${name} must use sync: false`);
        assert.equal(entry.value, null, `${label}: ${name} must not be baked in`);
      }
    }
  });

  test('keeps secrets out of the committed values', () => {
    for (const source of [rootBlueprint, serverBlueprint]) {
      const inlined = envVars(source).filter((entry) => entry.sync === null).map((entry) => entry.key);
      for (const name of inlined) {
        assert.ok(
          !/SECRET|HASH|SESSION|API_ID|CHANNEL_ID|DATABASE_URL/.test(name),
          `${name} looks like a secret and must use sync: false`,
        );
      }
    }
  });

  test('declares the Telegram pacing and concurrency tuning', () => {
    for (const key of [
      'TG_UPLOAD_WORKERS',
      'TG_MAX_CONCURRENT_DOWNLOADS',
      'TG_FLOOD_SLEEP_THRESHOLD',
      'TG_WRITE_GAP_MS',
    ]) {
      assert.ok(rootBlueprint.includes(key), `root render.yaml must declare ${key}`);
      assert.ok(serverBlueprint.includes(key), `server render.yaml must declare ${key}`);
    }
  });

  test('does not deploy to Vercel, whose body cap blocks large uploads', () => {
    // A Vercel function rejects anything over 4.5 MB, which is smaller than a
    // single encrypted video. The service must stay on Render.
    assert.ok(!/vercel/i.test(rootBlueprint), 'render.yaml must not reference Vercel');
  });
});
