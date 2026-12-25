# AEGISVAULT — Cloud-First Roadmap (canonical)

Adopted 2026-12-25. Supersedes the web-client, quality-selection, and
navigation variants in `DEVELOPMENT_ROADMAP.md` (kept for history).
Companions: `FEATURE_IMPLEMENTATION_TRACKER.md`,
`STORAGE_AND_STREAMING_ARCHITECTURE.md`, `RUNTIME_VALIDATION_CHECKLIST.md`.

**Vision:** Android-only, single-owner Telegram cloud vault. Files live in
Telegram (encrypted, original quality); the phone keeps metadata, keys,
bounded caches, and transient buffers only — never permanent duplicates.

**Removed by this mission (do not implement):** web application, public
registration/multi-user/subscriptions/ads, Low/Medium/High quality modes,
automatic compression/transcoding, automatic full-file downloads, Settings
or Lock in bottom navigation, a separate Gallery tab.

**Navigation (Phase 6):** exactly three tabs — Home (cloud library; Settings
+ Lock shortcuts in the top bar), Upload, Download.

## Phase 1 — File visibility & synchronization — IN PROGRESS (fixes landed)

Audit found the "files vanish after inactivity/reinstall" chain: sync
fetched one 500-item page and `replaceSynced` deleted every local row not
in it (past page 1, and all trashed rows); pagination order was unstable
on equal timestamps; a locked-codec sync would rewrite names to
placeholders; name restoration after lock-purge was O(rows) transactions
re-emitting the whole list per row; background return never re-synced;
thumbnails were CTR-decrypted GCM blobs (always placeholder).

✅ Paginated full sync (live + trashed, deduped) applied only when the
   drain completes; failure leaves the cache untouched.
✅ Codec guard: sync while locked refuses instead of overwriting names.
✅ Stable ordering (`created_at DESC, id DESC`) in all three stores.
✅ Batched name restore (one transaction); resume-triggered refresh;
   concurrent-sync guard.
✅ B1 fixed: thumbnails take the GCM path (`decryptThumbnail`) via a raw
   download helper; crypto regression tests added.
✅ Reconcile hardening: Telegram liveness = message presence (media-shape
   misses no longer delete live rows server-side).
✅ B3 fixed: `/stream` + describe resolve the item's own channel; a vanished
   message answers 410 and keeps its row (reconcile owns deletion).
✅ B2 fixed (send + download): split uploads transmit
   `part_index`/`total_parts` and share a `groupId` inside encrypted
   metadata; downloads reassemble part-by-part under per-part IVs and fail
   closed on incomplete groups. Player concatenation remains Phase 5;
   parts uploaded before linkage existed stay unlinked singles.
Gate (`da89d69`, `873418e`): server suite 179/179; Android CI green incl.
SplitGroups/MetadataCodec tests; `apk-latest` published. Runtime matrix:
PENDING (no device).

## Phase 2 — Cloud-first storage architecture — IMPLEMENTED (`e92af35`, CI `51794716495`)
Bounded caches everywhere (artwork/previews caps enforced on write, Coil
disk pinned to 64 MB); temp-file lifecycle audit closure; restart sweeper
for abandoned spool dirs (`CacheSweeper` at process start). Remaining:
streaming URI→encrypt to halve upload peak disk (Phase 3); measured budgets
(Phase 10). Detail: `STORAGE_AND_STREAMING_ARCHITECTURE.md`.

## Phase 3 — Original-quality uploads — PARTIAL: persistent transfer engine (upload side ✅ `346369e`+`79a1195`+`0ed0a20`+`ab0a711`, CI `51797035601`)
App-scope `UploadEngine`: adaptive concurrency (3 small permits default,
10 hard cap; large/unknown files serialize), in-flight de-duplication,
persistent FGS notifications, pause/resume/cancel/retry (mid-transfer
pause via blocking `TransferGate`; cancelled is its own retryable stage,
never folded into FAILED), wake-a-sleeping-server retry, stored-size
integrity verify (split + single), split-part rollback on any failure
path, per-request key copies (lock-zeroing safety). 12 new JVM tests
(gate ×5, engine scheduling ×7). Source
files never auto-deleted.
Still open: download-side engine/concurrency ≤10 + pause symmetry (Phase 4),
speed/ETA, Wi-Fi/charging/bandwidth prefs, restart-safe intent
(memory-only keys: process death restarts cleanly, no silent failures),
completed/failed history persistence (would persist decrypted names —
Phases 6/8), server resumable-upload protocol.

## Phase 4 — Original-quality downloads — PLANNED
Explicit SAF-destination downloads only; ≤10 concurrent; progress/speed/
ETA; pause/resume/cancel/retry; notifications/history; integrity verify;
open-in-native-app after completion.

## Phase 5 — Cloud gallery & streaming — PLANNED
Thumbnail grid (GCM path ✅), lazy load, full-screen viewer (pinch/swipe),
seekable original-quality video streaming, PiP, music playback (queue,
background, media notification, artwork), document previews. Streaming
crypto per STORAGE_AND_STREAMING_ARCHITECTURE (no unauthenticated
plaintext to players).

## Phase 6 — Navigation & library — PLANNED
Home / Upload / Download tabs; Home top-bar Settings+Lock; library =
All/Photos/Videos/Music/Files/Search/Storage/Favorites/Recent/Folders.

## Phase 7 — File management — PLANNED
Remote folders, rename/move/copy/delete, multi-select/batch, search,
sort/filter, favorites/recent, trash+retention, duplicate detection
(flag-only), properties, storage breakdown — all metadata-only, no
payload downloads for organizing.

## Phase 8 — Encryption, auth & recovery — PLANNED (recovery ✅ done)
Key recovery shipped (see DEVELOPMENT_ROADMAP history). Remaining:
authenticated encryption for new content (chunked-AEAD v2, backward
compatible reads), TLS verification fix (S3), log redaction audit,
session-restore hardening. Lost-key files remain honestly unrecoverable.

## Phase 9 — Premium Material 3 — PLANNED
Light/Dark/System (+AMOLED option), edge-to-edge, skeletons, consistent
states, accessibility, reduced-motion, cache-limit + notification prefs,
storage dashboard. No glassmorphism/heavy effects.

## Phase 10 — Performance & storage optimization — PLANNED
Bounded RAM/disk, streaming over buffering, DB indexes/pagination,
thumbnail decode budgets, Media3 where apt, startup/scroll/transfer
measurements on device (runtime evidence required for claims).

## Phase 11 — Testing & release hardening — PLANNED (continuous)
Per-phase tests + final matrix (`RUNTIME_VALIDATION_CHECKLIST.md`).
No production publish or destructive operations without authorization.
