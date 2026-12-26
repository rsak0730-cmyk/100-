package com.aegisvault.app.auth

/**
 * Persists the current TELEVAULT backend session in Keystore-backed storage
 * via [KeyValueStore].
 *
 * The stored session is the bridge-issued pair from `POST /auth/session`
 * (opaque access token, ~1h + rotating single-use refresh token, ~30d) —
 * NOT the Firebase ID token, which is exchanged once and never persisted.
 * The session is deliberately separate from the vault unlock: restoring it
 * skips the sign-in screens but never the PIN/recovery step that releases
 * the master key. Expiry checks use an injectable clock so the
 * renewal/expiry logic is unit-testable.
 *
 * Format v2: `uid|accessToken|accessExpiresAtMs|refreshToken|refreshExpiresAtMs`.
 * The pre-Batch-3 v1 key (which held a raw Firebase ID token) is ignored and
 * cleared on read: it is not a backend session and must never be presented
 * as one.
 */
class AuthSessionStore(
    private val store: KeyValueStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    data class Session(
        val uid: String,
        val token: AccessToken,
        /** Rotating backend refresh token; empty for local/mock sessions. */
        val refreshToken: String = "",
        /** Epoch ms at which the refresh token stops being accepted. */
        val refreshExpiresAtMs: Long = 0L,
    )

    fun issue(session: Session) {
        store.put(
            KEY_SESSION,
            listOf(
                session.uid,
                session.token.value,
                session.token.expiresAtMs.toString(),
                session.refreshToken,
                session.refreshExpiresAtMs.toString(),
            ).joinToString("|"),
        )
        // A v2 write supersedes any legacy v1 value.
        store.remove(KEY_LEGACY_SESSION)
    }

    /** Local/mock-session convenience (no backend refresh token). */
    fun issue(uid: String, token: AccessToken) = issue(Session(uid, token))

    /** Stores a bridge-issued access+refresh pair for [uid]. */
    fun issueBackend(uid: String, access: AccessToken, refreshToken: String, refreshExpiresAtMs: Long) =
        issue(Session(uid, access, refreshToken, refreshExpiresAtMs))

    fun current(): Session? {
        // Legacy v1 values were Firebase ID tokens, not backend sessions:
        // drop them rather than ever presenting one to the bridge.
        if (store.get(KEY_LEGACY_SESSION) != null) store.remove(KEY_LEGACY_SESSION)
        val raw = store.get(KEY_SESSION) ?: return null
        val parts = raw.split("|")
        if (parts.size != 5) return null
        val expiresAt = parts[2].toLongOrNull() ?: return null
        val refreshExpiresAt = parts[4].toLongOrNull() ?: return null
        return Session(
            uid = parts[0],
            token = AccessToken(parts[1], expiresAt),
            refreshToken = parts[3],
            refreshExpiresAtMs = refreshExpiresAt,
        )
    }

    /** True when a stored session exists, belongs to [uid], and has not expired. */
    fun isValidFor(uid: String): Boolean {
        val session = current() ?: return false
        return session.uid == uid && clock() < session.token.expiresAtMs
    }

    /** The stored access token while unexpired, else null. */
    fun validAccessToken(): String? =
        current()?.let { if (clock() < it.token.expiresAtMs) it.token.value else null }

    /**
     * Stored backend access token regardless of expiry, but only for real
     * backend sessions (ones carrying a refresh token). The OkHttp
     * authenticator compares the rejected token against this value to
     * decide between "retry with the token another thread just refreshed"
     * and "refresh now". Local/mock sessions (no refresh token) return
     * null so legacy handling there is untouched.
     */
    fun storedBackendAccessToken(): String? =
        current()?.takeIf { it.refreshToken.isNotEmpty() }?.token?.value?.takeIf { it.isNotBlank() }

    /** True when [uid]'s access token stays valid for at least [skewMs] more. */
    fun isFreshFor(uid: String, skewMs: Long): Boolean {
        val session = current() ?: return false
        return session.uid == uid && clock() + skewMs < session.token.expiresAtMs
    }

    /** The stored access token while fresh beyond [skewMs], else null. */
    fun freshAccessTokenValue(uid: String, skewMs: Long): String? =
        if (isFreshFor(uid, skewMs)) current()?.token?.value else null

    /** The stored refresh token for [uid] while unexpired, else null. */
    fun validRefreshTokenFor(uid: String): String? =
        current()?.takeIf { it.uid == uid && it.refreshToken.isNotEmpty() }
            ?.let { if (clock() < it.refreshExpiresAtMs) it.refreshToken else null }

    fun clear() {
        store.remove(KEY_SESSION)
        store.remove(KEY_LEGACY_SESSION)
    }

    private companion object {
        const val KEY_SESSION = "auth_session_v2"
        const val KEY_LEGACY_SESSION = "auth_session_v1"
    }
}
