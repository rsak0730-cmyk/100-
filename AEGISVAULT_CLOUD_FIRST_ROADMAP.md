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

## Phase 3 — Original-quality uploads — IMPLEMENTED (CI `51799242139` APK / `51798732859` backend)
App-scope `UploadEngine`: adaptive concurrency (3 small permits default,
10 hard cap; large/unknown files serialize), in-flight de-duplication,
persistent FGS notifications, pause/resume/cancel/retry (mid-transfer
pause via blocking `TransferGate`; cancelled is its own retryable stage,
never folded into FAILED), wake-a-sleeping-server retry, stored-size
integrity verify (split + single), split-part rollback on any failure
path, per-request key copies (lock-zeroing safety). 12 new JVM tests
(gate ×5, engine scheduling ×7). Source
files never auto-deleted.
Completed since the upload-only cut (`91e7d3f`, `757e9fa`, `c1c6a08`,
`5c46ac4`, CI `51799242139`): download-side engine with the same ≤10
concurrency, pause/resume/cancel/retry and app-scope lifetime
(`DownloadEngine`/`DownloadTracker`, gate in `VaultDownloader.pump`);
speed + ETA in both trackers and on the banners/timeline; Wi-Fi-only,
charging-only and per-transfer bandwidth-cap preferences (live gate
policy + WorkManager constraints); restart-safe intent + completed/
failed history in Room v6 (`transfer_intents` re-queue / resume on
unlock, `transfer_history` rehydrates the timelines; decrypted names
purged on lock like vault titles, no keys ever persisted); and a
server resumable-upload protocol (`/uploads/sessions`) with the
client resuming from the server's spooled byte count — old bridges
404 on init and fall back to single-shot. Session honesty: a session
survives client restarts and drops, but expires after idle TTL or a
bridge restart (ephemeral disk) and then starts fresh; complete
refuses unless spooled bytes match exactly.
Still open: streaming URI→encrypt to halve upload peak disk (Phase 2
note), device/runtime validation of all of the above. Since closed:
typed upload pickers + folder import (Upload center chips, `6e7aea7`/
`3f7c35b`), live concurrency setting 1–10 (`14f6254`).

## Phase 4 — Original-quality downloads — IMPLEMENTED (CI `51802493643`)
Engine, ≤10 concurrency, progress/speed/ETA, pause/resume/cancel/retry,
FGS notifications, persisted history, split reassembly and per-part
integrity are in (shared Phase 3 commits). Explicit destination choice
shipped (`7e088a2`): the Download center picks a SAF tree (persisted
grant, read per download) or keeps the default `Downloads/AegisVault`
MediaStore path. Device/runtime validation still pending.

## Phase 5 — Cloud gallery & streaming — MOSTLY IMPLEMENTED (CI `51802493643`)
Thumbnail grid (GCM path ✅), lazy load, full-screen viewer (pinch +
double-tap zoom, photo paging + slideshow `80eae7a`), seekable
original-quality video streaming, PiP button (`2b46c4a`), music playback
(queue, background, media notification, artwork, lyrics, FX), document
previews, Continue Watching/Listening positions and a liquid
artwork-tinted player backdrop (`6e7aea7`). Remaining: swipe-to-page
pole (buttons now), split-file player concatenation, subtitle/audio
track pickers, seek thumbnails.

## Phase 6 — Navigation & library — IMPLEMENTED (CI `51802493643`)
Exactly Home / Upload / Download tabs (`7e088a2`, badges for active
transfers); Settings+Lock+Music+Trash in Home's top bar, Folders via the
library row. Library = All/Photos/Videos/Music/Docs/Apps/Other/Files/
Favorites/Recent chips, search, storage-health strip (totals + last
sync), Continue + Recently opened rows (`6e7aea7`, `c0ae288`), grid/list,
sort cycle. Launcher shortcuts deep-link to each tab (`2b46c4a`).

## Phase 7 — File management — MOSTLY IMPLEMENTED
Remote folders, rename/move/delete, multi-select/batch download+delete,
search, sort/filter, favorites (reserved tag in the encrypted tags
blob), recent, trash with restore/permanent-delete confirmations,
duplicate-skip at pick + in-flight dedup, properties sheet — all
metadata-only. Still open: copy (duplicate-to-folder), duplicate
*flagging* report, pinned items (favorites cover the top case).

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
