package com.aegisvault.app.auth

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * State machine for the liquid sign-in flow.
 *
 * Authentication is a gate in FRONT of the existing vault unlock, never a
 * replacement for it: reaching `authenticated = true` here only swaps the
 * sign-in screens for the PIN unlock that releases the master key. This
 * class therefore never touches keys, Room, or the repository.
 *
 * Session restoration: a still-valid stored session (or a live provider
 * session whose token can be refreshed) skips sign-in entirely — no
 * "Remember me" checkbox, restoration is the default, sign-out is explicit.
 */
class AuthViewModel(
    private val provider: AuthProvider,
    private val sessions: AuthSessionStore,
    private val scope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    enum class Screen { WELCOME, LOGIN, CREATE_ACCOUNT, FORGOT_PASSWORD, VERIFY_EMAIL }

    data class UiState(
        val screen: Screen = Screen.WELCOME,
        val email: String = "",
        val password: String = "",
        val confirmPassword: String = "",
        val busy: Boolean = false,
        val error: String? = null,
        val notice: String? = null,
        val user: AuthUser? = null,
        /** Sign-in succeeded; the auth gate lifts (vault unlock follows). */
        val authenticated: Boolean = false,
        /** Brief success animation before the gate lifts. */
        val showSuccess: Boolean = false,
        val isConfigured: Boolean = true,
        val isMock: Boolean = false,
    )

    private val _state = MutableStateFlow(
        UiState(isConfigured = provider.isConfigured, isMock = provider.kind == ProviderKind.MOCK),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    init {
        restoreSession()
    }

    // --- field edits -------------------------------------------------------

    fun onEmailChange(value: String) = _state.update { it.copy(email = value, error = null) }
    fun onPasswordChange(value: String) = _state.update { it.copy(password = value, error = null) }
    fun onConfirmPasswordChange(value: String) =
        _state.update { it.copy(confirmPassword = value, error = null) }

    fun navigate(screen: Screen) =
        _state.update { it.copy(screen = screen, error = null, notice = null, password = "", confirmPassword = "") }

    fun dismissError() = _state.update { it.copy(error = null) }

    // --- session restoration -------------------------------------------------

    private fun restoreSession() {
        val user = provider.currentUser() ?: return
        scope.launch {
            val token = provider.accessToken()
            if (token != null) {
                sessions.issue(user.uid, token)
                _state.update { it.copy(user = user, authenticated = sessions.isValidFor(user.uid)) }
            } else if (sessions.isValidFor(user.uid)) {
                _state.update { it.copy(user = user, authenticated = true) }
            }
            // A live identity without a renewable session is treated as
            // signed out: the user simply signs in again (no data is lost —
            // the vault layer below is untouched either way).
        }
    }

    // --- actions -------------------------------------------------------------

    fun submitSignIn() {
        val s = _state.value
        if (!validateEmail(s.email) || s.password.isEmpty()) return
        setBusy(true)
        scope.launch {
            handleResult(
                provider.signInWithEmail(s.email, s.password),
                onSuccess = { user -> afterIdentity(user) },
            )
        }
    }

    fun submitCreateAccount() {
        val s = _state.value
        if (!validateEmail(s.email)) return
        if (s.password.length < MIN_PASSWORD_LENGTH) {
            _state.update {
                it.copy(error = "Password is too short — use at least $MIN_PASSWORD_LENGTH characters.")
            }
            return
        }
        if (s.password != s.confirmPassword) {
            _state.update { it.copy(error = "Passwords don't match.") }
            return
        }
        setBusy(true)
        scope.launch {
            handleResult(
                provider.createAccount(s.email, s.password),
                onSuccess = { user ->
                    // New accounts must verify their email before the gate
                    // lifts. (Google accounts arrive verified.)
                    provider.sendVerificationEmail()
                    _state.update {
                        it.copy(
                            busy = false, password = "", confirmPassword = "",
                            user = user, screen = Screen.VERIFY_EMAIL,
                            notice = "We sent a verification link to ${user.email ?: s.email}. " +
                                "Open it, then tap Continue below.",
                        )
                    }
                },
            )
        }
    }

    fun signInWithGoogle(context: Context) {
        setBusy(true)
        scope.launch {
            handleResult(
                provider.signInWithGoogle(context),
                onSuccess = { user -> afterIdentity(user) },
            )
        }
    }

    fun submitForgotPassword() {
        val s = _state.value
        if (!validateEmail(s.email)) return
        setBusy(true)
        scope.launch {
            // The reset provider answers success-shaped results regardless of
            // whether the account exists; the copy matches that behaviour.
            provider.sendPasswordReset(s.email)
            _state.update {
                it.copy(
                    busy = false, password = "",
                    notice = "If an account exists for that email, a password reset link is on its way.",
                )
            }
        }
    }

    fun resendVerification() {
        setBusy(true)
        scope.launch {
            when (val result = provider.sendVerificationEmail()) {
                is AuthResult.Success -> _state.update {
                    it.copy(busy = false, notice = "Verification email sent again.")
                }
                else -> _state.update { it.copy(busy = false, error = messageOf(result)) }
            }
        }
    }

    /** "I've verified — continue": reloads the user and checks the flag. */
    fun iHaveVerified() {
        setBusy(true)
        scope.launch {
            when (val result = provider.reloadCurrentUser()) {
                is AuthResult.Success -> {
                    val user = result.user
                    if (user.emailVerified) {
                        afterIdentity(user)
                    } else {
                        _state.update {
                            it.copy(
                                busy = false,
                                error = "Not verified yet — open the link in your email, then try again.",
                            )
                        }
                    }
                }
                else -> _state.update { it.copy(busy = false, error = messageOf(result)) }
            }
        }
    }

    /** Explicit sign-out: provider session + stored backend session both go. */
    fun signOut() {
        provider.signOut()
        sessions.clear()
        _state.value = UiState(
            isConfigured = provider.isConfigured,
            isMock = provider.kind == ProviderKind.MOCK,
        )
    }

    // --- internals -------------------------------------------------------------

    private fun afterIdentity(user: AuthUser) {
        if (!user.emailVerified) {
            _state.update {
                it.copy(
                    busy = false, password = "", user = user,
                    screen = Screen.VERIFY_EMAIL,
                    notice = "One more step: verify your email to continue.",
                )
            }
            return
        }
        scope.launch {
            provider.accessToken()?.let { token -> sessions.issue(user.uid, token) }
            _state.update { it.copy(busy = false, password = "", user = user, showSuccess = true) }
            delay(SUCCESS_DELAY_MS)
            _state.update { it.copy(showSuccess = false, authenticated = true) }
        }
    }

    private suspend fun handleResult(result: AuthResult, onSuccess: suspend (AuthUser) -> Unit) {
        when (result) {
            is AuthResult.Success -> onSuccess(result.user)
            is AuthResult.Error -> _state.update { it.copy(busy = false, error = result.message) }
            AuthResult.NotConfigured -> _state.update {
                it.copy(
                    busy = false,
                    error = "Sign-in isn't configured in this build yet.",
                )
            }
            AuthResult.Cancelled -> _state.update { it.copy(busy = false) }
        }
    }

    private fun messageOf(result: AuthResult): String = when (result) {
        is AuthResult.Error -> result.message
        AuthResult.NotConfigured -> "Sign-in isn't configured in this build yet."
        AuthResult.Cancelled -> "Cancelled."
        is AuthResult.Success -> "Done."
    }

    private fun validateEmail(email: String): Boolean {
        val trimmed = email.trim()
        return if (trimmed.contains("@") && trimmed.contains(".")) {
            true
        } else {
            _state.update { it.copy(error = "Enter a valid email address.") }
            false
        }
    }

    private fun setBusy(busy: Boolean) = _state.update { it.copy(busy = busy, error = null) }

    private companion object {
        const val MIN_PASSWORD_LENGTH = 6
        const val SUCCESS_DELAY_MS = 900L
    }
}
