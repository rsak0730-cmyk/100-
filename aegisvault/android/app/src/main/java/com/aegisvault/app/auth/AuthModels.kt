package com.aegisvault.app.auth

/**
 * Authentication domain types.
 *
 * Authentication only answers "who is this?" — it knows nothing about vault
 * keys. The PIN/recovery layer (existing UnlockViewModel) remains solely
 * responsible for unlocking the master key, per the separation the product
 * requires: a Firebase session can never decrypt a file by itself.
 */
data class AuthUser(
    val uid: String,
    val email: String?,
    val emailVerified: Boolean,
    val providers: List<String> = emptyList(),
)

/** Short-lived access token for the TELEVAULT backend session. */
data class AccessToken(
    val value: String,
    /** Epoch ms at which the token stops being accepted. */
    val expiresAtMs: Long,
)

sealed interface AuthResult {
    data class Success(val user: AuthUser) : AuthResult

    /** Firebase is not configured in this build (no google-services.json). */
    data object NotConfigured : AuthResult

    /** User-facing, enumeration-safe failure message. */
    data class Error(val message: String) : AuthResult

    /** The user dismissed a system picker (Google account chooser). */
    data object Cancelled : AuthResult
}

enum class ProviderKind { MOCK, FIREBASE }
