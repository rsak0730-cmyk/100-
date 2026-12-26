# AegisVault — Handover Prompt

> Paste this whole document as the first message to a new agent session. It
> assumes no prior context. Everything here was verified against the repository
> at commit `1b63976` on branch `arena/a06d99f3-100`.

---

## 1. What this repository is

**One Git repository, two unrelated projects.** Do not confuse them.

| Path | Project | Stack | Status |
|---|---|---|---|
| `aegisvault/` | **AegisVault** — encrypted personal vault (Android app + Node bridge) | Kotlin/Compose + Node.js/Express + PostgreSQL | Active, the subject of this document |
| `src/`, `index.html`, `models/`, `public/` | **Atelier Motor House** — 3D automotive showroom site | Three.js + Vite + TypeScript | Stable, do not touch |

The showroom site deploys to GitHub Pages via `.github/workflows/deploy.yml`.
AegisVault has its own workflows. `main` **does not exist** — the default branch
is `arena/a06d99f3-100`. Any reference to `main` you find in code or docs is
stale.

---

## 2. AegisVault in one paragraph

A zero-knowledge encrypted file vault. The Android app encrypts every file
on-device before it leaves the phone. A Node.js "bridge" service stores the
ciphertext as documents in a **private Telegram channel** and keeps a metadata
index in **PostgreSQL on Supabase**. The bridge never sees a filename, a tag, a
thumbnail, or a byte of plaintext — it validates shapes and sizes and forwards
opaque blobs. Range requests against the ciphertext let the app stream and seek,
because AES-CTR ciphertext is the same length as the plaintext, so byte offset N
in the ciphertext is byte offset N in the plaintext.

---

## 3. Architecture

```
┌─────────────────────────┐   HTTPS + Bearer token   ┌──────────────────────┐
│  Android app            │ ───────────────────────► │  Render web service  │
│  Kotlin + Compose       │ ◄─────────────────────── │  Node 22 / Express 5 │
│                         │   JSON + 206 ranges      │  aegisvault-bridge   │
│  AES-256-CTR payload    │                          └──────────┬───────────┘
│  AES-256-GCM names/tags │                                     │
│  Key never leaves phone │                    ┌────────────────┴────────────────┐
└─────────────────────────┘                    ▼                                 ▼
                                     ┌──────────────────┐            ┌──────────────────┐
                                     │ Telegram MTProto │            │ PostgreSQL       │
                                     │ private channel  │            │ (Supabase)       │
                                     │ ciphertext blobs │            │ vault_items only │
                                     └──────────────────┘            └──────────────────┘
```

### Live deployment

| Thing | Value |
|---|---|
| Bridge URL | `https://one00-hrzf.onrender.com` |
| Render service | `aegisvault-bridge`, free plan, region oregon |
| Supabase project | `chhttgriyauqlracclkm` (name `og-host`, region `ap-northeast-2`) |
| Health probe | `GET /ping` (public), `GET /health?deep=1` (bearer) |

⚠️ **The Supabase project is shared with an unrelated platform.** It contains 35
public tables (`nodes`, `server_configs`, `profiles`, `audit_logs`, `voice_*`,
`drive_connections`…). The bridge only touches `vault_items` and never runs a
destructive statement. **Do not drop, truncate, or `ALTER` any other table.** The
free-tier connection pool is shared; `DATABASE_POOL_MAX=4` exists for that reason.

---

## 4. Server: `aegisvault/server/`

Node ≥22, ESM, Express 5, no build step. Start with `node index.js`.
`index.js` → `src/index.js` → `src/app.js`.

### 4.1 Routes (`src/app.js`)

| Method | Path | Middleware | Purpose |
|---|---|---|---|
| GET | `/ping` | none | Liveness. Answers before Postgres/Telegram connect. Used as Render's health check and by the app to wake a cold instance. |
| GET | `/health` | auth | Status. `?deep=1` also probes Telegram. Returns **200** when healthy, **503** when any check errors. |
| POST | `/upload` | auth + 60/min | Multipart upload → encrypt-agnostic store → Telegram. Returns **201** `{item}`. |
| GET | `/items` | auth + limiter | List, with filters and pagination. |
| GET | `/items/:id` | auth | One item. |
| PATCH | `/items/:id` | auth | Rename / retag / move. |
| POST | `/items/:id/trash` | auth | Soft delete. |
| POST | `/items/:id/restore` | auth | Undo trash. |
| POST | `/items/trash/purge` | auth | Hard delete (payload + thumbnail). |
| DELETE | `/items/:id` | auth | Delete. |
| GET | `/stream/:messageId` | auth + 240/10s | Ciphertext with `Range` support. ExoPlayer's burst of range requests is why the limit is generous. |
| GET | `/stream/:messageId/describe` | auth | Debug: how a `Range` header resolves. |
| POST | `/backup-index` | auth + 10/min | Store the client-encrypted index snapshot. |
| GET | `/latest-index` | auth | Alias of the backup router. |
| GET | `/latest-index/index` | auth | Snapshot metadata (no blob). |
| GET | `/backup-index/latest/blob` | auth | Snapshot ciphertext. |
| GET | `/` | none | Service banner: name, endpoints, docs link. |

### 4.2 Source files

| File | Responsibility |
|---|---|
| `src/config.js` | Reads and validates every env var; **throws on boot** if `VAULT_API_SECRET` is missing or under 16 chars. |
| `src/db.js` | `pg` pool creation. |
| `src/store/index.js` | Picks the store: **Postgres** (`DATABASE_URL`) → **PostgREST** (`SUPABASE_URL` + `SUPABASE_SERVICE_ROLE_KEY`, legacy) → **in-memory** (dev only, loud warning, data lost on restart). |
| `src/store/PostgresVaultStore.js` | `CREATE TABLE IF NOT EXISTS vault_items` + indexes on first query, so an empty database needs **no manual SQL**. |
| `src/store/SupabaseVaultStore.js` | Legacy PostgREST implementation. |
| `src/store/FileVaultStore.js` | JSON-on-disk store for tests. |
| `src/routes/upload.js` | Multer spooling to `/tmp`, field validation, calls `uploadService`, 201. |
| `src/routes/items.js` | CRUD + trash lifecycle. |
| `src/routes/stream.js` | Range parsing, `Content-Range`, 206 / 416, concurrent-stream cap. |
| `src/routes/backup.js` | Encrypted index snapshots. |
| `src/routes/health.js` | `/ping` and `/health`. |
| `src/middleware/auth.js` | `Bearer <secret>`, constant-time `safeEqual`, 401 + `WWW-Authenticate`. |
| `src/middleware/errors.js` | Uniform `{error:{message,code}}`; multer `LIMIT_FILE_SIZE` → 413. |
| `src/middleware/rateLimit.js` | Fixed-window limiter per IP. |
| `src/telegram/TelegramGateway.js` | MTProto client wrapper. `uploadDocument` (`sendFile`, forceDocument, no compression), chunked range download, delete, `probe()` = `getMe()`, `status()`. |
| `src/telegram/channelRouter.js` | Optional per-category channel routing. |
| `src/telegram/channelRef.js` | Parses/normalises `-100…` channel ids. |
| `src/lib/floodQueue.js` | Serialises Telegram writes with a minimum gap; absorbs `FLOOD_WAIT`. |
| `src/lib/range.js` | HTTP Range parsing. |
| `src/lib/crypto-utils.js`, `errors.js`, `logger.js`, `ready.js`, `validation.js`, `async.js` | Support. |
| `src/services/uploadService.js` | Orchestrates validation → Telegram → store. |
| `src/services/tempStorage.js` | `/tmp` spooling + sweeper for leaked files. |

### 4.3 `vault_items` schema (18 columns)

`id`, `encrypted_name`, `category`, `folder_id`, `tags`, `mime_type`,
`size_bytes`, `iv_hex`, `thumb_iv_hex`, `tg_message_id`, `thumb_message_id`,
`channel_id`, `content_sha256`, `part_index`, `total_parts`, `is_trashed`,
`created_at`, `updated_at`.

### 4.4 Environment variables

**Required (set in Render, `sync: false` — never commit):**

| Variable | Notes |
|---|---|
| `TG_API_ID`, `TG_API_HASH` | From my.telegram.org. |
| `TG_SESSION_STRING` | Generated by `npm run generate-session`. |
| `TG_CHANNEL_ID` | Marked `-100…` id. Get it from `npm run resolve-channel`. |
| `DATABASE_URL` | Supabase **pooler** URI. The direct `db.<ref>.supabase.co` host is IPv6-only and unreachable from Render's free tier. |
| `VAULT_API_SECRET` | 16+ chars, **printable ASCII only**. See §7. |

**Optional:** `SUPABASE_URL`, `SUPABASE_SERVICE_ROLE_KEY` (legacy PostgREST;
leave blank), `CORS_ORIGIN`, `TEMP_DIR_TTL_MS`, `STREAM_QUEUE_TIMEOUT_MS`,
`TG_CONNECTION_RETRIES`.

**Committed tuning** (in `render.yaml`): `NODE_VERSION=22`, `NODE_ENV=production`,
`MAX_UPLOAD_MB=1900`, `DATABASE_POOL_MAX=4`, `MAX_CONCURRENT_STREAMS=4`,
`TG_UPLOAD_WORKERS=4`, `TG_MAX_CONCURRENT_DOWNLOADS=4`,
`TG_FLOOD_SLEEP_THRESHOLD=60`, `TG_WRITE_GAP_MS=1200`, `LOG_LEVEL=info`.

### 4.5 Setup commands

```bash
cd aegisvault/server
npm install
npm run generate-session          # → TG_SESSION_STRING  (interactive: phone, code, 2FA)
npm run resolve-channel -- @name  # → TG_CHANNEL_ID      (or no arg to list joined channels)
npm start
npm test                          # 135 tests
```

### 4.6 Tests

`node --test tests/*.test.js` — **135 tests, 20 suites, all passing** (verified
after `npm install`; without `node_modules` the suites fail to load, which looks
like 5 failures and is not a code problem). Covers: HTTP surface, auth, range
parsing, trash lifecycle, backup, config validation, flood queue, channel router,
cold start, ready gate, Postgres store, Render blueprint.

---

## 5. Android app: `aegisvault/android/`

`applicationId=com.aegisvault.app` (all build types; fixed project debug keystore, see `FIREBASE_SETUP.md`), `minSdk 26`,
`compileSdk/targetSdk 35`, Kotlin 2.x, Compose, KSP, Media3. **95 Kotlin files.**

### 5.1 Layers

| Package | Contents |
|---|---|
| `core/crypto` | `AesCtrEngine` (seekable AES-256-CTR), `VaultCryptoEngine` (key derivation + GCM), `MetadataCodec` (`v1:<iv>:<ct>`), `ChunkPlanner`, `ExifScrubber`, `ThumbnailFactory`, `AudioMetadataReader` (ID3/FLAC/Vorbis), `ByteSource`. |
| `core/security` | `VaultKeyStore` (Keystore-wrapped key), `VaultSession`, `BiometricGate`, `AutoLockController`, `ScreenGuard` (`FLAG_SECURE`), `StealthManager` (calculator disguise), `DuressVault` (second vault behind a duress PIN), `IntruderCapture` (selfie on failed unlock), `SignatureVerifier` (APK upgrade check), `ClipboardGuard`, `CalculatorEngine`. |
| `core/download` | 64 KB chunked range downloader, decrypt → `MediaStore`. |
| `core/player` | `EncryptedStreamDataSource` (ExoPlayer source decrypting 206 ranges), `RemoteImageLoader`. |
| `core/network` | `ApiResult`, error mapping. |
| `core/media`, `core/work` | Media helpers, WorkManager jobs. |
| `data/local` | Room cache. |
| `data/prefs` | `SecureSettings` (EncryptedSharedPreferences) — base URL, API secret, toggles. |
| `data/remote` | `VaultApi` (Retrofit), `NetworkModule` (OkHttp: 60 s connect, **no** read/write/call timeout so multi-hours uploads survive), DTOs. |
| `data/repository` | `VaultRepository` — sync, dedupe. |
| `domain` | Models, `UploadFileUseCase`, delete use cases, `IndexBackupService`. |
| `drive` | `AegisDocumentsProvider` (vault as a system drive), `VaultPickerActivity`, `IncomingFileWatcher`. |
| `playback` | `VaultMusicService` (Media3 `MediaSessionService`), `PlaybackController`, `AudioEffects`, `ArtworkCache`, `VaultPlayerHolder`. |
| `ui/screens` | unlock, vault, music, folders, settings, trash, viewer, downloads, calculator. |
| `ui/player` | NowPlaying, PlayerControls, Queue, Lyrics, AudioFx, MiniPlayer, Waveform. |
| `ui/theme` | Neomorphic design system: `NeumPalette`, `NeumSurface`, `NeumButton`, `Theme`. |

### 5.2 Navigation (`ui/navigation/AegisNavHost.kt`)

Routes: `unlock`, `vault`, `music`, `folders`, `settings`, `now_playing`,
`viewer/{itemId}`, `playlist/{playlistId}`, `queue`, `trash`.
Three primary tabs: **Vault**, **Music**, **Folders**.

### 5.3 How files get into the app

`MainActivity` registers `ActivityResultContracts.OpenMultipleDocuments`. Picked
URIs, plus URIs from `ACTION_SEND`, land in `MainActivity.sharedUris`. The nav
host navigates to the Vault destination; the Vault destination calls
`vaultViewModel.uploadUris(...)` and then `onConsumeSharedUris()`.

**The Vault screen is the only consumer of `sharedUris`.** This matters — see §7.

### 5.4 Security model

| Layer | Mechanism |
|---|---|
| Vault key | Random 256-bit, wrapped with PBKDF2-HMAC-SHA256 (210 000 iterations) + AES-256-GCM, stored in EncryptedSharedPreferences. |
| Payload | AES-256-CTR. Ciphertext length == plaintext length, so HTTP ranges map 1:1. |
| Names/tags | AES-256-GCM → opaque `v1:<iv>:<ct>`. |
| Thumbnails | AES-256-GCM, separate `thumb_iv_hex`. |
| Transport | HTTPS + `Authorization: Bearer <VAULT_API_SECRET>`. |
| Screen | `FLAG_SECURE`; auto-lock on background; lock also stops playback and clears the artwork cache, because the player holds the in-memory key. |
| Disguise | `StealthManager` swaps the launcher alias to Calculator **and disables the DocumentsProvider and picker activity** — otherwise "AegisVault Virtual Drive" appears in Files by Google and the cover is blown. |
| Duress | A second PIN opens an isolated decoy vault. |

Losing the PIN means losing the files. There is no recovery path by design.

### 5.5 Design system

Neomorphic — `Modifier.neumorphic(state, palette, shape, elevation, blur, spread)`
with three states (`Raised`, `Pressed`, `Inset`), drawn with two opposing light
sources (Material's single drop shadow cannot express it). Two palettes,
switchable live and persisted in DataStore:

| | Neon Sky (default) | Porcelain |
|---|---|---|
| base | `#141923` | `#E6ECF5` |
| accent (ink) | `#38BDF8` | `#02679B` |
| accentFill | `#38BDF8` | `#0284C7` |

Contrast tokens were audited to ≥4.5:1 in both themes. Touch targets are ≥48 dp
across 11 screens. **`CalculatorScreen.kt` intentionally hardcodes iOS greys —
do not palette-ise it.** No image assets, no emoji; all icons are Material
vectors or Canvas drawing.

### 5.6 Connection settings in the app

Settings screen: base URL + API secret + a **Test** button.

`testConnection(baseUrl, secret)` **saves first**, then calls
`GET /health?deep=1` with the bearer token. Verdict is held in
`AppContainer.connectionStatus` (**app-scoped**, not screen-scoped) as one of:

| State | Shown | Meaning |
|---|---|---|
| `Online(latencyMs)` | "Online" + ms | Secret accepted; store and Telegram OK. |
| `Unauthorized` | "Secret rejected" | URL fine, secret wrong. |
| `Broken(reason)` | "Problem" + reason | 503's message, socket error, or a local validation failure. |
| `Unknown` / `Checking` | "Not tested" / "Checking" | — |

Local validation before any request: the secret must be **printable ASCII** and
**≥16 chars**. A non-ASCII character makes the secret impossible to send, because
HTTP header values cannot carry it.

### 5.7 Build and CI

```bash
cd aegisvault/android
./gradlew assembleDebug        # → app/build/outputs/apk/debug/*.apk
./gradlew test
```

Three workflows in `.github/workflows/`:

| Workflow | Trigger | Does |
|---|---|---|
| `build-apk.yml` | every push + PR | JDK 17, wrapper validation, unit tests, `assembleDebug`, uploads artifact `aegisvault-debug-apk`. |
| `verify-backend.yml` | every push + PR | `npm ci`, module import check, `node --test`, schema sanity. |
| `deploy.yml` | push | GitHub Pages for the **showroom site**, not AegisVault. |

**Every push produces two APK build runs** (one for `push`, one for `pull_request`)
— this is why the Actions list looks like a wall of green ticks.

### 5.8 Current local state

`arena/a06d99f3-100` is **not** the repository default branch, and
`render.yaml` pins `branch: arena/a06d99f3-100`. If the work moves to another
branch, **update `render.yaml` or Render will deploy the wrong code.**
Also: the `github-pages` environment's branch allowlist does not include this
branch, so the Pages deploy job is rejected unless that entry is added in
repository settings.

---

## 6. Verified state of the deployment

| Layer | State | Evidence |
|---|---|---|
| Render bridge | **Live** | `/ping` → `{"ok":true,"service":"aegisvault-bridge"}` |
| `DATABASE_URL` | **Correct** | `vault_items` exists with all 18 expected columns; only the server's own bootstrap creates that shape. |
| Supabase reachability | **Confirmed** | 2 live `postgres` sessions from the bridge. |
| `VAULT_API_SECRET` | **Set, ≥16 chars** | The server refuses to boot otherwise. |
| Telegram login | **Confirmed** | `/health?deep=1` returned 200, and that endpoint 503s if `getMe()` fails. |
| Telegram **channel** | ⚠️ **Unverified** | `probe()` calls `getMe()` only. It never touches the channel. A bad `TG_CHANNEL_ID` passes health and then fails at `sendFile`. |
| End-to-end upload | ⚠️ **Not yet achieved** | `vault_items` has 0 rows. See §7. |

---

## 7. Known bugs, fixed and unfixed

### Fixed (do not regress)

1. **Uploads silently did nothing** (`1b63976`). Two `LaunchedEffect`s watched
   `sharedUris`; the outer one navigated *and* called `onConsumeSharedUris()`,
   clearing the list before the Vault screen's effect could read it, so
   `uploadUris` got an empty list and returned. **The Vault screen is now the
   sole consumer and clears the list itself.** If you touch `sharedUris`, keep a
   single consumer.
2. **"Wake" ignored the typed URL** (`dee7c60`). It probed
   `settings.normalizedBaseUrl()` (the *saved* URL) instead of the field, so a
   typed-but-unsaved address was ignored and the request went to the
   `your-service.onrender.com` placeholder — which fails like a real host.
   `testConnection` now saves first.
3. **"Online" never checked the secret** (`dee7c60`). It called `/ping`, which
   requires no auth. Now `/health?deep=1` with the bearer token.
4. **Connection status died on navigation** (`dee7c60`). It lived in the
   screen-scoped ViewModel; moving it to `AppContainer` fixed it.
5. **Raw OkHttp error leaked** (`6ed7387`). `Unexpected char 0xd7 at 8 in
   authorization value` named neither the field nor the fix. Now validated
   up front and reported as `The secret contains '×' (U+00D7) — use plain ASCII only`.
6. Contrast, touch-target, system-bar-inset and accent-token passes across 11
   screens.
7. The `apk-latest` release step was **added and then reverted**. `uploads.github.com`
   is unreachable from the agent sandbox, so it could not be diagnosed, and it
   broke every push build. The artifact upload works; do not re-add the release
   step without being able to read workflow logs.

### Open

| # | Issue | Notes |
|---|---|---|
| 1 | **No end-to-end upload has ever succeeded.** | After installing the build containing `1b63976`, upload one small file. Then check `SELECT count(*), max(tg_message_id) FROM vault_items`. A row with a `tg_message_id` is the only real proof. |
| 2 | **`TG_CHANNEL_ID` may be wrong.** | The most likely remaining failure. Symptom: red error text naming `CHANNEL_INVALID` / `CHAT_WRITE_FORBIDDEN`. Fix with `npm run resolve-channel`, confirm the account is an admin in the channel. |
| 3 | **`app.js:132` links to a dead docs URL** | Points at `github.com/rsak0730-cmyk/100-/tree/main/aegisvault`; `main` was deleted. Cosmetic. |
| 4 | **`ClipboardGuard` has zero references** | Written, never wired. |
| 5 | **`setTag` is unused** | Tag editing exists in the API and the ViewModel but has no UI. |
| 6 | **`LruMediaCache` / `cacheLimitBytes` / `verboseLogging` have no UI** | Settings toggles are read but never exposed. |
| 7 | **UI is compile-verified only** | No emulator, no instrumented tests, no visual verification. Every UI change in this project has been validated by compilation alone. |
| 8 | **Empty `apk-latest` release** | Left behind by the reverted step. No assets. Delete it if you like. |

---

## 8. Environment limits the agent must know

These cost real time in earlier sessions. Do not rediscover them.

| Limit | Consequence |
|---|---|
| Sandbox cannot reach `*.onrender.com` (TLS `SSL_ERROR_SYSCALL`) | Use a page-fetch tool for the bridge, not `curl`. |
| `fetch_page` fails on **any** non-200 | A 401 and a 404 both return "Failed to fetch page". **A failure here does not prove the server is down.** |
| `uploads.github.com` unreachable | Cannot upload release assets or verify release logic. |
| `productionresultssa*.blob.core.windows.net` unreachable | `gh run download` and job logs both fail with `EOF`. **You cannot read workflow logs.** Write CI steps to be self-diagnosing instead. |
| No JDK, Android SDK, emulator, Docker, or local Postgres in the sandbox | All verification of app code is via CI. Gate every change on a green `build-apk.yml`. |
| `gh api` blocked for repo Actions-permissions and Pages endpoints | 403. Those are dashboard tasks. |
| Python `yaml` is not installed | `pip install pyyaml --break-system-packages` before validating workflow files. |
| `gh run watch … \| grep \| head` masks the exit status | Always confirm with `gh run view <id> --json conclusion`. |

**Pitfalls that have caused real bugs here:** `str.replace` in Python silently
no-ops when the needle misses — always assert before replacing. Backticks in a
heredoc commit body get command-substituted — use `git commit -F -` with a quoted
heredoc. `yes | npx skills add` stalls — use `printf ' \r' | npx --yes skills add <pkg> -y`.

---

## 9. Conventions

- Commit messages are **prose that explains the failure**, not labels. State what
  broke, why, and what was verified. The history is the design record.
- Never palette-ise `CalculatorScreen.kt`. Leave `PlayerControls.kt:217` alone.
- `render.yaml`'s Supabase pair must stay `sync: false`.
- Never ask the user to paste `VAULT_API_SECRET` or the database password into a
  chat. `VAULT_API_SECRET` is user-invented and stored only in Render's
  environment; if it is lost, regenerate with
  `node -e "console.log(crypto.randomBytes(32).toString('hex'))"`, update Render,
  redeploy, and re-enter it in the app. No data depends on it.
- Every change must end with a green `build-apk.yml` and a hand-delivered
  artifact URL — the user has repeatedly said they cannot find the APK among the
  green ticks. Give the direct link
  (`https://github.com/rsak0730-cmyk/100-/actions/artifacts/<id>/zip`), never
  "go to the Actions tab".

---

## 10. What the user needs from you

The user is on a phone, on Termux, and cannot navigate GitHub's UI well.
Practical rules learned the hard way:

- Give **one** link that downloads directly. Not a path through the UI.
- When something fails, **ask for the exact error text** rather than guessing
  between causes. Guessing has wasted multiple rounds here.
- Do not claim something works because the code looks right. This project has
  three separate instances of code that compiled, shipped, and silently did
  nothing.
- Prefer proving a claim against the database over reasoning about it:
  `SELECT count(*), max(tg_message_id) FROM vault_items` is ground truth.

**Immediate next step:** install the APK from `1b63976`, upload one small file,
and read the result — then confirm the row in `vault_items`. That is the first
real end-to-end test this project has had.
