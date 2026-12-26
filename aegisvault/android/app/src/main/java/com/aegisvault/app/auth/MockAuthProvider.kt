package com.aegisvault.app.auth

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Local-only demo auth provider with production-shaped semantics.
 *
 * Exists so the liquid sign-in experience (and its tests) work before a
 * Firebase project is configured. It is NOT a security boundary: accounts
 * live in the app's encrypted prefs on this device only, passwords are
 * stored as salted SHA-256 hashes (never plaintext), "verification" and
 * "password reset" are simulated flags, and Google sign-in creates a demo
 * account. Labelled MOCK everywhere it surfaces. The real
 * [FirebaseAuthProvider] replaces it wholesale once configured; nothing in
 * the UI or ViewModel knows the difference.
 */
class MockAuthProvider(
    private val store: KeyValueStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val random: SecureRandom = SecureRandom(),
) : AuthProvider {

    override val kind: ProviderKind = ProviderKind.MOCK
    override val isConfigured: Boolean = true

    private data class Record(
        val uid: String,
        val email: String,
        val saltHex: String,
        val hashHex: String,
        val verified: Boolean,
        val providers: List<String>,
        val createdAtMs: Long,
        /** Simulated: a verification mail is "in flight" to the inbox. */
        val verificationPending: Boolean = false,
        val displayName: String? = null,
    ) {
        fun encode(): String = listOf(
            "v1", uid, email, saltHex, hashHex,
            if (verified) "1" else "0",
            providers.joinToString("+"),
            createdAtMs.toString(),
            if (verificationPending) "1" else "0",
            displayName?.let { escape(it) } ?: "",
        ).joinToString("|")

        fun toUser() = AuthUser(
            uid = uid,
            email = email,
            emailVerified = verified,
            providers = providers,
            displayName = displayName,
            createdAtMs = createdAtMs.takeIf { it > 0 },
        )

        companion object {
            /** Escapes a free-text field for the pipe-delimited v1 record. */
            fun escape(value: String): String =
                value.replace("%", "%25").replace("|", "%7C")

            fun unescape(value: String): String =
                value.replace("%7C", "|").replace("%25", "%")

            fun decode(raw: String): Record? {
                val p = raw.split("|")
                // v1 records predate displayName (9 fields); read both.
                if ((p.size != 9 && p.size != 10) || p[0] != "v1") return null
                return Record(
                    uid = p[1], email = p[2], saltHex = p[3], hashHex = p[4],
                    verified = p[5] == "1",
                    providers = p[6].split("+").filter { it.isNotEmpty() },
                    createdAtMs = p[7].toLongOrNull() ?: 0L,
                    verificationPending = p[8] == "1",
                    displayName = p.getOrNull(9)?.takeIf { it.isNotEmpty() }?.let { unescape(it) },
                )
            }
        }
    }

    private fun keyFor(email: String) = "mock_acct|" + email.trim().lowercase()
    private fun recordFor(email: String): Record? =
        store.get(keyFor(email))?.let { Record.decode(it) }

    private fun save(record: Record) = store.put(keyFor(record.email), record.encode())

    private fun uidFor(email: String): String {
        val digest = sha256(email.trim().lowercase().toByteArray(Charsets.UTF_8))
        return "mock-" + digest.take(16)
    }

    private fun hashPassword(saltHex: String, password: String): String =
        sha256(saltHex.toByteArray(Charsets.UTF_8) + password.toByteArray(Charsets.UTF_8))

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    override suspend fun createAccount(email: String, password: String): AuthResult {
        val cleanEmail = email.trim()
        if (!cleanEmail.contains("@")) {
            return AuthResult.Error("Enter a valid email address.")
        }
        if (password.length < MIN_PASSWORD_LENGTH) {
            return AuthResult.Error(
                "Password is too short — use at least $MIN_PASSWORD_LENGTH characters.",
            )
        }
        if (recordFor(cleanEmail) != null) {
            return AuthResult.Error("An account with this email already exists. Try signing in.")
        }
        val salt = ByteArray(16).also { random.nextBytes(it) }
            .joinToString("") { "%02x".format(it) }
        val record = Record(
            uid = uidFor(cleanEmail),
            email = cleanEmail,
            saltHex = salt,
            hashHex = hashPassword(salt, password),
            verified = false,
            providers = listOf("password"),
            createdAtMs = clock(),
        )
        save(record)
        setCurrent(record)
        return AuthResult.Success(record.toUser())
    }

    override suspend fun signInWithEmail(email: String, password: String): AuthResult {
        val record = recordFor(email)
        // One message for unknown account and wrong password alike: the
        // response must not reveal whether the account exists.
        if (record == null ||
            !MessageDigest.isEqual(
                record.hashHex.toByteArray(Charsets.UTF_8),
                hashPassword(record.saltHex, password).toByteArray(Charsets.UTF_8),
            )
        ) {
            return AuthResult.Error(INVALID_CREDENTIALS_MESSAGE)
        }
        setCurrent(record)
        return AuthResult.Success(record.toUser())
    }

    override suspend fun signInWithGoogle(context: android.content.Context): AuthResult =
        signInWithDemoGoogle()

    /** Demo Google identity, split out so JVM tests need no Android Context. */
    internal suspend fun signInWithDemoGoogle(): AuthResult {
        // Demo only: no real Google account is involved. Creates (once) a
        // stable demo identity so provider-specific flows can be exercised.
        val email = DEMO_GOOGLE_EMAIL
        val existing = recordFor(email)
        val record = existing ?: Record(
            uid = uidFor(email),
            email = email,
            saltHex = "",
            hashHex = "",
            verified = true,
            providers = listOf("google.com", "password"),
            createdAtMs = clock(),
        ).also { save(it) }
        setCurrent(record)
        return AuthResult.Success(record.toUser())
    }

    override suspend fun sendVerificationEmail(): AuthResult {
        val current = currentRecord()
            ?: return AuthResult.Error("You're not signed in. Sign in first.")
        save(current.copy(verificationPending = true))
        return AuthResult.Success(current.toUser())
    }

    override suspend fun sendPasswordReset(email: String): AuthResult {
        // Enumeration-safe: always success. In demo mode no email is sent;
        // the flag models "the mail would have arrived".
        val record = recordFor(email)
        if (record != null) {
            // Nothing to persist beyond existence; the demo has no inbox.
        }
        return AuthResult.Success(AuthUser(uid = "", email = email.trim(), emailVerified = false))
    }

    override suspend fun reloadCurrentUser(): AuthResult {
        val current = currentRecord()
            ?: return AuthResult.Error("Your session has expired. Please sign in again.")
        // Simulated link click: if a verification mail is "in flight", the
        // reload observes it as completed — exactly how the real reload
        // observes Firebase's server-side flag.
        val refreshed = if (current.verificationPending && !current.verified) {
            current.copy(verified = true, verificationPending = false).also { save(it) }
        } else {
            current
        }
        return AuthResult.Success(refreshed.toUser())
    }

    override suspend fun updateDisplayName(displayName: String): AuthResult {
        val current = currentRecord()
            ?: return AuthResult.Error("Your session has expired. Please sign in again.")
        val clean = displayName.trim().take(80)
        val updated = current.copy(displayName = clean.takeIf { it.isNotEmpty() })
        save(updated)
        return AuthResult.Success(updated.toUser())
    }

    override suspend fun changePassword(currentPassword: String, newPassword: String): AuthResult {
        val current = currentRecord()
            ?: return AuthResult.Error("Your session has expired. Please sign in again.")
        if (newPassword.length < MIN_PASSWORD_LENGTH) {
            return AuthResult.Error(
                "Password is too short — use at least $MIN_PASSWORD_LENGTH characters.",
            )
        }
        val matches = MessageDigest.isEqual(
            current.hashHex.toByteArray(Charsets.UTF_8),
            hashPassword(current.saltHex, currentPassword).toByteArray(Charsets.UTF_8),
        )
        if (!matches) return AuthResult.Error("Current password is incorrect.")
        val updated = current.copy(hashHex = hashPassword(current.saltHex, newPassword))
        save(updated)
        return AuthResult.Success(updated.toUser())
    }

    override suspend fun accessToken(): AccessToken? {
        val current = currentRecord() ?: return null
        val token = "mock-session-" + ByteArray(12).also { random.nextBytes(it) }
            .joinToString("") { "%02x".format(it) }
        // Demo TTL; the real provider returns Firebase ID tokens (~1 h).
        return AccessToken(token, clock() + MOCK_TOKEN_TTL_MS)
    }

    override fun currentUser(): AuthUser? = currentRecord()?.toUser()

    override fun signOut() {
        store.remove(KEY_CURRENT)
    }

    private fun currentRecord(): Record? {
        val email = store.get(KEY_CURRENT) ?: return null
        return recordFor(email)
    }

    private fun setCurrent(record: Record) {
        store.put(KEY_CURRENT, record.email)
    }

    companion object {
        const val MIN_PASSWORD_LENGTH = 6
        const val INVALID_CREDENTIALS_MESSAGE = "Invalid email or password."
        const val DEMO_GOOGLE_EMAIL = "demo.google@gmail.com"
        private const val MOCK_TOKEN_TTL_MS = 24L * 60 * 60 * 1000
        private const val KEY_CURRENT = "mock_current"
    }
}
