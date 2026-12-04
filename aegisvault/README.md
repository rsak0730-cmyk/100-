# AegisVault

A zero-knowledge, encrypted personal vault: a **native Android app** (Kotlin +
Jetpack Compose) that encrypts every file on-device, a **Node.js bridge** that
stores ciphertext in a private Telegram channel, and **Supabase** for the
metadata index. The server never sees plaintext, filenames, tags or previews.

```
aegisvault/
├── server/                 # Render + Telegram MTProto + Supabase bridge
│   ├── src/                # Express 5 app, routes, stores, telegram gateway
│   ├── schema.sql          # Supabase vault_items table + indexes
│   ├── render.yaml         # Render blueprint
│   └── README.md           # setup + deployment guide
├── android/                # Kotlin + Compose app (compileSdk 35)
│   ├── app/src/main/java/com/aegisvault/app/
│   │   ├── core/crypto/    # AES-256-CTR engine, PBKDF2/HKDF, metadata codec,
│   │   │                   # ID3/FLAC/Vorbis tag reader, thumbnails
│   │   ├── core/download/  # 64 KB chunked range downloader (decrypt → MediaStore)
│   │   ├── core/player/    # ExoPlayer DataSource that decrypts HTTP 206 ranges
│   │   ├── core/security/  # Keystore-wrapped vault key, biometrics, auto-lock
│   │   ├── data/           # Room cache, Retrofit API, repository, DataStore prefs
│   │   ├── domain/         # models + upload/delete use cases
│   │   ├── playback/       # Media3 session service, controller, artwork cache
│   │   └── ui/             # Neomorphic theme, screens, player, navigation
│   └── README.md           # build + architecture notes
└── .github/workflows/      # APK build and backend verification
```

## Quick start

1. **Backend** — follow [`server/README.md`](server/README.md):
   run `schema.sql` in Supabase, generate `TG_SESSION_STRING`, deploy to Render
   with the env vars from `.env.example`.
2. **Android** — follow [`android/README.md`](android/README.md):
   `./gradlew assembleDebug`, install the APK, then in Settings enter the Render
   URL and the `VAULT_API_SECRET`.
3. On first launch create a master PIN. It wraps a random 256-bit vault key that
   never leaves the device; losing the PIN means losing the files.

## Design: neomorphism

The app is sculpted, not frosted. Every surface is drawn by a custom modifier
rather than a Material elevation, because Material's shadow is a single drop
shadow and neomorphism needs two opposing light sources.

`Modifier.neumorphic(state, palette, shape, elevation, blur, spread)` renders:

| State | Light | Geometry |
| --- | --- | --- |
| `Raised` | dark shadow bottom-right, highlight top-left | both gradients sit *outside* the shape, then the opaque fill is painted last so the shadow survives only as a fringe |
| `Pressed` | same, at 55 % depth | reads as a push without moving layout |
| `Inset` | dark band top-left rim, light band bottom-right rim | both gradients are clipped to the shape and offset *inward*, so the well is bright in the middle and dark at the rim |

Two palettes ship, switchable live in Settings and persisted in DataStore:

| | Neon Sky (default) | Porcelain |
| --- | --- | --- |
| base | `#141923` | `#E6ECF5` |
| surface | `#181E29` | `#EDF1F8` |
| highlight | `#202838` | `#FFFFFF` |
| shadow | `#090C11` | `#C3CEE0` |
| accent | `#38BDF8` / `#00E5FF` | `#0284C7` |

Headers use an animated cyan/RGB gradient via `SpanStyle(brush = …)`;
Material 3's `Text` has no `brush` parameter, so the shimmer is applied to an
annotated span instead. All iconography is Material vector graphics or Canvas
drawing — there are no image assets and no emoji anywhere in the UI.

## Music and offline downloads

* **Background playback** — `VaultMusicService` is a Media3
  `MediaSessionService`. ExoPlayer reads through `EncryptedStreamDataSource`, so
  the bytes on the wire are ciphertext and the 206 range from the bridge is
  decrypted block-by-block in place. Lock-screen and notification controls,
  Bluetooth media buttons, audio focus and becoming-noisy all come from Media3.
* **Metadata** — when the upload is `.mp3/.flac/.m4a/.wav/.ogg`,
  `AudioMetadataReader` pulls Title/Artist/Album/Duration and any embedded
  picture with `MediaMetadataRetriever`. Tags travel to the server inside the
  same AES-GCM blob as the filename; artwork is encrypted separately and cached
  as a short-lived file for the notification.
* **Downloads** — `VaultDownloader` streams the ciphertext in 64 KB range
  requests and decrypts chunk-by-chunk, so peak memory is a single chunk
  regardless of file size. Progress reports bytes, fraction and MB/s, is
  cancellable mid-flight, and lands in `Downloads/AegisVault/` via
  `MediaStore.Downloads` with a one-tap "Open file".
* **Playlists** — folders hold files, playlists hold tracks. Both are local-only
  groupings; the server never learns either.

## Security model

| Layer | Mechanism |
| --- | --- |
| Vault key | Random 256-bit key, wrapped with PBKDF2-HMAC-SHA256 (210k) + AES-256-GCM, stored in EncryptedSharedPreferences |
| Payload | AES-256-CTR (seekable) — ciphertext length equals plaintext, so HTTP ranges map 1:1 |
| Filenames / tags | AES-256-GCM, sent as opaque `v1:<iv>:<ct>` strings |
| Thumbnails | AES-256-GCM with a separate `thumb_iv_hex` |
| Transport | HTTPS + `Authorization: Bearer <VAULT_API_SECRET>` |
| Screen → disk | `FLAG_SECURE`, auto-lock on background, nothing decrypted is persisted |
| Lock | auto-lock also stops playback and clears the artwork cache, because the player decrypts with the in-memory key and must not outlive the unlock |
| Server | Ciphertext only; validates shapes and sizes, never decrypts |

## GitHub Actions

* `aegisvault/.github/workflows/build-apk.yml` — JDK 17, Gradle wrapper
  validation, unit tests, `assembleDebug`, uploads `aegisvault-debug-apk`.
* `aegisvault/.github/workflows/verify-backend.yml` — `npm ci`, module import
  check, the node:test suite and a schema sanity check.

Both workflows use `defaults.run.working-directory` so they can live in this
monorepo without interfering with the existing site workflows.
