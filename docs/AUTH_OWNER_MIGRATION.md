# Legacy owner migration & AUTH_REQUIRED readiness

Runbook for attributing pre-auth vault metadata (`vault_items.owner_id IS NULL`)
to the one verified legacy owner account, and for the gates that must all pass
before the bridge flips to `AUTH_REQUIRED=true`.

**Current verdict (2026-12-26): NOT READY to enable enforcement.** The tooling
below is implemented and tested; the remaining steps need production access and
owner-device verification that cannot be done from CI.

## What is already in place

- `vault_items.owner_id` (nullable `text`) + `(owner_id, created_at DESC)` index
  ship in both store bootstraps (`PostgresVaultStore` SCHEMA_SQL and
  `schema.sql` for the Supabase pair-store route). Additive only: no query
  filters on it yet, so deploying the column changes no behaviour.
- The bridge already distinguishes bridge sessions from the legacy secret
  (`sessionAuth.js` dual-accept) and refuses unverified email identities at
  exchange time (`403 EMAIL_NOT_VERIFIED`).
- Accounts/sessions/key-backups persist in PostgreSQL when `DATABASE_URL` is
  set (see `FIREBASE_SETUP.md`); otherwise they are in-memory and lost on
  restart — enforcement must never be enabled in that configuration.
- `scripts/owner-migration.mjs` (`npm run migrate-owner`) performs the
  backfill: dry-run report by default; apply requires an explicit
  `--owner-uid` plus `--confirm-count` echoed from the reviewed dry-run,
  inside one transaction that rolls back on any count drift.

## Step 0 — prove the persistent database (do not skip)

1. Render dashboard → the bridge service → Environment: `DATABASE_URL` is set
   to the Supabase **Connection string (URI)** (session pooler or direct),
   value not printed anywhere in chat/docs.
2. Logs on boot show `using PostgreSQL account store` (and the vault store
   line), never the in-memory warning.
3. Persistence probe: sign in once (creates `vault_accounts`/`vault_sessions`
   rows), restart the service (Manual Deploy → Deploy latest commit), sign in
   again without re-verifying email — the session restore path uses the
   rotated tokens, and the account row's `last_login_at` advances. Rows
   surviving the restart prove persistence; counts are visible in the
   Supabase table editor without exposing secrets.

If `DATABASE_URL` is not set, stop here: fix the Render env first. Enabling
`AUTH_REQUIRED` against the in-memory store would log every user out on the
next restart.

## Step 1 — dry-run (read-only)

From `aegisvault/server/` with the same `DATABASE_URL` in the environment:

```
npm run migrate-owner
```

Review: total items, un-owned count, trashed count, tombstones, channels,
per-owner counts (should be none assigned yet), and the account list.
Nothing is written except the idempotent column/index creation.

## Step 2 — identify the owner (operator knowledge, never inferred)

The owner is the Firebase account that created/used the vault before
per-account ownership existed. Identify it in the Firebase console
(Authentication → Users) by the account **you** recognise as the vault owner,
and copy its **UID**. Do not infer from email similarity, row order, or
login recency — the script intentionally refuses to guess.

## Step 3 — annotate, review, then apply

```
# Annotate the dry-run with the proposed owner (still read-only):
node scripts/owner-migration.mjs --owner-uid <firebaseUid>

# Apply — --confirm-count must equal the un-owned count from that report:
node scripts/owner-migration.mjs --apply --owner-uid <firebaseUid> --confirm-count <N>
```

The apply runs in one transaction and rolls back if the affected count
differs from `--confirm-count`. Rows already owned are never touched; no
Telegram message is deleted or re-uploaded; the master key is untouched
(it lives on-device / in the existing backup envelope, not in this table).

## Step 4 — verify after apply

1. Re-run the dry-run: un-owned must be `0`; per-owner counts must show the
   full item total under the selected account.
2. In the app: previously stored files still list/open/stream; a new upload
   and download succeed.
3. Supabase table editor: `vault_items.owner_id` populated on all rows;
   `vault_tombstones` unchanged in count.

## Step 5 — enforcement gates for `AUTH_REQUIRED=true`

All must pass before flipping the Render env var:

| # | Gate | Status 2026-12-26 |
|---|---|---|
| 1 | Persistent DB configured (Step 0) | Awaiting owner confirmation in Render |
| 2 | Migrations/schema in place (`owner_id`, indexes, account/session tables) | Done in code; deploy via normal release |
| 3 | Owner identity confirmed by operator | Awaiting owner |
| 4 | Legacy migration applied + verified (Steps 1–4) | Awaiting owner + prod access |
| 5 | Real Google sign-in on device | Awaiting owner checklist (`FIREBASE_SETUP.md`) |
| 6 | Email verification enforcement (unverified → 403 → verify screen) | Server-tested; awaiting owner device check |
| 7 | Session persistence across backend restart | Awaiting Step 0 probe |
| 8 | Previous files accessible post-migration | Awaiting Step 4 |
| 9 | New uploads/downloads work | Awaiting owner check |
| 10 | Cross-account isolation (guessed IDs rejected) | Covered by server tests for sessions/devices; vault-item isolation needs a post-migration two-account spot check |
| 11 | Master-key recovery status visible (Profile → Security shows envelope state) | Implemented; awaiting device check |
| 12 | This report reviewed; explicit owner approval to flip | Pending |

### Flipping (only when every gate passes)

1. Render → Environment: set `AUTH_REQUIRED=true`.
2. Manual Deploy → deploy latest commit; watch boot logs for the PostgreSQL
   store lines (no in-memory warning).
3. Smoke-test immediately: signed-in session still opens the vault; new
   upload/download; a second test account cannot list the first account's
   items (expect empty list / 403 per-route behaviour).
4. Rollback is safe at any time: set `AUTH_REQUIRED=false` and redeploy.
   The `owner_id` column and backfill are harmless under legacy mode.

## Notes

- The Supabase pair-store route (`SUPABASE_URL` + service role, no
  `DATABASE_URL`) has no `vault_accounts` table; do not run this migration
  against it. Owner attribution requires the PostgreSQL account store.
- Never paste `DATABASE_URL`, service-role keys, or session tokens into
  tickets, chat, or this document.
- The migration script prints counts and masked UIDs only — no emails,
  names, or ciphertext are read or logged.
