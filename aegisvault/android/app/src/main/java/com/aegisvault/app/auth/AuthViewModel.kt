package com.aegisvault.app.auth

import android.content.Context
import kotlinx.coroutines.CancellationException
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
    /**
     * Firebase → bridge session exchange (Batch 3). Null in demo/mock wiring
     * and JVM tests that don't exercise the backend; when present it is
     * only ever called for the real Firebase provider — the mock provider's
     * local sessions never leave the device.
     */
    private val backend: BackendSessionClient? = null,
    private val deviceLabel: String? = null,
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

    /**
     * Syncs [UiState.user] after a profile operation performed elsewhere
     * (display-name edit, password change) so every observer — the Home
     * header avatar included — sees the same identity.
     */
    fun syncCurrentUser(user: AuthUser) = _state.update { it.copy(user = user) }

    /** Current valid backend access token for account-scoped calls, if any. */
    fun currentAccessToken(): String? = sessions.validAccessToken()

    // --- session restoration -------------------------------------------------

    private fun restoreSession() {
        val user = provider.currentUser() ?: return
        // An unverified email identity must NEVER skip the gate on restore
        // (closing the app between registration and verification used to
        // land here authenticated). Route it back to the verify screen.
        if (!user.emailVerified) {
            _state.update {
                it.copy(
                    user = user, screen = Screen.VERIFY_EMAIL,
                    notice = "One more step: verify your email to continue.",
                )
            }
            return
        }
        scope.launch {
            if (provider.kind == ProviderKind.FIREBASE && backend != null) {
                if (restoreBackendSession(user)) {
                    _state.update { it.copy(user = user, authenticated = true) }
                } else {
                    // Identity still exists in Firebase, but no backend
                    // session could be established/renewed: ask for a fresh
                    // sign-in rather than silently stranding the user on the
                    // welcome screen. No vault data is touched either way.
                    _state.update {
                        it.copy(
                            user = user, screen = Screen.LOGIN,
                            notice = "Your session expired — sign in again to continue.",
                        )
                    }
                }
            } else {
                val token = provider.accessToken()
                if (token != null) {
                    sessions.issue(user.uid, token)
                    _state.update { it.copy(user = user, authenticated = sessions.isValidFor(user.uid)) }
                } else if (sessions.isValidFor(user.uid)) {
                    _state.update { it.copy(user = user, authenticated = true) }
                }
            }
        }
    }

    /**
     * Tries to restore/establish a bridge session for a verified Firebase
     * user, in order: still-valid stored access token → refresh rotation →
     * fresh exchange with a new Firebase ID token. Returns true when a
     * valid backend session is stored for [user] afterwards.
     */
    private suspend fun restoreBackendSession(user: AuthUser): Boolean {
        val backendClient = backend ?: return false
        if (sessions.isValidFor(user.uid)) return true

        sessions.validRefreshTokenFor(user.uid)?.let { refreshToken ->
            try {
                val session = backendClient.refresh(refreshToken)
                sessions.issueBackend(
                    user.uid,
                    AccessToken(session.accessToken, session.accessExpiresAtMs),
                    session.refreshToken,
                    session.refreshExpiresAtMs,
                )
                return sessions.isValidFor(user.uid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Refresh token rejected/expired/revoked (or bridge asleep):
                // fall through to a fresh exchange below.
            }
        }
        return establishBackendSession(user) == null && sessions.isValidFor(user.uid)
    }

    /**
     * Exchanges a fresh Firebase ID token for a backend session pair and
     * stores it. Returns null on success, or the failure for routing
     * (`EMAIL_NOT_VERIFIED` → verify screen; everything else is handled by
     * the caller as a soft legacy-secret fallback while the bridge runs
     * with `AUTH_REQUIRED=false`).
     */
    private suspend fun establishBackendSession(user: AuthUser): BackendAuthException? {
        val backendClient = backend ?: return null
        val idToken = provider.accessToken()?.value
            ?: return BackendAuthException(null, null, "No identity token available")
        return try {
            val session = backendClient.exchange(idToken, deviceLabel)
            sessions.issueBackend(
                user.uid,
                AccessToken(session.accessToken, session.accessExpiresAtMs),
                session.refreshToken,
                session.refreshExpiresAtMs,
            )
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: BackendAuthException) {
            e
        } catch (e: Exception) {
            BackendAuthException(null, null, "Backend session exchange failed", e)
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

    /**
     * Explicit sign-out: provider session + stored backend session both go,
     * and the bridge session is revoked server-side (best-effort, async —
     * local state resets immediately so a sleeping bridge can never strand
     * the user signed in). Vault keys/files are untouched: sign-out only
     * affects identity, never the PIN-wrapped master key.
     */
    fun signOut() {
        val accessToken = sessions.current()?.token?.value
        val backendClient = backend
        if (backendClient != null && provider.kind == ProviderKind.FIREBASE && accessToken != null) {
            scope.launch { runCatching { backendClient.logout(accessToken) } }
        }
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
            if (provider.kind == ProviderKind.FIREBASE && backend != null) {
                val failure = establishBackendSession(user)
                if (failure?.isEmailNotVerified == true) {
                    // The bridge refused an unverified identity even though
                    // the local flag said otherwise (defense in depth):
                    // send the user to verification, do not lift the gate.
                    _state.update {
                        it.copy(
                            busy = false, password = "", user = user,
                            screen = Screen.VERIFY_EMAIL,
                            notice = "One more step: verify your email to continue.",
                        )
                    }
                    return@launch
                }
                // Any other exchange failure (bridge not configured yet,
                // Render asleep, offline) must not lock the owner out of
                // their own vault: Firebase identity is already verified,
                // and while the bridge runs with AUTH_REQUIRED=false vault
                // calls still authorize with the legacy secret. The next
                // app launch retries establishment via restoreSession().
            } else {
                provider.accessToken()?.let { token -> sessions.issue(user.uid, token) }
            }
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
