package com.aegisvault.app.auth

/**
 * Persists the current TELEVAULT backend session (short-lived access token)
 * in Keystore-backed storage via [KeyValueStore].
 *
 * The session is deliberately separate from the vault unlock: restoring it
 * skips the sign-in screens but never the PIN/recovery step that releases
 * the master key. Expiry is checked against an injectable clock so the
 * renewal/expiry logic is unit-testable.
 */
class AuthSessionStore(
    private val store: KeyValueStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    data class Session(val uid: String, val token: AccessToken)

    fun issue(uid: String, token: AccessToken) {
        store.put(KEY_SESSION, listOf(uid, token.value, token.expiresAtMs.toString()).joinToString("|"))
    }

    fun current(): Session? {
        val raw = store.get(KEY_SESSION) ?: return null
        val parts = raw.split("|")
        if (parts.size != 3) return null
        val expiresAt = parts[2].toLongOrNull() ?: return null
        return Session(parts[0], AccessToken(parts[1], expiresAt))
    }

    /** True when a stored session exists, belongs to [uid], and has not expired. */
    fun isValidFor(uid: String): Boolean {
        val session = current() ?: return false
        return session.uid == uid && clock() < session.token.expiresAtMs
    }

    fun clear() = store.remove(KEY_SESSION)

    private companion object {
        const val KEY_SESSION = "auth_session_v1"
    }
}
