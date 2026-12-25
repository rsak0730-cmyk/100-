/**
 * Boots the real Express app with fake infrastructure.
 */
import { createApp } from '../../src/app.js';
import { FileVaultStore } from '../../src/store/FileVaultStore.js';
import { createTempStorage } from '../../src/services/tempStorage.js';
import { createFakeGateway } from './fakeTelegram.js';

export const TEST_SECRET = 'test-secret-0123456789abcdef';

export function baseConfig(overrides = {}) {
  return {
    port: 0,
    vaultSecret: TEST_SECRET,
    corsOrigin: '*',
    telegram: {
      apiId: 1,
      apiHash: 'x',
      session: 'x',
      channel: { kind: 'id', value: -1001234567890, display: '-1001234567890' },
    },
    supabase: { url: '', serviceRoleKey: '' },
    limits: {
      maxUploadBytes: 64 * 1024 * 1024,
      maxUploadMb: 64,
      maxConcurrentStreams: 2,
      streamQueueTimeoutMs: 2000,
      tempDirTtlMs: 60_000,
    },
    logLevel: 'error',
    nodeEnv: 'test',
    ...overrides,
  };
}

export function buildApp(overrides = {}, deps = {}) {
  const config = baseConfig(overrides);
  const store = new FileVaultStore();
  const { client, gateway } = createFakeGateway();
  const tempStorage = createTempStorage({ ttlMs: config.limits.tempDirTtlMs });
  const app = createApp({ config, store, gateway, tempStorage, ...deps });
  return { app, store, gateway, client, config, tempStorage };
}

export async function listen(app) {
  const server = app.listen(0, '127.0.0.1');
  await new Promise((resolve) => server.once('listening', resolve));
  const { port } = server.address();
  const baseUrl = `http://127.0.0.1:${port}`;
  return {
    baseUrl,
    auth: { authorization: `Bearer ${TEST_SECRET}` },
    close: () => new Promise((resolve) => server.close(resolve)),
  };
}
