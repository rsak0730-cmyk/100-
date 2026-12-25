/**
 * Chooses the metadata store at boot.
 *
 * Order of preference:
 *  1. PostgreSQL via `DATABASE_URL` — the intended production path. The store
 *     creates its own `vault_items` table and indexes on first query, so an
 *     empty Supabase project is a valid target with no manual SQL.
 *  2. Supabase PostgREST (`SUPABASE_URL` + `SUPABASE_SERVICE_ROLE_KEY`) —
 *     kept so a deployment created before the `pg` path existed keeps working.
 *  3. An in-memory store, for local development without a database. This is
 *     loud on purpose: metadata is lost on restart.
 */
import { logger } from '../lib/logger.js';

export async function createStore(config) {
  const databaseUrl = config.database?.url ?? '';
  if (databaseUrl) {
    const { connectPool } = await import('../db.js');
    const { PostgresVaultStore } = await import('./PostgresVaultStore.js');
    const pool = await connectPool(databaseUrl, {
      max: config.database?.poolMax ?? 4,
    });
    const store = new PostgresVaultStore(pool);
    // Run the DDL now rather than on the first request, so a permissions problem
    // shows up in the boot log next to the connection line.
    await store.migrate();
    logger.info('using PostgreSQL metadata store', { provider: 'pg' });
    return store;
  }

  const { url, serviceRoleKey } = config.supabase ?? {};
  if (url && serviceRoleKey) {
    const { createClient } = await import('@supabase/supabase-js');
    const { SupabaseVaultStore } = await import('./SupabaseVaultStore.js');
    const client = createClient(url, serviceRoleKey, {
      auth: { persistSession: false, autoRefreshToken: false },
      global: { headers: { 'x-application-name': 'aegisvault-bridge' } },
    });
    logger.info('using Supabase PostgREST metadata store (legacy)', { url });
    return new SupabaseVaultStore(client);
  }

  const { FileVaultStore } = await import('./FileVaultStore.js');
  logger.warn(
    'DATABASE_URL is not set - using the in-memory store. ' +
      'Metadata will be lost when the process restarts. ' +
      'Set DATABASE_URL to your Supabase connection string for persistence.',
  );
  return new FileVaultStore();
}
