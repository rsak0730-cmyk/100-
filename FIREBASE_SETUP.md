# TELEVAULT × Firebase — setup guide

Status: **Batch 1 (Android) + Batch 2 (backend auth) shipped, both gated
off by default.** The liquid sign-in UI and auth abstraction are in the
app; the bridge can now verify Firebase ID tokens and issue short-lived
TELEVAULT sessions. Firebase itself is **not yet configured** (no
`google-services.json` in the repo, no `FIREBASE_PROJECT_ID` on the
server), so the app still uses the local demo (mock) provider behind
Settings → *Liquid sign-in preview*, and the bridge keeps its legacy
shared-secret gate. Mandatory sign-in stays **off** until the
existing-owner migration completes and the Android client sends session
tokens (Batch 3).

## Audit facts (from the repo)

| Item | Value |
|---|---|
| Application ID (all build types) | `com.aegisvault.app` — the old `.debug` suffix is **gone**, so debug and release register as one Firebase Android app |
| Namespace | `com.aegisvault.app` |
| App module path | `aegisvault/android/app` (Gradle `:app`) |
| `google-services.json` path | `aegisvault/android/app/google-services.json` (**absent — owner to add**) |
| Release signing | **None configured.** The `release` build type is intentionally unsigned (`app-release-unsigned.apk` will not install) until a real release keystore exists. No release keystore, passwords, or CI signing secrets exist in the repo, and none may be committed. |
| Debug signing | **One fixed project debug keystore**: `aegisvault/android/debug.keystore` (PKCS12, alias `androiddebugkey`, public debug password `android` — the standard Android debug credentials). Every local and CI debug build now carries the same certificate, so fingerprints are stable and Android accepts CI→CI updates. **Debug only** — never sign a distributed/release build with it; rotate it (and re-register fingerprints) if this repo is ever made public. |

### Fingerprints to register in Firebase Console

These come from the committed project debug keystore above, so they are the
same on your PC and in CI. Register **both** in the (single) Android app
`com.aegisvault.app`:

| Fingerprint | Value |
|---|---|
| SHA-1 | `5C:94:CF:1F:3B:BE:50:CA:9D:AB:92:2F:FC:8C:0F:5D:D3:25:46:5C` |
| SHA-256 | `EE:48:22:BF:6B:4D:4B:C4:58:3D:64:B8:E8:C6:A4:31:02:8F:F7:B8:4E:5A:FF:E8:CA:E0:C4:DB:F7:E5:C5:27` |

Verify them yourself any time (no need to trust this table):

```bash
keytool -list -v -keystore aegisvault/android/debug.keystore -alias androiddebugkey -storepass android
# Release (once a release keystore exists — never commit it):
keytool -list -v -keystore <release>.jks -alias <your-alias>
```

Note the one-time install consequence on a phone that already has the old
build: the old package was `com.aegisvault.app.debug`, the new one is
`com.aegisvault.app`, so they install **side by side** as two apps with
separate local vault data. Sync/confirm anything you need from the old
install (or just delete it) — do not assume data carried over.

## Firebase Console setup (owner, ~10 minutes)

1. Create/select a Firebase project (or use an existing one you own).
   Verify ownership first: this repo is `rsak0730-cmyk/100-`; only ever
   add config from a project you control. `google-services.json` is not a
   secret credential, but it is project-specific — commit only your own.
2. **Add app → Android**: package name **`com.aegisvault.app`** only —
   debug builds no longer carry a `.debug` suffix. Add the SHA-1 and
   SHA-256 fingerprints from the table above (required for Google
   Sign-In; stable across your PC and CI thanks to the project debug
   keystore).
3. Download `google-services.json` → place at
   `aegisvault/android/app/google-services.json`. The build applies the
   google-services plugin **only when this file exists**; without it,
   builds still succeed and auth falls back to the demo provider.
4. **Authentication → Sign-in method**: enable *Email/Password* and
   *Google*. For Google, ensure a support email + the OAuth web client
   are generated (Firebase creates the web client ID automatically; the
   Android plugin exposes it as `default_web_client_id`, which the app
   reads by resource name — no IDs are hardcoded).
5. Optional but recommended: **App Check** (Play Integrity) before any
   public release.

## Backend (Batch 2 — implemented, gated off)

The bridge now ships the full account-auth surface in
`aegisvault/server/src/auth/` + `src/store/AccountStore.js`:

- `POST /auth/session` — accepts a Firebase **ID token only**, verifies it
  server-side (RS256 signature against Google's published SecureToken
  certificates; issuer, audience, expiry, issued-at checked against
  `FIREBASE_PROJECT_ID`), keys the account by the verified UID claim —
  never by a client-supplied id or by email — and issues a short-lived
  TELEVAULT session: opaque access token (1h, stored SHA-256-hashed) +
  rotating single-use refresh token (30d). Reuse of a rotated refresh
  token revokes every session for that account.
- `POST /auth/refresh`, `POST /auth/logout`, `POST /auth/logout-all`,
  `GET /auth/me`, `GET /auth/devices` — renewal, revocation, device list.
- `PUT/GET /auth/recovery-envelope` — per-account slot for the OPAQUE
  client-encrypted recovery envelope. The server stores ciphertext it
  cannot decrypt; the key material never leaves the device.
- Without `FIREBASE_PROJECT_ID`, `POST /auth/session` answers
  `501 AUTH_NOT_CONFIGURED` and everything else is unchanged.

Verification uses Google's public signing certificates with `node:crypto`
(zero new dependencies, nothing to install). The Admin SDK is **not**
required for verification; it becomes necessary only for later user
management (explicit account linking, refresh-token revocation at
Firebase level, disabling users). If/when added, its service-account key
lives only in the Render dashboard env — never in git.

Environment variables (Render dashboard → Environment):

| Variable | Purpose |
|---|---|
| `FIREBASE_PROJECT_ID` | Required to enable `/auth/session`; token audience/issuer |
| `AUTH_REQUIRED` | `true` only after existing-owner migration: vault routes then require TELEVAULT sessions and reject the legacy secret |
| `AUTH_ACCESS_TTL_SEC` | Access-token lifetime (default 3600) |
| `AUTH_REFRESH_TTL_SEC` | Refresh-token lifetime (default 2592000 = 30d) |

**Still deferred (Batch 2b/3, deliberately):** per-item ownership
enforcement on the existing vault routes (needs an `owner_id` migration
on the deployed database plus the client sending session tokens —
Batch 3), account linking by verified provider identity, and the
existing-owner migration flow itself. Until those ship, do NOT set
`AUTH_REQUIRED=true` on the live bridge.

## Existing-owner migration (planned, gated)

1. Sign in with Firebase (owner account).
2. Unlock the original vault master key with the existing PIN/recovery.
3. Write the recovery envelope **for that same key** (no key rotation).
4. Verify recovery restores the identical key fingerprint.
5. Associate the existing vault rows with the owner account server-side.
6. Only then set `authGateMandatory` / backend `AUTH_REQUIRED`.

If the original master key is unavailable, old files are unrecoverable by
design — the app must say so plainly instead of implying otherwise.

## What "configured" changes in the app

- `AppContainer.authProvider` prefers Firebase when FirebaseApp
  initialises (i.e. `google-services.json` was present at build time).
- Settings → *Liquid sign-in preview* then exercises the real provider.
- The gate becomes mandatory only via the migration in `SecureSettings`
  (`authGateMandatory`), never automatically.
