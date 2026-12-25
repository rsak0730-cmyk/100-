# TELEVAULT × Firebase — setup guide

Status: **Batch 1 (Android foundation) shipped.** The liquid sign-in UI and
auth abstraction are in the app; Firebase itself is **not yet configured**
(no `google-services.json` in the repo), so the app currently uses the
local demo (mock) provider behind Settings → *Liquid sign-in preview*.
Backend account endpoints + Firebase ID-token verification are Batch 2.
Mandatory sign-in (gate in front of vault unlock) stays **off** until the
existing-owner migration completes.

## Audit facts (from the repo)

| Item | Value |
|---|---|
| Application ID (release) | `com.aegisvault.app` |
| Application ID (debug builds) | `com.aegisvault.app.debug` (`.debug` suffix in `app/build.gradle.kts`) |
| Namespace | `com.aegisvault.app` |
| App module path | `aegisvault/android/app` (Gradle `:app`) |
| `google-services.json` path | `aegisvault/android/app/google-services.json` (**absent — owner to add**) |
| Release signing | **None configured.** `release` build type is debug-signed so `assembleRelease` works without secrets. No keystore, passwords, or CI signing secrets exist in the repo. |
| Debug signing | Default Android debug key (`~/.android/debug.keystore`), generated per machine — **not in the repo, fingerprints differ per machine** until a fixed debug keystore is adopted (below). |

### Fingerprints to register in Firebase Console

Generate from the exact keystore used to sign the builds you will test with:

```bash
# Debug (per developer machine):
keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey

# Release (once a release keystore exists):
keytool -list -v -keystore <release>.jks -alias <your-alias>
```

Take the SHA-1 **and** SHA-256 hex strings. Register **both** application
IDs (`com.aegisvault.app` and `com.aegisvault.app.debug`) in the Firebase
Android app settings, or drop the `.debug` suffix. Because CI runners
generate ephemeral debug keys, the robust path is: create ONE debug
keystore, keep it out of git (password manager / CI secret), and use it
locally and in CI so fingerprints are stable.

## Firebase Console setup (owner, ~10 minutes)

1. Create/select a Firebase project (or use an existing one you own).
   Verify ownership first: this repo is `rsak0730-cmyk/100-`; only ever
   add config from a project you control. `google-services.json` is not a
   secret credential, but it is project-specific — commit only your own.
2. **Add app → Android**: package names `com.aegisvault.app` (and
   `com.aegisvault.app.debug` for debug builds). Add the SHA-1/SHA-256
   fingerprints generated above (required for Google Sign-In).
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

## Backend (Batch 2 — not yet implemented)

Planned environment variables for the Node bridge (Render dashboard →
Environment). **Do not set these until the backend batch ships** — the
current bridge ignores them:

| Variable | Purpose |
|---|---|
| `FIREBASE_PROJECT_ID` | Verifies ID-token audience/issuer |
| `FIREBASE_SERVICE_ACCOUNT_JSON` | Admin SDK credentials (secret — Render env only, never git) |
| `AUTH_REQUIRED` | `true` only after existing-owner migration succeeds |

The backend will verify Firebase ID tokens (issuer, audience, expiry)
with the Admin SDK before issuing short-lived TELEVAULT sessions, and
will enforce per-account isolation on every endpoint. Until then the
bridge keeps its existing single-owner bearer model.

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
