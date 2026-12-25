# TELEVAULT — Feature Implementation Tracker

Deduplicated feature list merged from both roadmaps (~150 proposals → grouped
below; duplicates merged, unique items preserved). Statuses:
PLANNED · IN PROGRESS · IMPLEMENTED · TESTED LOCALLY · CI VERIFIED ·
RUNTIME VERIFIED · BLOCKED · DEFERRED.

Last updated: 2026-12-25 · Branch `arena/6a310c89-100` @ `7fb65b1` + dedicated-record commit.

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
| Persistent engine ≤10 up / ≤10 down, queue beyond cap | IN PROGRESS | upload side ✅ (`346369e`, CI `51797035601`): app-scope `UploadEngine`, 3 permits default / 10 cap, large files serialized, queue beyond cap, FGS notifications, in-flight dedup. Download side pending (Phase 4) |
| Per-transfer progress %, speed, ETA, cancel, retry, pause/resume | IN PROGRESS | progress + pause/resume/cancel/retry ✅ upload side (`TransferGate` mid-transfer hold, CANCELLED ≠ FAILED, powered `UploadTimelineScreen` chips); speed/ETA pending |
| Duplicate-transfer prevention; restart-safe intent (resume post-unlock) | IN PROGRESS | in-flight dup prevention ✅ (engine key dedup; duplicate SHA = skip at pick); persistent intent pending — keys are memory-only, so process death restarts cleanly post-unlock (Phase 8 decision) |
| Wi-Fi-only / charging-only / bandwidth preferences | PLANNED |
| Completed/failed history, empty/error states | PLANNED |

## Phase 4 — quality

| Feature | Status |
|---|---|
| Low/Medium/High transfer modes | DEFERRED — removed by cloud-first mission (original quality only, both directions) |
| Original preserved byte-exact (only mode) | PLANNED | existing upload path already byte-preserving; verify in Phase 3/4 tests |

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
