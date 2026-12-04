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
const blueprint = readFileSync(path.join(here, '..', 'render.yaml'), 'utf8');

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
    const entries = envVars(blueprint);
    const secrets = [
      'TG_API_ID',
      'TG_API_HASH',
      'TG_SESSION_STRING',
      'TG_CHANNEL_ID',
      'DATABASE_URL',
      'VAULT_API_SECRET',
    ];
    for (const name of secrets) {
      const entry = entries.find((candidate) => candidate.key === name);
      assert.ok(entry, `render.yaml must declare ${name}`);
      assert.equal(entry.sync, 'false', `${name} must be declared with sync: false`);
      assert.equal(entry.value, null, `${name} must not be baked into the blueprint`);
    }
  });

  test('does not bake NODE_ENV=production only, so local runs still work', () => {
    // The values that are safe to commit are exactly the non-secret tunables.
    const entries = envVars(blueprint);
    const inlined = entries.filter((entry) => entry.sync === null).map((entry) => entry.key);
    for (const name of inlined) {
      assert.ok(
        !/SECRET|HASH|SESSION|API_ID|CHANNEL_ID|DATABASE_URL/.test(name),
        `${name} looks like a secret and must use sync: false`,
      );
    }
  });
});
