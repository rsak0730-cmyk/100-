# TELEVAULT — Development Roadmap

Single merged roadmap (deduplicates the earlier 10-phase and 12-phase proposals).

> **Superseded (2026-12-25) by `AEGISVAULT_CLOUD_FIRST_ROADMAP.md`** for the
> web client (removed — Android-only), quality selection (removed —
> original quality only), and navigation (Home/Upload/Download). This
> file remains as history; the cloud-first roadmap is canonical.
Companion docs: `FEATURE_IMPLEMENTATION_TRACKER.md`, `RUNTIME_VALIDATION_CHECKLIST.md`.

**Repo:** `rsak0730-cmyk/100-` · **Branch:** `arena/6a310c89-100` · **App:** `aegisvault/`
**Statuses:** PLANNED · IN PROGRESS · IMPLEMENTED · TESTED LOCALLY · CI VERIFIED ·
RUNTIME VERIFIED · BLOCKED · DEFERRED

> A green build is not runtime proof. Anything needing a device, emulator,
> Telegram credentials, or live infrastructure is labelled RUNTIME VERIFICATION
> PENDING / BLOCKED, never fabricated.

---

## Completed history

| Work | Commit(s) | Evidence |
|---|---|---|
| Material 3 flat redesign (Milestone 1), `ThemeMode {SYSTEM, LIGHT, DARK}` | `ddd85cb` | CI 51756356064 success; contrast/theme JVM tests |
| Upload-crash hotfix (unguarded `getType()` + unguarded app scope) | `2441b69` | CI 51759091806 success; `UploadResolveTest` (8 tests). On-device upload: **unverified** |
| Remote encrypted master-key backup + reinstall restore | `67de951`, `62a405b`, `587bcbf` | Android CI success on `587bcbf`; backend CI success; server 166/166; new `MasterKeyBackupTest`. On-device reinstall: **unverified** |
| Auth-state machine (`AuthPhase`) + polled vault-presence + `commit()` saves | `7fb65b1` | CI 51789584290 success; `AuthPhasePolicyTest` (6 tests). Device race reproduction: **unverified** |
| Dedicated `vault_key_backup` record + transactional current→previous rotation; Telegram fallback read; client rollback-to-previous on failed unwrap | `89a50fc` (+ flake fix `d565884`) | Backend CI 51791083897 success (172/172); Android CI 51790495371 success at `89a50fc`. Postgres SQL path: **unexercised** (no DATABASE_URL in sandbox) — runtime pending |

Environment note (2026-12-25): the sandbox is rebuilt each turn from the base
commit + cumulative patch replay; local HEAD may lag the pushed branch tip.
Always `git fetch` + reconcile before committing.

---

## Revised Milestone 2 plan (key recovery first, then the rest)

Adopted 2026-12-25 from the owner's revised specification. Reconciled against
what is already implemented; deltas marked **[delta]**.

### A. Master-key recovery (PRIMARY mechanism: remote encrypted backup)

1. ✅ Preserve the existing random 256-bit master key; local format stays
   PBKDF2-wrapped (never regenerated on PIN change — rewrap only).
2. ✅ Versioned envelope v1: Argon2id KDF (password) and/or HKDF (recovery
   key) → AES-256-GCM wrap, unique nonce, purpose-bound AADs. Only
   ciphertext, salt, nonce, KDF params, format version leave the device.
3. ✅ Restore requires owner authentication (bridge Bearer secret) **and**
   successful local password verification (AEAD unwrap); restore completes
   before vault sync/setup finishes. Failed restore writes nothing and
   **never** mints a replacement key.
4. ✅ Existing-remote-vault detection before key generation (setup probe);
   explicit "create anyway" override only.
5. ✅ Optional user-held recovery key as secondary/emergency path.
6. ✅ Backward compatible: local PBKDF2 format, payload/metadata crypto, and
   server file formats unchanged; old files decrypt with the restored key.
7. ✅ **[delta] Dedicated backend record (done):** `vault_key_backup`
   single-owner record is authoritative; Telegram copy is best-effort on
   write and a read fallback (covers pre-record envelopes and DB loss).
   *Rationale:* spec requirement + restore must not depend on Telegram
   channel configuration; channel copy survives DB loss.
8. ✅ **[delta] Transactional migration (done):** server rotation is one
   transaction (current→previous, version+1; identical re-upload rotates
   nothing); `/previous[/blob]` endpoints added; both restore paths roll
   back to the previous envelope when the newest won't unwrap.
9. ✅ Honest limitation surfaced in UI copy: files sealed under a destroyed
   key (earlier reinstalls, other devices) are unrecoverable; nothing is
   deleted or re-encrypted during migration.
10. Tests required: ✅ reinstall restore (JVM legacy-decryption test),
    ✅ wrong passwords, ✅ password changes (rewrap), ✅ interrupted
    migration shapes (recovery-only → completed), ✅ old-file decryption;
    ⏳ server tests for the dedicated record (with item 7).

### B. Authentication-state reliability (same Phase 1)

1. ✅ Explicit phases: INITIALIZING / LOCKED / SETUP_REQUIRED /
   RECOVERY_REQUIRED / UNLOCKED / ERROR.
2. ✅ Never treat unreadable/unloaded storage as a new account: polled
   presence, stable-ABSENT rule, ERROR+retry state, no setup offer.
3. ✅ Wrapped-key saves use `commit()` (no apply()-loss window after setup).
4. ✅ Regression tests for delayed/failed storage reads (`AuthPhasePolicyTest`).
5. ⏳ Runtime item: cold-start/restart/background/config-change matrix on a
   real device (see checklist) — BLOCKED in sandbox.

### C. Deferred (unchanged, after A+B): §2 bottom-nav/Downloads tab, §3 transfer
engine (≤10+≤10), §4 quality selection, §5 gallery premium, §6 file
management/discovery, §7 core fixes B1–B5/S4 (thumbnails, split reassembly,
multi-channel streaming, sync pagination, schema drift, integrity tags).

---

## Phase plan (merged)

### Phase 1 — Core stability, auth state & key recovery — **AUTOMATED CHECKS PASSED / RUNTIME VERIFICATION PENDING**
Auth-phase machine ✅ (`7fb65b1`, CI 51789584290). Dedicated backend record +
transactional rotation ✅ (`89a50fc`, backend CI 51791083897 after the
`d565884` test-isolation fix; Android CI success at `89a50fc`; memory store
fully tested, Postgres path unexercised — no DATABASE_URL in sandbox).
Automated completion gate passed. Runtime reinstall/cold-start
verification: PENDING (no device/emulator/Telegram in sandbox).

### Phase 2 — Core storage reliability — IN PROGRESS (under cloud-first Phase 1)
✅ B1 thumbnail GCM path · ✅ B4 sync pagination (complete snapshot or
nothing; trashed preserved) · ✅ stable pagination ordering (all stores) ·
✅ reconcile liveness hardening (presence, not media shape) · ✅ batched
name restore + resume refresh. Remaining: B2 >1.9 GB split send +
reassembly · B3 channel-aware streaming (stop deleting rows on lookup
miss) · schema drift (boot DDL vs `schema.sql`) · B5/S4 payload integrity.
Gate: regression tests per defect + builds green.

### Phase 3 — Transfers & Downloads tab — PLANNED
Bottom nav: remove Settings/Lock (top-bar icons on Home instead), add
Downloads. Persistent transfer engine ≤10 up + ≤10 down, independent
progress/cancel/retry, duplicate prevention, WorkManager-backed,
resume-after-unlock only (never weaken encryption for unattended resume).
Gate: concurrency/cancel/retry/restore tests.

### Phase 4 — Quality selection — PLANNED
Low/Medium/High/Original for image/video; Original = source bytes;
transcoding only as explicit download/export op; never overwrite stored
original; size estimates; Settings default. Gate: byte-preservation tests.

### Phase 5 — Gallery & media experience — PLANNED
Thumbnail grid (correct GCM format), lazy load + pagination, memory/disk
cache, timeline grouping, full-screen viewer, seekable encrypted video,
PiP, audio player, document previews, error/empty states, accessibility.

### Phase 6 — Advanced file management & discovery — PLANNED
Folders/subfolders, rename/move/copy, multi-select/bulk, grid/list,
sorting, global search, favorites/pinned/recent, large-file finder,
duplicate detection (never auto-delete), categories, recycle bin + retention,
storage analytics. Preserve IDs/Telegram refs/metadata across ops.

### Phase 7 — Security & privacy hardening — PLANNED
Biometric polish, auto-lock timer, screenshot protection option, folder
protection, device/session management + revocation, recovery-readiness
indicator, clipboard clearing, TLS verification fix (S3:
`rejectUnauthorized:false` must go), CORS restriction (S6), rate limiting,
log redaction, release-signing readiness (S7). No multi-user anything.

### Phase 8 — Personalization, smart backup & onboarding — PLANNED
Camera auto-backup (Wi-Fi-only option, dedupe, history), grid/list +
thumbnail-size prefs, custom accents, Home customization, layouts,
diagnostics; onboarding/recovery checklist, storage-health dashboard,
post-update compatibility checks. System/Light/Dark preserved.

### Phase 9 — Dedicated web client — PLANNED
Separate from the Three.js showroom (untouched). Single-owner auth,
browser-side crypto (WebCrypto limitations documented), browse/search,
upload/download, previews/streaming, favorites/recent, sync, themes,
session revocation. Gate: web build + types + security/backend tests.

### Phase 10 — Optimization, stability & release preparation — PLANNED
Incremental sync, query/index efficiency, streaming over buffering,
thumbnail caching, leak/lifecycle pass, retry/timeout tuning, consistency
checks + diagnostics, accessibility, APK/dependency review, deployment
readiness. No production publish or destructive DB ops without authorization.

*Ultimate-mission Phase 11 (onboarding/finishing) folds into Phase 8;
Phase 12 (testing) runs continuously per-phase plus a final full-matrix
pass in Phase 10. See `RUNTIME_VALIDATION_CHECKLIST.md`.*

## Standing blockers / deployment notes

- Render Blueprint pinned to `arena/a06d99f3-100` ≠ this branch — bridge
  deploys will not include `/key-backup` until the pin is updated. App
  degrades gracefully (backup warning), restore needs the new route live.
- Sandbox has no JDK/Android SDK/emulator/device/Telegram credentials:
  Android evidence = JVM unit tests + GitHub Actions builds only.
