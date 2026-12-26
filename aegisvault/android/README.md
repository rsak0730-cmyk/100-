# AegisVault — Android app

Native Kotlin + Jetpack Compose (Material 3) client for the AegisVault bridge.
Everything is encrypted on the device before it leaves it; the backend only ever
stores ciphertext.

* `compileSdk 35` / `targetSdk 35` / `minSdk 26`
* Kotlin 2.1.0, AGP 8.7.3, Gradle 8.10.2, Compose BOM 2024.12.01
* Media3 1.5.1, Room 2.6.1, Retrofit 2.11.0, OkHttp 4.12.0, Coil 2.7.0
* No DI framework, no KSP beyond Room — keeps clean builds under ~3 minutes.

## Build

```bash
cd aegisvault/android
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest      # JVM tests for crypto + classification
```

The Gradle wrapper (`gradlew`, `gradlew.bat`, `gradle/wrapper/*`) is committed,
so a clean machine or CI runner needs no pre-installed Gradle.

Debug builds are signed with the committed project debug keystore
(`debug.keystore`, public debug password `android`) — never your personal
`~/.android/debug.keystore` — so every build shares one certificate and the
Firebase fingerprints in `../../FIREBASE_SETUP.md` stay valid. Debug only:
never use it for release/distributed builds.

GitHub Actions: [`../.github/workflows/build-apk.yml`](../.github/workflows/build-apk.yml)
runs JDK 17, wrapper validation, unit tests, `assembleDebug`, and uploads the APK
artifact.

## First run

1. Install the APK and open AegisVault.
2. Create a master PIN (6–8 digits). This wraps a freshly generated random
   256-bit vault key — it is **not** derived from the PIN, so changing the PIN
   later never re-encrypts your files.
3. Open **Settings → Connection** and enter:
   * *Backend base URL* — your Render URL, e.g. `https://aegisvault-bridge.onrender.com`
   * *Vault API secret* — the `VAULT_API_SECRET` configured on the server
4. Tap **Wake server** until the badge reads *Online* (Render cold starts take
   up to ~30 s).
5. Use **Add** to pick files, or share files from any other app to AegisVault.

## Architecture

```
core/crypto
  AesCtrEngine        AES-256-CTR with seekable random-access decryption
  VaultCryptoEngine   PBKDF2 → KEK, HKDF purposes, AES-GCM helpers, hex/base64
  MetadataCodec       encrypted filenames + tags (v1:<iv>:<ct>)
  ThumbnailFactory    < 25 KB encrypted thumbnails for images/videos
core/player
  EncryptedStreamDataSource  Media3 DataSource: HTTP Range + on-the-fly decrypt
  RemoteImageLoader          downloads ciphertext, decrypts to a Bitmap in RAM
core/security
  VaultKeyStore       EncryptedSharedPreferences holding the wrapped vault key
  VaultSession        in-memory key split (aes/meta/mac) + lock state
  BiometricGate       BiometricPrompt (BIOMETRIC_STRONG + device credential)
  AutoLockController  30 s background grace, then wipe keys
data/local            Room 2: vault_items, vault_folders, cached_blobs
data/remote           Retrofit contract for the bridge + error envelope mapping
data/repository       Room read path, server sync path, in-memory decryption
domain/usecase        UploadFileUseCase (encrypt-while-uploading), delete originals
ui/                   Neon Glass theme, unlock, vault, viewer, folders, settings
```

### Upload path

```
content:// URI
  → copy to cache (exact length known)
  → EncryptingRequestBody streams AES-256-CTR straight into the multipart socket
  → multipart: file + optional encrypted thumbnail + metadata
  → POST /upload → row in vault_items (Supabase)
  → temp file deleted
```

The ciphertext never touches disk on the device, and the temp copy on the server
is deleted before the HTTP response is written.

### Playback path

```
ExoPlayer seek to T
  → DataSource asks for bytes at T
  → aligned to a 16-byte block boundary
  → GET /stream/:messageId   Range: bytes=<aligned>-(...)
  → 206 Partial Content
  → AES-CTR keystream positioned at block T/16
  → decrypted bytes handed to the decoder (nothing written to disk)
```

Seeking is O(1): no earlier bytes are fetched.

### Security notes

* `FLAG_SECURE` is applied in `MainActivity.onCreate` before `setContent`, so
  screenshots, screen recording and the recents preview are blocked.
* Auto-lock wipes `VaultSession` keys; `VaultKeyStore` only ever holds the
  *wrapped* vault key.
* Room caches decrypted display names so search is instant offline. The cache is
  wiped when the vault is reset; it is never uploaded.
* `android:allowBackup="false"` plus explicit data-extraction rules keep the
  database and preferences out of cloud backups and device transfers.
* The `Authorization` header is redacted in OkHttp logging and never logged by
  the app.

## Permissions

| Permission | Why |
| --- | --- |
| `INTERNET`, `ACCESS_NETWORK_STATE` | talk to the bridge |
| `USE_BIOMETRIC` | BiometricPrompt |
| `READ_MEDIA_IMAGES/VIDEO/AUDIO` | thumbnails for media picked from the gallery |
| `READ_EXTERNAL_STORAGE` (≤ API 32) | same, for older devices |

The photo picker path needs no permission at all on API 33+.

## Troubleshooting

| Symptom | Fix |
| --- | --- |
| *Network unavailable* on unlock | Wake the server in Settings; confirm the URL starts with `https://`. |
| `401` on sync | The API secret in Settings does not match `VAULT_API_SECRET`. |
| Video shows *Could not open* | Check `GET /health?deep=1` on the server; the Telegram session may have expired. |
| *Wrong PIN* | PINs are not recoverable by design. Reinstalling creates a new vault; existing items become unreadable. |
