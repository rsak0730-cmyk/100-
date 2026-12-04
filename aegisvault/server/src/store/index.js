/**
 * Chooses the metadata store at boot.
 *
 * Production (Render): Supabase when SUPABASE_URL + SUPABASE_SERVICE_ROLE_KEY
 * are present. Otherwise an in-memory store is used and a loud warning is
 * logged, which keeps local development frictionless.
 */
import { logger } from '../lib/logger.js';

export async function createStore(config) {
  const { url, serviceRoleKey } = config.supabase;
  if (!url || !serviceRoleKey) {
    const { FileVaultStore } = await import('./FileVaultStore.js');
    logger.warn(
      'SUPABASE_URL/SUPABASE_SERVICE_ROLE_KEY are not set - using the in-memory store. ' +
        'Metadata will be lost when the process restarts.',
    );
    return new FileVaultStore();
  }
  const { createClient } = await import('@supabase/supabase-js');
  const { SupabaseVaultStore } = await import('./SupabaseVaultStore.js');
  const client = createClient(url, serviceRoleKey, {
    auth: { persistSession: false, autoRefreshToken: false },
    global: { headers: { 'x-application-name': 'aegisvault-bridge' } },
  });
  logger.info('using Supabase metadata store', { url });
  return new SupabaseVaultStore(client);
}
