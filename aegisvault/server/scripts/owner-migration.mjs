#!/usr/bin/env node
/**
 * Legacy-owner backfill for vault_items.owner_id (see docs/AUTH_OWNER_MIGRATION.md).
 *
 * Background: items uploaded before per-account ownership existed have
 * owner_id = NULL. Before the bridge can enforce AUTH_REQUIRED=true, those
 * rows must be attributed to the one verified legacy owner account —
 * explicitly, by an operator, with a dry-run review first. This script
 * NEVER guesses the owner (no email matching, no "first account" heuristics):
 * the operator passes --owner-uid <firebaseUid> and the script resolves the
 * account row by that exact UID.
 *
 * Usage:
 *   1. Review (dry-run, changes nothing except ensuring the nullable
 *      owner_id column + index exist):
 *        node scripts/owner-migration.mjs
 *   2. Apply (requires the exact un-owned row count from the dry-run):
 *        node scripts/owner-migration.mjs --apply \
 *          --owner-uid <firebaseUid> --confirm-count <N>
 *
 * Apply runs in a single transaction and rolls back if the affected row
 * count differs from --confirm-count, so a vault that changed between the
 * dry-run and the apply cannot be silently mis-attributed. Rows already
 * owned are never touched. No file contents, names, tokens, or emails are
 * read or printed — counts and account identifiers only.
 */
import 'dotenv/config';
import { connectPool } from '../src/db.js';

function parseArgs(argv) {
  const args = { apply: false, ownerUid: null, confirmCount: null };
  for (let i = 0; i < argv.length; i += 1) {
    const flag = argv[i];
    if (flag === '--apply') args.apply = true;
    else if (flag === '--owner-uid') args.ownerUid = argv[++i] ?? null;
    else if (flag === '--confirm-count') args.confirmCount = Number(argv[++i]);
    else if (flag === '--help' || flag === '-h') args.help = true;
    else throw new Error(`unknown argument: ${flag}`);
  }
  return args;
}

function maskUid(uid) {
  if (!uid || uid.length <= 10) return uid ?? '(none)';
  return `${uid.slice(0, 6)}…${uid.slice(-4)}`;
}

const USAGE = `Usage:
  node scripts/owner-migration.mjs                      # dry-run report
  node scripts/owner-migration.mjs --apply --owner-uid <firebaseUid> --confirm-count <N>`;

async function main() {
  const args = parseArgs(process.argv.slice(2));
  if (args.help) {
    console.log(USAGE);
    return 0;
  }
  if (args.apply && (!args.ownerUid || !Number.isInteger(args.confirmCount) || args.confirmCount < 0)) {
    console.error('Refusing to apply: --owner-uid and a non-negative integer --confirm-count are required.');
    console.error(USAGE);
    return 2;
  }
  if (!args.apply && args.ownerUid) {
    console.error('Note: --owner-uid without --apply only annotates the dry-run report.\n');
  }

  const databaseUrl = process.env.DATABASE_URL ?? '';
  if (!databaseUrl) {
    console.error('DATABASE_URL is not set. Point it at the persistent PostgreSQL/Supabase connection string (same value the bridge uses).');
    return 2;
  }

  const pool = await connectPool(databaseUrl);
  try {
    // Idempotent schema prep: nullable column + lookup index. Safe on both
    // the Postgres store and (if run by hand) the Supabase-hosted table.
    await pool.query('ALTER TABLE vault_items ADD COLUMN IF NOT EXISTS owner_id text');
    await pool.query('CREATE INDEX IF NOT EXISTS vault_items_owner_idx ON vault_items (owner_id, created_at DESC)');

    const totals = await pool.query(
      `SELECT count(*)::int AS total,
              count(*) FILTER (WHERE owner_id IS NULL)::int AS unowned,
              count(*) FILTER (WHERE is_trashed)::int AS trashed
         FROM vault_items`,
    );
    const { total, unowned, trashed } = totals.rows[0];

    const perOwner = await pool.query(
      `SELECT owner_id, count(*)::int AS items
         FROM vault_items
        WHERE owner_id IS NOT NULL
        GROUP BY owner_id
        ORDER BY items DESC`,
    );

    const tombstones = await pool.query('SELECT count(*)::int AS n FROM vault_tombstones');
    const channels = await pool.query(
      `SELECT coalesce(channel_id, '(primary)') AS channel, count(*)::int AS items
         FROM vault_items GROUP BY channel_id ORDER BY items DESC LIMIT 10`,
    );
    const accounts = await pool.query(
      `SELECT id, firebase_uid, status, email_verified, created_at, last_login_at
         FROM vault_accounts ORDER BY created_at ASC`,
    );

    console.log('— TELEVAULT owner migration report (dry-run unless --apply) —');
    console.log(`vault_items total:      ${total}`);
    console.log(`  un-owned (NULL):      ${unowned}`);
    console.log(`  in trash:             ${trashed}`);
    console.log(`vault_tombstones:       ${tombstones.rows[0].n}`);
    console.log(`channels:               ${channels.rows.map((r) => `${r.channel}=${r.items}`).join(', ') || '(none)'}`);
    console.log('per-owner item counts:');
    if (perOwner.rows.length === 0) console.log('  (none assigned yet)');
    for (const row of perOwner.rows) console.log(`  account ${row.owner_id}: ${row.items}`);
    console.log('accounts:');
    if (accounts.rows.length === 0) console.log('  (none)');
    for (const a of accounts.rows) {
      console.log(
        `  uid=${maskUid(a.firebase_uid)} status=${a.status} emailVerified=${a.email_verified} ` +
        `created=${new Date(a.created_at).toISOString()} lastLogin=${new Date(a.last_login_at).toISOString()}`,
      );
    }

    let target = null;
    if (args.ownerUid) {
      const found = accounts.rows.find((a) => a.firebase_uid === args.ownerUid);
      if (!found) {
        console.error(`\nNo account exists for --owner-uid ${maskUid(args.ownerUid)}. Refusing to guess — aborting.`);
        return 2;
      }
      target = found;
      console.log(`\nOperator-selected owner: uid=${maskUid(target.firebase_uid)} accountId=${target.id} status=${target.status}`);
      if (target.status !== 'active') {
        console.error('That account is not active. Refusing to assign vault items to it.');
        return 2;
      }
    }

    if (!args.apply) {
      console.log(
        `\nDry-run only — nothing was assigned. ` +
        (target
          ? `Applying would assign ${unowned} un-owned row(s) to account ${target.id}.`
          : 'Pass --owner-uid <firebaseUid> to identify the proposed owner.'),
      );
      if (target) {
        console.log(
          `To apply after reviewing this report:\n  node scripts/owner-migration.mjs --apply --owner-uid ${args.ownerUid} --confirm-count ${unowned}`,
        );
      }
      return 0;
    }

    // Apply: two-step confirmation — the operator must echo the exact
    // un-owned count from the dry-run they reviewed.
    if (args.confirmCount !== unowned) {
      console.error(
        `\nRefusing to apply: --confirm-count ${args.confirmCount} does not match the current ` +
        `un-owned row count ${unowned}. Re-run the dry-run and confirm the new count.`,
      );
      return 2;
    }

    const client = await pool.connect();
    try {
      await client.query('BEGIN');
      const updated = await client.query(
        'UPDATE vault_items SET owner_id = $1 WHERE owner_id IS NULL',
        [target.id],
      );
      if (updated.rowCount !== unowned) {
        await client.query('ROLLBACK');
        console.error(`Row count changed during apply (${updated.rowCount} != ${unowned}) — rolled back.`);
        return 2;
      }
      await client.query('COMMIT');
      console.log(`\nApplied: ${updated.rowCount} row(s) assigned to account ${target.id} (uid ${maskUid(target.firebase_uid)}).`);
      console.log('Next: re-run the dry-run to verify zero un-owned rows, then do NOT enable AUTH_REQUIRED until the full readiness checklist passes (docs/AUTH_OWNER_MIGRATION.md).');
      return 0;
    } catch (error) {
      await client.query('ROLLBACK').catch(() => {});
      throw error;
    } finally {
      client.release();
    }
  } finally {
    await pool.end().catch(() => {});
  }
}

main()
  .then((code) => process.exit(code))
  .catch((error) => {
    console.error(`owner-migration failed: ${error.message}`);
    process.exit(1);
  });
