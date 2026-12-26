# TELEVAULT × Firebase — setup guide

Status: **Batches 1–3 implemented and CI-verified** (backend CI
`51928097479` + rerun `51930411359`, Android CI `51928311316`, real-Firebase
build CI `51929894273` — plugin applied, Firebase resources verified inside
the APK, signer SHA-256 matches the committed debug keystore). Batch 1: liquid sign-in UI + auth
abstraction. Batch 2: bridge verifies Firebase ID tokens and issues
short-lived TELEVAULT sessions. Batch 3 (below): the Android client
exchanges Firebase ID tokens for bridge sessions, stores/refreshes them
securely, revokes on sign-out, and prefers session tokens on vault routes
with the legacy secret as fallback. The owner has configured Firebase
project **`televault-2505e`** (Android app `com.aegisvault.app`, SHA-1/256
registered, Email/Password + Google enabled).

`google-services.json` is now in the repo (project `televault-2505e`,
two Android clients; the `com.aegisvault.app` client's OAuth type-1
`certificate_hash` exactly equals the committed debug keystore SHA-1, and
CI verifies the plugin-generated Firebase resources inside the APK).
Live Google Sign-In on a real device is still **pending owner testing** —
not yet claimed as passed. `AUTH_REQUIRED=false` stays until the
existing-owner migration (last section) is verified.

## Audit facts (from the repo)

| Item | Value |
|---|---|
| Application ID (all build types) | `com.aegisvault.app` — the old `.debug` suffix is **gone**, so debug and release register as one Firebase Android app |
| Namespace | `com.aegisvault.app` |
| App module path | `aegisvault/android/app` (Gradle `:app`) |
| `google-services.json` path | `aegisvault/android/app/google-services.json` (**present** — project `televault-2505e`; CI fails the build if its generated resources are missing from the APK) |
| Firebase project ID | `televault-2505e` (owner-configured; baked into `render.yaml` as `FIREBASE_PROJECT_ID`) |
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

## Firebase Console setup (owner — done except step 3)

Done by the owner: project `televault-2505e`, Android app registered,
SHA-1/SHA-256 fingerprints added, Email/Password + Google enabled.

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
   `aegisvault/android/app/google-services.json` in the repo and push it
   (**done** — verified: project/package match, OAuth type-1 cert hash =
   debug keystore SHA-1, CI `51929894273` confirms plugin resources in
   the APK). The build applies the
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
  token revokes every session for that account. Identities carrying an
  **unverified email address get no session** (`403 EMAIL_NOT_VERIFIED`)
  — server-side enforcement behind the client's verify gate.
- Vault routes in transitional mode (`AUTH_REQUIRED=false`) accept **either**
  the legacy shared secret (unchanged behaviour for existing installs) **or**
  a TELEVAULT session token (with `req.account` attached). `AUTH_REQUIRED=true`
  accepts session tokens only. **Deploy order:** redeploy the bridge with
  this dual-accept before installing an APK that prefers session tokens.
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
| `FIREBASE_PROJECT_ID` | Required to enable `/auth/session`; token audience/issuer. Set to `televault-2505e` (baked into `render.yaml`; confirm it appears in the Render dashboard after deploy) |
| `AUTH_REQUIRED` | `true` only after existing-owner migration: vault routes then require TELEVAULT sessions and reject the legacy secret |
| `AUTH_ACCESS_TTL_SEC` | Access-token lifetime (default 3600) |
| `AUTH_REFRESH_TTL_SEC` | Refresh-token lifetime (default 2592000 = 30d) |

**Batch 3 (Android client ↔ bridge sessions) is implemented:** after a
verified Firebase sign-in the app exchanges the ID token at
`POST /auth/session`, stores the access+refresh pair in Keystore-backed
storage (`AuthSessionStore` v2; legacy v1 Firebase-token values are
discarded), rotates via `/auth/refresh` on restore when the access token
has expired, and revokes via `POST /auth/logout` on sign-out. Vault calls
prefer the session token and fall back to the legacy secret
(`AppContainer.vaultBearer()`), so nothing breaks while the bridge runs
in transitional mode. Restoration routes unverified email identities to
the verify screen — they can never skip the gate by restarting the app.
Existing Telegram files, metadata, and PIN-wrapped vault keys are
untouched by all of this (identity and vault unlock stay separate).

**Still deferred (deliberately):** per-item ownership enforcement on the
existing vault items (needs an `owner_id` backfill on the deployed
database — migration step 5 below — before filtering by account, or the
existing owner's files would be hidden/inaccessible), and account linking
by verified provider identity (Admin SDK). Account/session/recovery-
envelope isolation per verified UID is already enforced. Until the
migration is verified end-to-end (owner account → same vault key → files
visible), do NOT set `AUTH_REQUIRED=true` on the live bridge.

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
  initialises (i.e. `google-services.json` was present at build time);
  without the file the mock provider is used and no backend exchange runs.
- With Firebase configured + `google-services.json` present:
  - Google Sign-In via Credential Manager, email/password registration
    (+ verification email) and login, password reset — all in the liquid
    screens, backed by `FirebaseAuthProvider`.
  - On verified sign-in/restore, the ID token is exchanged for a bridge
    session (`BackendAuthClient`); access+refresh are stored encrypted,
    refreshed by rotation when expired, and revoked on sign-out.
  - Vault requests prefer the backend session token, falling back to the
    legacy secret — deploy the bridge (transitional dual-accept) first.
- The gate becomes mandatory only via the migration in `SecureSettings`
  (`authGateMandatory`), never automatically. `AUTH_REQUIRED` on the
  bridge is flipped separately, only after migration step 5.

## TELEVAULT intro/auth redesign (2026-12-26)

Presentation-only upgrade: cinematic welcome → four-page onboarding →
premium login/register/verification/reset screens, over the unchanged
Firebase + Credential Manager + bridge-session stack above. Routing:

- First install: Welcome → Onboarding → Login → PIN unlock → Home.
- Returning logged-out: Login → Home (intro completion persisted in
  `SecureSettings.introCompleted`; Settings → Appearance → "Welcome tour"
  replays it).
- Returning authenticated: straight to unlock/Home — established installs
  (completed intro, live session, or a pre-intro vault that already
  configured its server secret) skip the intro permanently. See
  `EntryDecisionTest`.
- Registration: Login → Register → Verify email → Home once verified.
  Unverified accounts are refused by the bridge (`403 EMAIL_NOT_VERIFIED`)
  and routed back to the verify screen on restore — never bypassed by UI
  state.
- Recovery: Login → Forgot password → confirmation → Login. Reset requests
  keep Firebase's enumeration-resistant generic copy.

`AUTH_REQUIRED` remains `false`; no ownership migration was performed and
no keys, Room data or Telegram files were touched by the redesign.

## Live acceptance checklist (owner device + mailbox)

A green APK build is **not** proof these flows work live. Status key:
**unit-tested** = covered by JVM tests / server tests; **awaiting owner** =
needs a real device, mailbox and Firebase console state.

| # | Scenario | Status |
|---|---|---|
| 1 | Register a test email, receive the verification message | Provider path unit-tested (`FirebaseAuthProvider` real calls; UI in `TeleVaultRegisterScreen`). **Awaiting owner:** register a throwaway address in the app and confirm the mail arrives (check spam). |
| 2 | Open the verification link | **Awaiting owner** (mailbox action). |
| 3 | Refresh verification status in the app ("I've verified") | Reload logic unit-tested via the mock provider harness. **Awaiting owner** on device. |
| 4 | Backend session creation succeeds | Server exchange/verification unit-tested (`authSessions.test.js`, 225 server tests). **Awaiting owner:** after step 3, confirm a row appears in `vault_accounts` (Supabase) — that proves the live exchange. |
| 5 | Close/reopen app, session restores without sign-in | Restore logic unit-tested (`AuthViewModelBackendTest`). **Awaiting owner** on device. |
| 6 | Log out, log back in (password) | Session revoke/rotation unit-tested both sides. **Awaiting owner.** |
| 7 | Google sign-in with a real account | Credential Manager path is real Firebase code; project/package/signer verified by CI (`Build AegisVault APK` checks resources.arsc + signer SHA-256). **Awaiting owner:** confirm Google provider enabled (below), then sign in with a real Google account. Cancel the picker once to confirm no fake success. |
| 8 | Password reset: request, open mail, set new password, log in with it | Provider path unit-tested; generic confirmation copy preserved. **Awaiting owner** (mailbox + login with the new password). |
| 9 | Unverified account cannot reach protected endpoints | Server-enforced and tested (`403 EMAIL_NOT_VERIFIED`); app routes unverified identities to the verify screen on sign-in and on restore. **Awaiting owner** spot-check: register, skip verification, reopen app → verify screen, not the vault. |
| 10 | Wrong password / offline errors show real failures, never fake success | Error mapping unit-tested (enumeration-resistant copy). **Awaiting owner** spot-check with airplane mode. |

Do not mark authentication production-ready until steps 1–9 pass on a real
device with a real mailbox.

## Firebase console configuration (verify once)

Repo-side config is verified (`google-services.json`: project
`televault-2505e`, package `com.aegisvault.app`, Android OAuth client with
the committed debug keystore SHA-1; CI re-verifies the signer on every
build). Console-side state cannot be seen from the repo — confirm:

- Authentication → Sign-in method: **Google** and **Email/Password**
  providers enabled.
- Authentication → Settings → **Authorized domains** includes
  `televault-2505e.firebaseapp.com` (add a custom domain only if you
  configure one below).
- Project Settings → Android app `com.aegisvault.app` has SHA-1
  `5C:94:CF:1F:3B:BE:50:CA:9D:AB:92:2F:FC:8C:0F:5D:D3:25:46:5C` and SHA-256
  `EE:48:22:BF:6B:4D:4B:C4:58:3D:64:B8:E8:C6:A4:31:02:8F:F7:B8:4E:5A:FF:E8:CA:E0:C4:DB:F7:E5:C5:27`
  (the committed fixed debug keystore). The legacy
  `com.aegisvault.app.debug` OAuth client in `google-services.json` is
  unused — safe to delete in the console for hygiene.
- Bridge env `FIREBASE_PROJECT_ID=televault-2505e` matches the Android
  project (already in `render.yaml`); the bridge verifies RS256 signature,
  issuer `https://securetoken.google.com/televault-2505e`, audience,
  expiry and `email_verified` server-side (`idTokenVerifier.js` +
  `sessionService.js`).

## Email branding & sending domain

- Default sender for verification/reset mail is
  `noreply@televault-2505e.firebaseapp.com`, and action links land on
  Firebase-hosted pages. **Changing the app display name does not change
  the sender address.**
- Templates (subject, body, logo, colours) are editable in Firebase
  console → Authentication → Templates for: email verification, password
  reset, and account-change notifications (password/email changes).
- A branded **From** address (e.g. `no-reply@televault.example`) requires a
  **custom domain**: verify the domain in Identity Platform / Firebase Auth
  custom-domain settings and publish the SPF/DKIM (and DMARC) DNS records
  it provides. A custom domain can also brand the action-link pages
  themselves. Until then, verification/reset mail legitimately comes from
  the `firebaseapp.com` sender.
