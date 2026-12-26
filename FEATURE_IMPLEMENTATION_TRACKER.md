# TELEVAULT — Feature Implementation Tracker

Deduplicated feature list merged from both roadmaps (~150 proposals → grouped
below; duplicates merged, unique items preserved). Statuses:
PLANNED · IN PROGRESS · IMPLEMENTED · TESTED LOCALLY · CI VERIFIED ·
RUNTIME VERIFIED · BLOCKED · DEFERRED.

Last updated: 2026-12-25 · Branch `arena/6a310c89-100` @ master-expansion batch (`88f5bc1`–`0923f30`) on top of TELEVAULT transformation (`7e088a2`–`c0ae288`) and the v2/multipart/cursor-sync batch (`2b538fe`–`bed1a5e`).

## Shipped & verified (automated)

| Feature | Status | Evidence |
|---|---|---|
| Material 3 flat theme, System/Light/Dark | CI VERIFIED | `ddd85cb`, CI success, theme/contrast JVM tests |
| Upload crash-safety (expired URI grants, provider failures) | CI VERIFIED | `2441b69`, `UploadResolveTest` ×8 |
| Encrypted index backup/restore (metaKey) | CI VERIFIED | pre-existing; `backup.test.js` green |
| Remote master-key envelope (Argon2id + AES-256-GCM, versioned) | CI VERIFIED | `67de951`+fixes; `MasterKeyBackupTest`; server 166/166 |
| Reinstall restore by password / recovery key | CI VERIFIED (automated) | JVM legacy-decryption test; device: RUNTIME PENDING |
| Setup guard (existing-vault probe, no silent new key) | CI VERIFIED (automated) | code + JVM/unit coverage; device: PENDING |
| PIN-change rewrap of same master key (local + remote) | CI VERIFIED (automated) | `rewrapPassword` tests |
| Auth phases + polled presence + `commit()` key saves | CI VERIFIED (automated) | `7fb65b1`, CI 51789584290; `AuthPhasePolicyTest` ×6; device: PENDING |
| Dedicated `vault_key_backup` record, transactional rotation, `/previous` rollback endpoints, client rollback-to-previous | CI VERIFIED (automated) | `89a50fc`/`d565884`; backend CI 51791083897 (172/172), Android CI success; Postgres path unexercised locally |
| Optional recovery key (Settings, shown once) | CI VERIFIED (automated) | create/rotate/restore paths unit-tested |
| Three-tab navigation Home/Upload/Download; Settings/Lock/Music via Home | CI VERIFIED (automated) | `7e088a2`, CI `51802493643`; device: PENDING |
| Download center: SAF destination picker, overall progress, history sections | CI VERIFIED (automated) | `7e088a2`; SAF write path device: PENDING |
| Home library sections Files/Favorites/Recent + storage strip + last sync | CI VERIFIED (automated) | `7e088a2`/`3f7c35b`; favorites = reserved tag, no schema change |
| Continue Watching/Listening (encrypted positions store, codec tested) | CI VERIFIED (automated) | `6e7aea7`; `PlaybackPositionsCodecTest` ×5; resume UX device: PENDING |
| Liquid player backdrop (async dominant colour, reduced-motion aware) + speed chip | CI VERIFIED (automated) | `6e7aea7`; visual device: PENDING |
| Typed upload pickers (Photos/Videos/Audio/Documents/Folder/All) | CI VERIFIED (automated) | `6e7aea7`/`3f7c35b`; system picker behaviour device: PENDING |
| Photo paging + slideshow + double-tap zoom; recycle-on-load | CI VERIFIED (automated) | `80eae7a`; device: PENDING |
| Live transfer concurrency 1–10 (DynamicSemaphore) | CI VERIFIED (automated) | `14f6254`; `DynamicSemaphoreTest` ×3 |
| Video PiP + launcher shortcuts to tabs | CI VERIFIED (automated) | `2b46c4a` (+ string-resource fix `c0ae288`); device: PENDING |
| Recently opened row (viewer-recorded, ids only) | CI VERIFIED (automated) | `c0ae288`; device: PENDING |
| Mini-player swipe gestures (prev/next/expand) | CI VERIFIED (automated) | `3f7c35b`; device: PENDING |
| Dialog-window screenshot protection (`FLAG_SECURE` on Compose dialogs) | CI VERIFIED (automated) | `cac1ec6` in CI `51827025315`; device: PENDING |
| Liquid sign-in UI + auth abstraction (mock/Firebase providers, gated off) | CI VERIFIED (automated) | `64d7d21`+`b9a25c5`+`65e7d86`, CI `51827025315`; preview via Settings; live Firebase: BLOCKED on owner console setup |
| Backend Firebase account auth + TELEVAULT sessions (gated off) | CI VERIFIED (automated) | `35c2397`, backend CI `51828260943`; server 217/217; ownership enforcement on vault routes: DEFERRED (Batch 2b/3) |
| Fixed project debug signing + single application ID | CI VERIFIED (automated) | Committed `aegisvault/android/debug.keystore` (debug-only, fingerprints in `FIREBASE_SETUP.md`) so local/CI builds share one certificate; `.debug` applicationIdSuffix dropped; release intentionally unsigned until a real release keystore exists. CI `51923119565` green (incl. gated-retry test de-flake `fd1e57e`); device: PENDING |
| Real Firebase auth wiring: backend sessions + transitional vault auth (Batch 3) | CI VERIFIED (automated) | Client exchanges Firebase ID tokens at `POST /auth/session`, stores access+refresh (Keystore-backed v2), refresh-rotates on restore, revokes on sign-out, prefers session tokens w/ legacy-secret fallback; bridge dual-accepts secret/session while `AUTH_REQUIRED=false` and refuses unverified-email sessions (`403 EMAIL_NOT_VERIFIED`). Server 219/219, backend CI `51928097479` + rerun `51930411359`, Android CI `51928311316` (incl. `AuthViewModelBackendTest` + `AuthSessionStoreTest` v2). `google-services.json` now in repo (project `televault-2505e`, package `com.aegisvault.app`, OAuth type-1 cert hash = debug keystore SHA-1) and CI `51929894273` verifies Firebase resources inside the APK + signer SHA-256 matches committed keystore — real-provider build, not mock. Still PENDING: live Google Sign-In on device (owner), Render deploy of merged branch, per-item owner backfill before `AUTH_REQUIRED=true` |

Exact counts will be replaced by CI-verified numbers after the auth-phase
commit's runs complete; do not treat this file as runtime evidence.

## Phase 1 — remaining

| Feature | Status | Notes |
|---|---|---|
| Dedicated backend record for key backup (`vault_key_backup`) | CI VERIFIED (automated) | `89a50fc`; Telegram copy kept as fallback |
| Transactional migration w/ previous-version retention | CI VERIFIED (automated) | single-tx rotation; identical re-upload rotates nothing |
| Cold-start/background/config-change auth matrix | BLOCKED | Needs device/emulator |

## Phase 2 — storage reliability (B1–B5, S4)

| Feature | Status |
|---|---|
| Thumbnail GCM decrypt on display (B1) | IMPLEMENTED | cloud-first Phase 1; `ThumbnailCryptoTest` ×4 |
| Large-file split send + metadata fields (B2) | CI VERIFIED | `873418e`: wire `part_index`/`total_parts` (pair-validated, persisted by all stores; Supabase conditional insert) + shared `groupId` in encrypted metadata; backend CI `51793695593`, APK CI `51793695653` |
| Split reassembly in download (B2) | CI VERIFIED | `873418e`: fail-closed `SplitGroups` resolver, sequential per-part CTR decrypt (`downloadParts`), wired in DownloadViewModel + TransferWorker; `SplitGroupsTest` x9, `MetadataCodecTest` x2 |
| Split playback in player/viewer (B2 remainder) | CI VERIFIED | v2 batch `2b538fe`: logical multipart plaintext concatenation across independently-decrypted parts (per-part legacy IV / per-segment v2 nonce) in EncryptedStreamDataSource, viewer, DocumentsProvider, picker, downloader; APK CI `51808338571` |
| Channel-aware streaming; stop row deletion on lookup miss (B3) | CI VERIFIED | `873418e`: item channel resolved for `/stream` + describe; miss answers 410 and keeps the row (reconcile owns deletion); http + reconcile regression tests |
| Sync pagination >500 (B4) + non-destructive replace | IMPLEMENTED | complete-snapshot-or-nothing; `SyncPaginationTest` ×5; trash preserved |
| Stable pagination ordering (created_at, id) all stores | IMPLEMENTED | server tests incl. `storeOrdering` ×2 |
| Batched name-restore + resume refresh + locked-sync guard | IMPLEMENTED | `NameRestorePlanTest` ×3 |
| Bounded artwork/preview caches + Coil disk cap | CI VERIFIED | `e92af35`: artwork 32MB/7d + previews 64MB/7d enforced on write; Coil pinned to 64MB (was framework-default 2% of storage); APK CI `51794716495` incl. `testDebugUnitTest` |
| Startup cache/spool sweeper (cloud-first Phase 2) | CI VERIFIED | `e92af35`: `CacheSweeper` at process start clears crash-stranded upload/PDF/share spools, `.part` temps, root strays; `incoming_drive` left to its watcher; `DirEvictionTest` x7 + `CacheSweeperTest` x2 |
| Schema drift reconciliation (boot DDL vs schema.sql) | PLANNED | `part_index`/`total_parts` now in schema.sql (+ idempotent ALTERs); full drift audit still pending |
| Payload integrity verification (B5/S4) | CI VERIFIED (v2) | Authenticated v2 segments (AES-256-GCM, header-bound AAD) verify before plaintext release (`AuthenticatedPayloadTest`); legacy CTR payloads remain unverifiable by design and read forever |
| Legacy-file compatibility + corruption errors | PLANNED |

## Phase 3 — transfers

| Feature | Status |
|---|---|
| Bottom nav: Home/Upload/Download tabs; Settings+Lock in Home top bar | CI VERIFIED | cloud-first Phase 6 (`7e088a2`); supersedes Downloads-only tab plan |
| Persistent engine ≤10 up / ≤10 down, queue beyond cap | CI VERIFIED | both sides app-scope (`UploadEngine` `346369e`; `DownloadEngine` `757e9fa`, fixed `5c46ac4`; APK CI `51799242139`): 3 permits default / 10 cap, large uploads serialized, queue beyond cap, FGS notifications, in-flight dedup both directions |
| Per-transfer progress %, speed, ETA, cancel, retry, pause/resume | CI VERIFIED | both directions (`51799242139`): gate holds (incl. `VaultDownloader.pump`), CANCELLED ≠ FAILED, timeline chips + banner pause/resume, tracker-smoothed speed/ETA on timeline and banners; `UploadTrackerTest` x6, `DownloadEngineTest` x7 |
| Duplicate-transfer prevention; restart-safe intent (resume post-unlock) | CI VERIFIED | engine key dedup both directions + SHA skip at pick; Room v6 `transfer_intents` persisted at enqueue, retired on terminal outcomes, re-queued on unlock (uploads by URI — expired grants fail visibly; downloads by item id); resumable sessions resume mid-file (below) |
| Wi-Fi-only / charging-only / bandwidth preferences | CI VERIFIED | `91e7d3f`: live gate policy (holds in place like pause) + reservation `RateLimiter` (rate read per chunk, Settings applies mid-transfer) + WorkManager charging/network constraints; `RateLimiterTest` x7, `TransferConstraintsTest` x4, gate policy tests |
| Completed/failed history, empty/error states | CI VERIFIED | Room v6 `transfer_history` (both directions, capped 100, names/errors purged on lock with vault titles), rehydrated into both trackers on unlock; terminal transitions sink exactly once (`UploadTrackerTest`) |
| Resumable upload protocol (server + client) | CI VERIFIED | server `c1c6a08` (`/uploads/sessions`, 9 tests, suite 188/188, backend CI `51798732859`): offset-addressed chunks, idempotent re-sends, status resync, exact-size complete gate, TTL expiry -> fresh session; client `5c46ac4`: CTR-seeked 4 MiB chunks for whole + split uploads, session pointers persisted in intents, 404-init fallback to single-shot for older bridges; `AesCtrEngineRangeTest` x4. Runtime round-trip on a device still PENDING |

## Phase 4 — quality

| Feature | Status |
|---|---|
| Low/Medium/High transfer modes | DEFERRED — removed by cloud-first mission (original quality only, both directions) |
| Original preserved byte-exact (only mode) | IMPLEMENTED | CTR is byte-preserving by construction; range-encryption round-trip tests (`AesCtrEngineRangeTest`) + split reassembly tests cover the seams; device round-trip still RUNTIME PENDING |

## Phase 5 — gallery/media

Thumbnail grid + correct thumbnail crypto · lazy load/pagination ·
memory+disk cache · thumb-size config · timeline grouping · immersive
viewer + swipe + pinch zoom · seekable encrypted video · PiP · background
audio + artwork · PDF/document previews · skeletons/empty/error states ·
accessibility. **All PLANNED.**

## Phase 6 — file management & discovery

Folders/subfolders · rename/move/copy/delete · multi-select + bulk/batch
rename · drag-and-drop (where supported) · sorting · global + advanced
search · custom tags · favorites/pinned/recent · smart folders · large-file
finder · duplicate detection (flag-only) · similar-image (feasible subset) ·
auto-categories · recycle bin + retention config · storage analytics ·
file properties/encryption info · version history (where architecture
permits). **All PLANNED.**

## Phase 7 — security hardening

Biometric polish · auto-lock timer config · screenshot protection ·
folder protection · device management + session revocation · security
activity history · recovery-readiness indicator · irreversible-action
warnings · clipboard clearing · TLS verification fix **S3** · CORS
restriction **S6** · rate limiting · input validation · log redaction ·
release-signing readiness **S7** · dependency audit. **All PLANNED.**
(Explicitly out of scope: public registration, subscriptions, multi-user.)

## Phase 8 — personalization, backup, onboarding

Camera auto-backup · selectable folders · Wi-Fi-only · dedupe · backup
history · grid/list + thumbnail-size prefs · custom accents · Home
customization · compact/comfortable layouts · diagnostics · onboarding +
recovery checklist · storage-health dashboard · transfer stats ·
post-update compatibility checks · changelog screen. **All PLANNED.**

## Phase 9 — web client — REMOVED by cloud-first mission (Android-only)

| Feature | Status |
|---|---|
| Entire web client | DEFERRED — explicitly out of scope; do not implement |

## Phase 9 (former) — web client (superseded)

Single-owner auth · browser key recovery (WebCrypto) · browse/search ·
upload/download + progress · thumbnails/previews/streaming · favorites/
recent · file ops · dashboard · cross-device sync · session revocation ·
responsive + themes · keyboard accessibility. **All PLANNED.**
(Showroom at repo root is unrelated and untouched.)

## Phase 10 — optimization & release prep

Incremental sync · query/index tuning · streaming · cache tuning · leak &
lifecycle pass · retry/timeout tuning · consistency checks & diagnostics ·
accessibility pass · Android/web compat review · deployment docs ·
APK/dependency review · full-matrix final test pass. **All PLANNED.**
No production publish / destructive DB ops without explicit authorization.

## Master expansion (12-phase TELEVAULT spec) — 2026-12-25 batch

Audit-first pass over the spec, then bounded batches. Every row below is
CI VERIFIED (automated) unless marked; device/runtime verification remains
PENDING for all of them (see RUNTIME_VALIDATION_CHECKLIST.md). Server suite
200/200 locally; backend CI `51814412591` latest green.

Shipped this batch:

| Spec item | Status | Evidence |
|---|---|---|
| Canonical server stats shape (Phase 10/11) | CI VERIFIED | `88f5bc1`: all three stores return `{items, totalBytes, bytes(alias), byCategory, trashed}`, live rows only; postgres + file-store parity tests |
| Pinned files (Phase 4) | CI VERIFIED | `88f5bc1`: reserved encrypted tag `pinned` (same mechanism as favorites) — pin action, Pinned filter chip, Pinned Home section, stats count |
| Sleep timer (Phase 1) | CI VERIFIED | `4f62fbd`: Off/15/30/45/60 cycle in PlaybackController, disarmed on auto-lock stop |
| Bulk rename (Phase 4) | CI VERIFIED | `96ddd49`+`80f1550`: prefix rename for multi-select via existing renameItem path; find/replace deliberately not offered (unpredictable) |
| Saved searches (Phase 4) | CI VERIFIED | `d4e6895`: capped 8, encrypted prefs, Save chip + IME-search save + chip row apply/remove |
| Resumable producer guard (integrity) | CI VERIFIED | `d4fa349`: server-stored producer fingerprint (format+fileNonce+part), checked before appending to a restored session; legacy sessions restart cleanly; server round-trip test |
| Audio/subtitle track pickers (Phase 2) | CI VERIFIED | `52e9a33`+`a2d8f18`: TrackSelectionParameters overrides preserving the other renderer, TEXT off switch, shown only when the container has the tracks |
| Frame stepping (Phase 2) | CI VERIFIED | `a2d8f18`: pause + seek ±33 ms (media3 1.5.1 exposes no resolvable frame-step API) |
| Video screenshots (Phase 2) | CI VERIFIED | TextureView-backed PlayerView (XML `surface_type`), PNG to Pictures/AegisVault, IS_PENDING on API 29+ |
| Smart queue (Phase 1) | CI VERIFIED | `6b48f19`: same artist+album → artist → album → rest (each shuffled), current position preserved |
| A-B repeat (Phase 1) | CI VERIFIED | `6b48f19`: one-button cycle via 200 ms ticker; clears on track change/stop |
| Quick Settings tile (Phase 8) | CI VERIFIED | `9048826`: lock-state glance only; tap routes to MainActivity unlock flow; never unlocks |
| Home widget (Phase 8) | CI VERIFIED | `9048826`: title (stealth-aware) + lock state, no metadata; pushed on lock transitions |
| Pinned folders (Phase 4) | CI VERIFIED | `9939246`+`0923f30`: device-local pin list, sheet sorts pinned first, Home chips |

Already present before this audit (verified in code, not re-implemented):
platform Equalizer/BassBoost (`AudioEffects`), waveform visualizer,
`FLAG_SECURE` screenshot protection (`ScreenGuard`), speed controls, PiP,
mini-player swipes, photo paging/slideshow/zoom, v2 authenticated payloads,
logical multipart streaming, cursor sync (`GET /items/changes`), offline
metadata-patch retry, channel-scoped Telegram addressing.

Deferred — with reasons (not silently dropped):

| Item | Why deferred |
|---|---|
| Crossfade (Phase 1) | True crossfade needs a second decoder/player; a single-player volume dip would be mislabeled. Needs a device-validated dual-player design. |
| Copy-to-folder / duplicate-file operation (Phase 4) | Requires a decrypt→temp→re-encrypt→re-upload pipeline whose failure modes (lock mid-copy, engine interaction, duplicate-probe interplay) cannot be validated without a device. Shipping it half-wired risks silent data loss, which is worse than absent. Device-validated batch. |
| Archive browse/extract/create (Phase 4) | Same pipeline class as copy-to-folder (decrypt to temp, zip handling, extract to MediaStore). Deferred with it. |
| Floating lyrics overlay (Phase 1) | Needs SYSTEM_ALERT_WINDOW + service plumbing and device validation of overlay behavior over the lock screen. Synced .lrc display in-player already ships. |
| Mirroring / casting (Phase 2) | Stream URLs require the bearer credential. Handing them to a TV/cast receiver would expose credentials and channel addressing — kept disabled per the spec's own safety rule. |
| Chapters (Phase 2) | Container chapter metadata is sparse and extractor-dependent; no honest UI without real-device samples to validate against. |
| Automatic word-synced lyrics via cloud AI | Spec: "Coming Soon" only, architecture prep only, no cloud transcription. .lrc sync already works; nothing owed. |

## Known limitations (honest, permanent unless noted)

- Files sealed under a destroyed master key (pre-backup reinstalls, other
  devices) are **unrecoverable** — by design; never fabricated around.
- Password-wrap recovery strength is bounded by PIN entropy; Argon2id cost
  is the brake. Recovery key removes the bound; guard it like a seed phrase.
- Shared Bearer secret = total access (S1) — accepted single-owner model,
  hardening tracked in Phase 7.
- Bridge deploy: `render.yaml` pins branch `arena/6a310c89-100` (service `aegisvault-bridge`, https://one00-hrzf.onrender.com). The owner must trigger Manual Deploy in the Render dashboard after each server batch — as of this writing the latest server changes (stats parity, producer guard) are **not live** until that deploy happens.
- Legacy CTR payloads have no integrity verification (by design, forever); v2 payloads verify before release.

## 2026-12-26 — Incident: unattended trash purge + hardening

At 10:25:53Z an automated `POST /items/trash/purge` call permanently deleted
11 long-trashed items **and their Telegram blobs** (tombstones 10:25:53–10:26:08Z
in `vault_items`/`vault_tombstones`, og-host). No scheduler exists in server or
app code, `render.yaml` defines no cron, and the owner did not touch Trash —
the caller must have held the app secret (e.g. an external cron added outside
the blueprint). The Firebase merge was not involved: purge/reconcile paths are
unchanged by it, and with 0 `vault_accounts` rows all traffic used the legacy
bearer fallback (`AUTH_REQUIRED=false`, untouched). Telegram-side deletion is
permanent; a DB-tracked index backup does not exist (`server_backups` = 0
rows), so recovery means re-uploading originals held outside Telegram. Master
key intact (`vault_key_backup` row present); vault healthy (new upload
10:28:25Z succeeded).

Hardening shipped with this entry:

- **Purge is two-step:** `?dryRun=1` returns the count and deletes nothing;
  the real call must echo it in `x-purge-confirm-count` or it is refused
  (`409 PURGE_CONFIRMATION_REQUIRED`). Empty trash stays a no-op. The app's
  Empty trash now performs both steps; older APKs fail safe (409, rows kept).
  Any external cron must adopt dryRun→confirm or it stops purging (intended).
- **Reconcile quorum:** refuses bulk removal when most items look deleted
  (>50% and >3 items) with `409 RECONCILE_REFUSED`, unless `?force=1`
  (operator-only; the app never sends it). The all-gone refusal is unconditional.
- Error-details whitelist now exposes `count`/`checked`/`missing`.
- Server tests 225/225 (6 new guard tests in `trash.test.js`/`reconcile.test.js`).

## 2026-12-26 — Profile & Analytics dashboard + owner-migration groundwork

Shipped on `arena/26202a43-100` (server commit `66d503e` + Android commits
on top). Bottom navigation is unchanged (Home / Upload / Download); a
circular profile avatar in the Home header opens the new Profile dashboard
(route `profile`, also linked from Settings → account section). Existing
Settings account/security controls were preserved, not replaced.

- **Profile**: provider photo or initials avatar, display name (editable via
  Firebase `updateProfile`; mock provider equivalent), email, provider
  labels (Google/Email), verification pill, account created + last sign-in
  (Firebase metadata, bridge `/auth/me` fallback), account status. No
  tokens/secrets rendered anywhere.
- **Storage analytics** (local Room projection, indexed columns only; no
  file contents read): logical file count (split parts folded into one
  file), original vs encrypted bytes kept distinct (whole-file plaintext
  via `total_plain_size_bytes`/segment sums vs stored ciphertext =
  Telegram blob bytes, thumbnails excluded and footnoted), by-category and
  by-folder breakdowns, largest files, recent uploads/modifications, trash
  usage, and the bridge `quota_bytes` when configured (null quota reads
  "No quota is set").
- **Transfer analytics**: Day/Week/Month/Year/Custom (Material3 date-range
  picker) over the existing `transfer_history` rows — uploaded/downloaded
  bytes, DONE/FAILED/DUPLICATE/CANCELLED outcomes, DONE/(DONE+FAILED)
  success rate, avg/peak speeds derived only from finished transfers with
  positive duration, adaptive buckets (hourly/daily/weekly/monthly, zero-filled),
  per-type breakdown via vault-item category join, queued/resumable counts
  from `transfer_intents`, and a privacy "clear history" action. Empty
  ranges render "No data available" with null metrics — nothing fabricated.
- **Security & devices**: bridge device sessions (`GET /auth/devices` with
  the requesting session flagged current, `DELETE /auth/devices/:id`,
  `POST /auth/devices/revoke-others` — all account-scoped, foreign ids are
  404s), current-device indicator, last-active times, email-verification
  status, biometric-unlock toggle (existing setting), master-key recovery
  envelope status (existing key-backup probe), and password change with
  reauthentication (Firebase) shown only for password-provider accounts.
- **Personalization**: display-name edit, accent-color override (persisted
  packed ARGB in SecureSettings, applied in `AegisVaultTheme`; 0 = palette
  default), theme mode (same hoisted state as Settings), notification
  status + deep link to system settings, analytics default range persisted
  (`analytics_range_v1`), replay-onboarding (existing flow).
- **Server**: `AccountStore.getSessionById`/`revokeOtherSessions` (memory +
  Postgres), device revoke endpoints, `publicAccount` gains
  status/quotaBytes/lastLoginAt (recovery-envelope fields still excluded),
  `vault_items.owner_id` nullable column + index in both bootstraps, and
  `scripts/owner-migration.mjs` — dry-run default, apply only with explicit
  `--owner-uid` + `--confirm-count` echoed from the reviewed report, single
  transaction with drift rollback. Runbook + readiness gates:
  `docs/AUTH_OWNER_MIGRATION.md`. **`AUTH_REQUIRED` remains `false`** —
  verdict NOT READY until owner identity, migration apply, DB persistence
  probe, and live device checks pass (see runbook table).
- Tests: server 229/229 (4 new device/profile cases); Android JVM
  `ProfileAnalyticsTest` pins split-folding, trash separation, bucketing,
  speed/rate derivation and empty-data nulls.
- Privacy: analytics are computed on-device from existing metadata plus
  the account's own bridge endpoints. No trackers, ads, AI services, or
  new telemetry; `owner_id` DDL is additive and filters nothing yet.

## Delayed optional App Lock (2026-12-26, `eb313e0` + `2b1a0ab`)

- Separate optional entry layer in front of the vault PIN unlock:
  PBKDF2-HMAC-SHA256 verifier record (100k iterations, random 16-byte
  salt) stored in SecureSettings/EncryptedSharedPreferences. Never
  plaintext; never wraps or derives the vault master key; fully
  independent of Firebase credentials and the vault PIN. Forgetting it
  cannot require key regeneration — manage mode re-creates the record
  after a vault-PIN unlock.
- One-time invitation: bottom sheet ("Protect your private space." /
  "Set up App Lock" / "Maybe later") after 60s of *eligible* foreground
  Home use — signed in, vault unlocked, on Home, nothing playing, no
  other dialog open. Banked time pauses when eligibility ends or the
  app backgrounds (lifecycle observer); the shown flag persists in
  SecureSettings so it fires exactly once. Dismissal leaves only a
  gentle, dismissible reminder card in Profile > Security & devices;
  setup remains available there at any time.
- Setup wizard: create PIN (6-12 digits, matching vault PIN rules) ->
  confirm -> biometric offers (fingerprint when hardware present;
  strong face when a strong biometric is enrolled without a fingerprint
  sensor — Android cannot distinguish sensor types via
  canAuthenticate) with an optional on-device test prompt -> auto-lock
  timeout (0s/30s/1m/5m/never, wired into the existing
  AutoLockController grace) -> confirmation summary. Manage mode:
  current-PIN verification (same exponential lockout backoff as the
  gate: 30s doubling from the 5th failure, capped at 15m) before
  change or removal. No silent reset or key-regeneration path exists.
- Entry gate at cold start when configured (per-process pass),
  BiometricPrompt STRONG|DEVICE_CREDENTIAL via the existing
  BiometricGate. Existing accounts/vaults are untouched: installs
  without a record see no gate and no behaviour change beyond the
  one-time invitation.
- Verified by CI unit tests (verifier round-trip/salt/format,
  malformed-record fail-closed, backoff curve, timeout mapping,
  accumulator banking/pausing, invite decision matrix) and a green
  debug APK build (asset 946037087). Real-device checks still pending:
  first-launch 60s timing feel, background/recreation behaviour,
  actual fingerprint/face prompts, and visual QA (no device/emulator
  in the build environment).

## Session-expiry hardening (2026-12-26, `7e4413f` + `ac98918`)

Root causes found by audit (the "Session expired" screen and the bearer
401s were the same underlying failures seen from two sides):

1. **Refresh-rotation reuse revoked everything (server).** Any replay of
   a retired refresh token revoked all sessions. A refresh whose
   response was lost to a Render cold-start timeout, or any duplicate
   concurrent refresh, therefore destroyed a healthy session family.
   Fixed with a per-token reuse grace window (60s default,
   `AUTH_REFRESH_REUSE_GRACE_SEC`; bounded ring of retired hashes with
   retirement timestamps; immediate-predecessor replay after the window
   still revokes all) and compare-and-swap rotation so concurrent
   refreshes re-read and re-decide instead of clobbering each other.
2. **Transient failures were classified as expiry (client restore).**
   Bridge asleep/offline/timeout during restore produced the
   "Your session expired" Login routing. Failures are now classified
   (`BackendAuthException.isTransient`): restore retries with backoff;
   still-unreachable lifts the gate on the verified Firebase identity
   with the stored session untouched; only a definitive 401 from both
   refresh and exchange clears the session and routes to Login.
3. **No mid-session renewal (client request path).** `vaultBearer()`
   silently swapped an expired access token for the legacy secret,
   which breaks every vault call once `AUTH_REQUIRED=true`. It now
   presents the stored backend token even just past expiry, and an
   OkHttp `Authenticator` renews single-flight and retries the original
   request once on 401 (auth endpoints excluded). Renewal itself is
   Mutex single-flight with a generation guard: sign-out mid-refresh
   discards the result. `freshAccessToken()` renews proactively inside
   a 60s skew window; Profile device management uses it.
4. **Diagnosability:** `/health` now reports the sanitized
   account-store kind. `memory` there means `DATABASE_URL` is unset on
   Render and sessions die on every restart — the one owner-side check
   still outstanding (needs the legacy secret to call `/health`; no
   credential values belong in logs or chat).

Preserved: Firebase sign-in/exchange, Keystore-backed client storage
(EncryptedSharedPreferences via SecureSettings), opaque hashed server
tokens, ownership checks, `AUTH_REQUIRED` semantics, App Lock fully
separate from sessions. Verified: server 237/237 locally (incl.
clock-injected expiry/grace/concurrency/restart tests in
`sessionRenewal.test.js`), Android CI green incl. six new renewal
tests (transient restore, unreachable-bridge restore, genuine
revocation, 10-way concurrent single-flight, sign-out mid-refresh,
skew renewal), APK asset 946083049. Still pending: merge/deploy of the
server change to Render, owner `/health` store-kind check, and
on-device cold-start behaviour.

## Deployment verification of session fixes (2026-12-26)

- **Lineage proof:** `render.yaml` named `arena/a06d99f3-100`, but that
  branch has unrelated history (no merge base) and its tree lacks
  `/auth/devices`. A sanitized live probe (temporary workflow, removed
  in #9) showed `GET /auth/devices -> 401` on the live bridge, proving
  Render tracks the `arena/6a310c89-100` lineage. PR #8 merged this
  branch into `arena/6a310c89-100` (merge `8976078`, 11:39:40Z);
  `7e4413f` and `ac98918` verified as ancestors; post-merge backend +
  Android CI on the deployment branch green (APK asset 946138963).
  `render.yaml` branch aligned to `arena/6a310c89-100`.
- **Render redeploy not yet observed:** `/ping` process start remained
  11:32:17Z through 11:54Z (pre-merge), so as of writing the service
  had not restarted onto `8976078`. Owner: confirm in the Render
  dashboard that the tracked branch is `arena/6a310c89-100` with
  auto-deploy on (or trigger a manual deploy), then confirm start
  time >= 11:39:40Z.
- **Blocked on owner credentials (not verified, do not claim):**
  `DATABASE_URL` presence / `/health` `checks.accountStore ==
  "postgres"` (needs the legacy secret or a session token), the
  authenticated login/refresh/metadata/persistence-after-restart
  smoke (needs a real Firebase ID token + a dashboard restart), and
  the `AUTH_REQUIRED` env value (runbook verdict remains NOT READY
  pending owner-migration gates; flipping it true before the
  migration would lock out legacy-secret clients).

## Live schema migration failure fix (2026-12-26, PR #11 -> `8e7aae3`)

- **Root cause:** embedded `SCHEMA_SQL` created indexes over newer
  columns (`idx_vault_items_owner` on `owner_id`, composite on
  `channel_id`, `is_trashed`, ...) BEFORE the
  `ALTER TABLE ... ADD COLUMN IF NOT EXISTS` statements. On the live
  Supabase table (created by an older build) `CREATE TABLE IF NOT
  EXISTS` was a no-op, so the owner index died with 42703, `migrate()`
  threw on every call, and the metadata store never initialized —
  while `/ping` (unconditional by design) kept reporting live.
  `/health` did fail 503 STORE_UNAVAILABLE throughout; Render's own
  liveness only checks the port.
- **Fix:** reorder to CREATE TABLE -> column ALTERs -> tombstones ->
  indexes. Idempotent on fresh and existing databases; the manual
  `schema.sql` already had the correct order and is unchanged. No
  data touched; `owner_id` stays NULL (no invented assignments).
- **Tests:** ordering + SCHEMA_FAILED-retry regressions in
  `postgresStore.test.js`; new `postgresMigration.test.js` runs
  against a real PostgreSQL service container in CI (fresh init,
  pre-`owner_id` upgrade with row preservation, idempotent re-runs),
  with a CI assertion step that fails the build if those tests are
  ever skipped. Local run: 239 pass / 2 skipped (PG absent locally).
- **Deployment:** PR #11 merged to `arena/6a310c89-100` as `8e7aae3`
  (13:46:22Z); post-merge backend CI (with real PG) and a dispatched
  Android build both green (APK asset 946698544). Render had not
  restarted onto it within ~8 minutes of polling (process start
  remained 13:40:40Z, the failing `02e9228` deploy) — matching the
  previous deploy's pattern, a manual deploy trigger in the Render
  dashboard is likely required. Expected log confirmation after
  deploy: `postgres schema ready`, no 42703.

## Live verification after owner env configuration (2026-12-26, ~13:57Z)

Sanitized unauthenticated probe (temporary workflow, removed again in
the same PR) against the live bridge:

- Process start 13:56:09Z is after both fix merges (`8e7aae3`
  13:46:22Z, `d0e5b2d` 13:54:30Z): Render is running the deployment
  tip lineage, which contains the session-renewal and schema-ordering
  fixes. `GET /auth/devices -> 401` confirms the lineage.
- `POST /auth/session` with an invalid ID token -> 401
  "Invalid or expired sign-in token" (not 501): the Firebase verifier
  is configured and rejecting bad tokens. Empty body -> 400.
  Invalid refresh token -> 401. `/health` unauthenticated -> 401
  (gate intact).
- **Blocked on owner credentials (not claimed as verified):**
  `accountStore` kind via authenticated `/health`, session
  persistence/rotation across a backend restart, and authenticated
  smoke (login/refresh/metadata/upload/download/stream). Owner
  checks: authenticated `/health` shows
  `checks.accountStore = "postgres-lazy"`; boot log shows
  `postgres schema ready` with no 42703; sign in, restart service
  from the dashboard, confirm the session restores without
  re-verification.
- `AUTH_REQUIRED` unchanged (still pending runbook gates in
  `docs/AUTH_OWNER_MIGRATION.md`).
