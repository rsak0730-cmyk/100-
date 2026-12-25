# TELEVAULT — Feature Implementation Tracker

Deduplicated feature list merged from both roadmaps (~150 proposals → grouped
below; duplicates merged, unique items preserved). Statuses:
PLANNED · IN PROGRESS · IMPLEMENTED · TESTED LOCALLY · CI VERIFIED ·
RUNTIME VERIFIED · BLOCKED · DEFERRED.

Last updated: 2026-12-25 · Branch `arena/6a310c89-100` @ `c0ae288` (TELEVAULT transformation batches `7e088a2`–`c0ae288`).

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
| Split playback in player/viewer (B2 remainder) | DEFERRED | Phase 5: virtual concatenation across per-part IVs; player streams part 1 only until then |
| Channel-aware streaming; stop row deletion on lookup miss (B3) | CI VERIFIED | `873418e`: item channel resolved for `/stream` + describe; miss answers 410 and keeps the row (reconcile owns deletion); http + reconcile regression tests |
| Sync pagination >500 (B4) + non-destructive replace | IMPLEMENTED | complete-snapshot-or-nothing; `SyncPaginationTest` ×5; trash preserved |
| Stable pagination ordering (created_at, id) all stores | IMPLEMENTED | server tests incl. `storeOrdering` ×2 |
| Batched name-restore + resume refresh + locked-sync guard | IMPLEMENTED | `NameRestorePlanTest` ×3 |
| Bounded artwork/preview caches + Coil disk cap | CI VERIFIED | `e92af35`: artwork 32MB/7d + previews 64MB/7d enforced on write; Coil pinned to 64MB (was framework-default 2% of storage); APK CI `51794716495` incl. `testDebugUnitTest` |
| Startup cache/spool sweeper (cloud-first Phase 2) | CI VERIFIED | `e92af35`: `CacheSweeper` at process start clears crash-stranded upload/PDF/share spools, `.part` temps, root strays; `incoming_drive` left to its watcher; `DirEvictionTest` x7 + `CacheSweeperTest` x2 |
| Schema drift reconciliation (boot DDL vs schema.sql) | PLANNED | `part_index`/`total_parts` now in schema.sql (+ idempotent ALTERs); full drift audit still pending |
| Payload integrity verification (B5/S4) | PLANNED |
| Legacy-file compatibility + corruption errors | PLANNED |

## Phase 3 — transfers

| Feature | Status |
|---|---|
| Bottom nav: Home/Upload/Download tabs; Settings+Lock in Home top bar | PLANNED | cloud-first Phase 6 (supersedes Downloads-only tab plan) |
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

## Known limitations (honest, permanent unless noted)

- Files sealed under a destroyed master key (pre-backup reinstalls, other
  devices) are **unrecoverable** — by design; never fabricated around.
- Password-wrap recovery strength is bounded by PIN entropy; Argon2id cost
  is the brake. Recovery key removes the bound; guard it like a seed phrase.
- Shared Bearer secret = total access (S1) — accepted single-owner model,
  hardening tracked in Phase 7.
- Bridge deploy blocked on Render branch pin (`arena/a06d99f3-100`).
