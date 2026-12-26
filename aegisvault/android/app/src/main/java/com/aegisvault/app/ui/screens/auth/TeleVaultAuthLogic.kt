package com.aegisvault.app.ui.screens.auth

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Pure presentation logic for the TELEVAULT auth screens: format hints,
 * password-strength scoring, verification-resend cooldown and the
 * reduced-motion test. Everything here is deterministic and unit-tested
 * off-device (`TeleVaultAuthLogicTest`); the screens only render the results.
 *
 * Submit authority stays in `AuthViewModel` — these helpers drive inline
 * hints and button enablement, never authentication decisions.
 */
object TeleVaultAuthLogic {

    /** Cooldown between verification-email resends. */
    const val RESEND_COOLDOWN_MS: Long = 60_000L

    /**
     * Advisory email shape check for inline hints: one `@`, a non-empty
     * local part, and a dotted domain with non-empty labels, no spaces.
     * Deliberately stricter than the ViewModel's submit-time check so the
     * hint can fire early; it never blocks submission by itself.
     */
    fun isValidEmailFormat(raw: String): Boolean {
        val value = raw.trim()
        if (value.isEmpty() || value.length > 254) return false
        if (value.any { it.isWhitespace() }) return false
        val at = value.indexOf('@')
        if (at <= 0 || at != value.lastIndexOf('@')) return false
        val domain = value.substring(at + 1)
        if (domain.isEmpty() || domain.startsWith('.') || domain.endsWith('.')) return false
        val labels = domain.split('.')
        return labels.size >= 2 && labels.all { it.isNotEmpty() }
    }

    /** Inline hint for the email field: message when malformed, else null. */
    fun emailHint(raw: String): String? {
        if (raw.isBlank()) return null
        return if (isValidEmailFormat(raw)) null else "Enter a valid email address."
    }

    /**
     * Password strength 0..4 from four independent criteria: minimum
     * length (6, the auth floor), comfortable length (10), letters+digits,
     * and a symbol. A plain dictionary word caps at "Fair" (2) by design —
     * length alone should not read as strong.
     */
    fun passwordStrength(password: String): Int {
        if (password.isEmpty()) return 0
        var score = 0
        if (password.length >= 6) score++
        if (password.length >= 10) score++
        val hasLetter = password.any { it.isLetter() }
        val hasDigit = password.any { it.isDigit() }
        if (hasLetter && hasDigit) score++
        if (password.any { !it.isLetterOrDigit() }) score++
        return score.coerceIn(0, 4)
    }

    /** Meter label for [passwordStrength]; null for an empty field. */
    fun passwordStrengthLabel(password: String): String? {
        if (password.isEmpty()) return null
        return when (passwordStrength(password)) {
            0 -> "Too short"
            1 -> "Weak"
            2 -> "Fair"
            3 -> "Strong"
            else -> "Excellent"
        }
    }

    /** True when the confirmation field has been filled in and disagrees. */
    fun confirmMismatch(password: String, confirm: String): Boolean =
        confirm.isNotEmpty() && password != confirm

    /** True when another verification email may be sent at [nowMs]. */
    fun canResendVerification(lastSentAtMs: Long, nowMs: Long, cooldownMs: Long = RESEND_COOLDOWN_MS): Boolean =
        lastSentAtMs <= 0L || nowMs - lastSentAtMs >= cooldownMs

    /** Whole seconds left in the resend cooldown (0 when resend is allowed). */
    fun resendRemainingSeconds(lastSentAtMs: Long, nowMs: Long, cooldownMs: Long = RESEND_COOLDOWN_MS): Int {
        if (canResendVerification(lastSentAtMs, nowMs, cooldownMs)) return 0
        val remainingMs = cooldownMs - (nowMs - lastSentAtMs)
        return ((remainingMs + 999L) / 1000L).toInt()
    }

    /** The OS reports animator scale 0 when animations are disabled. */
    fun isReducedMotionScale(animatorScale: Float): Boolean = animatorScale == 0f
}

/**
 * Show/hide state for a password field.Kept as a tiny state holder so the
 * toggle behaviour (and its semantics copy) is testable without a UI harness:
 * the text field renders `PasswordVisualTransformation` while [obscured].
 */
class PasswordVisibilityState {

    var visible: Boolean by mutableStateOf(false)
        private set

    val obscured: Boolean get() = !visible

    fun toggle() {
        visible = !visible
    }

    /** Screen-reader label for the visibility toggle button. */
    fun toggleContentDescription(): String =
        if (visible) "Hide password" else "Show password"
}
