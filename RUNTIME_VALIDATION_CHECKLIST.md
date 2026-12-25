# TELEVAULT — Runtime Validation Checklist

Everything here requires a physical device/emulator, a live bridge with real
Telegram credentials, or both. **Sandbox status (2026-12-25): no JDK, no
Android SDK, no emulator, no device, no Telegram credentials** — every item
below is therefore BLOCKED / NOT RUNTIME VERIFIED. Automated substitutes
(JVM tests, server tests, CI builds) are noted where they exist; they do not
upgrade these items to verified.

## Key recovery & auth state (Phase 1)

- [ ] BLOCKED — Physical reinstall restore: uninstall → reinstall → restore
      by password → previously uploaded file opens.
- [ ] BLOCKED — Same, restore by recovery key (no PIN known).
- [ ] BLOCKED — Wrong password / wrong recovery key on restore: fails
      cleanly, no new vault created, no local state written.
- [ ] BLOCKED — Cold start repeatedly (10×): never lands on setup with an
      existing vault (the intermittent bug).
- [ ] BLOCKED — Background → auto-lock → return: LOCKED phase, PIN unlocks.
- [ ] BLOCKED — Configuration change (rotation) mid-unlock/setup.
- [ ] BLOCKED — Airplane-mode first unlock after update: migration defers,
      retries on next online unlock, PIN unlock unaffected offline.
- [ ] BLOCKED — PIN change → reinstall → restore with new PIN works, old
      PIN rejected.
- Automated substitutes: `MasterKeyBackupTest` (envelope, rewrap, legacy
  decryption), `AuthPhasePolicyTest` (presence policy), server suite 166/166
  incl. `keyBackup.test.js`, GitHub Actions Android+backend builds.

## Cloud-first Phase 1 — visibility after inactivity/reinstall

- [ ] BLOCKED — Return after extended inactivity (auto-lock fired): gallery
      shows all files with correct titles, no sync needed first.
- [ ] BLOCKED — >500 files: all present after sync (pagination), none lost.
- [ ] BLOCKED — Trash survives sync (trashed rows not wiped by replace).
- [ ] BLOCKED — Offline unlock after lock: cached list usable, zero
      placeholder ("Locked item") names.
- [ ] BLOCKED — Grid covers render (thumbnails decrypt; no glyph-only cards).
- [ ] BLOCKED — Reinstall + restore: full library reappears after sync,
      including items past the first 500.
- [ ] BLOCKED — Force-stop mid-upload: cacheDir spool cleaned on next
      launch or by OS; no unbounded growth across restarts.
- Automated substitutes: `SyncPaginationTest`, `NameRestorePlanTest`,
  `ThumbnailCryptoTest`, `SplitGroupsTest`, `MetadataCodecTest`,
  `DirEvictionTest`, `CacheSweeperTest`, server
  `storeOrdering` + reconcile suites.

## Transfers & storage (Phases 2–3)

- [ ] BLOCKED — Real Telegram upload/download round-trip (incl. >1.9 GB split).
- [ ] BLOCKED — 100 mixed files upload; thumbnails render (B1).
- [ ] BLOCKED — 10 simultaneous uploads + 10 downloads; queueing beyond cap.
- [ ] BLOCKED — Network interruption mid-transfer; force-stop; device
      restart mid-transfer; safe resume/restart behaviour. Automated
      substitutes CI-verified at `b787291`: resumable sessions resume from
      the server byte count (server suite 188/188 incl. 9 resumable
      tests), intents re-queue on unlock, history rehydrates; on-device
      confirmation (incl. airplane-mode mid-chunk, kill between chunks,
      relock-unlock during pause) still pending.
- [ ] BLOCKED — Wi-Fi-only / charging-only holds and the per-transfer
      speed cap on a real device (gate policy + RateLimiter are
      JVM-test-verified; roaming/charger unplug behaviour is not).
- [ ] BLOCKED — Channel-miss streaming keeps the DB row (B3): automated
      regression CI-verified at `873418e` (http + reconcile suites); live
      multi-channel confirmation still needs a device + Telegram account.
- [ ] BLOCKED — Room v4 -> v5 migration on a device with existing rows
      (new part columns nullable; older-APK downgrade remains the designed
      destructive-cache fallback, metadata re-syncs).
- [ ] BLOCKED — Kill the app mid-upload (large file), relaunch: stranded
      plaintext spool in `cacheDir/uploads` is swept at startup and the
      vault shows no partial/phantom file. Automated substitute:
      `CacheSweeperTest` (CI-verified `e92af35`); on-device pending.
- [ ] BLOCKED — Long unlocked session: artwork/preview caches stay within
      caps (32 MB / 64 MB) and Coil `image_cache` stays <=64 MB.
- [ ] BLOCKED — Slow network / limited storage / battery-restricted
      background behaviour.

## Gallery, web, misc (Phases 4–10)

- [ ] BLOCKED — Hundreds of thumbnails: scroll perf on mid-range hardware.
- [ ] BLOCKED — Seekable encrypted video playback; PiP; background audio.
- [ ] BLOCKED — Theme switching during active transfers.
- [ ] BLOCKED — Android ↔ web sync against one bridge (Phase 9, not built).
- [ ] BLOCKED — Bridge deployed from this branch (Render pin still points
      at `arena/a06d99f3-100`; needs owner action).

## TELEVAULT transformation surfaces (`7e088a2`–`c0ae288`, CI `51802493643`)

- [ ] BLOCKED — Bottom bar shows exactly Home/Upload/Download; badges track
      active uploads/downloads; tab state (scroll/filter) survives switches.
- [ ] BLOCKED — Download center: choose a SAF folder, download lands there;
      switch back to Downloads/AegisVault; deny/revoke grant mid-queue.
- [ ] BLOCKED — Upload center chips: Photos/Videos (photo picker), Audio and
      Documents (typed document picker), Folder (tree walk uploads nested
      files, originals untouched), All files. Cancel each picker cleanly.
- [ ] BLOCKED — Home: storage strip totals vs. filtered views; Files,
      Favorites (toggle in item sheet), Recent chips; Continue row resumes
      a part-watched video / part-listened track at the saved position;
      Recently opened order after opening several files.
- [ ] BLOCKED — Player: cover-tint wash changes per track, freezes when
      paused / with animator scale off; speed chip cycles and persists in
      the published state; mini-player swipes (prev/next/expand).
- [ ] BLOCKED — Photo viewer: prev/next + counter, slideshow auto-advance,
      double-tap zoom toggle, bitmap churn while paging 20+ photos.
- [ ] BLOCKED — Video: PiP enter/exit keeps playing; speed chip preserves
      pitch; Retry recovers from a dropped stream; position restores.
- [ ] BLOCKED — Settings concurrency 1/3/10 changes live throughput;
      large (>512 MB) upload still serializes at any setting.
- [ ] BLOCKED — Launcher shortcuts land on the right tab after unlock,
      including cold start onto the lock screen.

## How to run these

1. Install `app-debug.apk` from the `apk-latest` GitHub release.
2. Point the app at a bridge deployed from `arena/6a310c89-100` (fix the
   Render branch pin first) with real Telegram credentials configured.
3. Work through the Phase 1 list first; record device model/Android version
   per item and flip statuses in `FEATURE_IMPLEMENTATION_TRACKER.md` only
   with that evidence attached.
