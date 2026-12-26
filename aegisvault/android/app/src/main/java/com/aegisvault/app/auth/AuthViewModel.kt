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
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    /** Backoff between restore-time renewal retries; tests inject zero. */
    private val renewalRetryDelayMs: (Int) -> Long = { attempt -> 1_000L shl attempt },
) {
    /**
     * Outcome of one renewal attempt. The Transient/Invalid split is the
     * heart of the session-expiry fix: connectivity and bridge-availability
     * failures are Transient and must never be shown as "session expired"
     * or cause a sign-out; only a definitive server rejection is Invalid.
     */
    private sealed interface RenewalOutcome {
        data class Fresh(val session: BackendSession) : RenewalOutcome
        data class Transient(val error: BackendAuthException) : RenewalOutcome
        data class Invalid(val error: BackendAuthException?) : RenewalOutcome
    }

    private enum class RestoreBackendOutcome { READY, TRANSIENT, DEAD }

    // Single-flight renewal: concurrent token requests (UI calls, workers,
    // the OkHttp authenticator) share one refresh rotation instead of
    // racing the server-side single-use token. The generation counter
    // invalidates a renewal that completes after an explicit sign-out, so
    // a late response can never resurrect a cleared session.
    private val refreshMutex = Mutex()
    private val refreshGeneration = AtomicInteger(0)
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

    /**
     * A backend access token that is fresh beyond [ACCESS_SKEW_MS], renewing
     * single-flight (refresh rotation, else a fresh exchange) when it is
     * not. This is the entry point the request path uses, so an access
     * token expiring mid-session renews transparently instead of silently
     * degrading. Renewal failures never sign the user out: Transient
     * returns any still-valid stored token (or null); Invalid also returns
     * null here — sign-out routing happens only during restore, where the
     * user is present to act on it.
     */
    suspend fun freshAccessToken(): String? {
        if (provider.kind != ProviderKind.FIREBASE || backend == null) {
            return sessions.validAccessToken()
        }
        val user = _state.value.user ?: provider.currentUser() ?: return sessions.validAccessToken()
        if (!user.emailVerified) return sessions.validAccessToken()
        sessions.freshAccessTokenValue(user.uid, ACCESS_SKEW_MS)?.let { return it }
        val outcome = try {
            renewSingleFlight(user)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        return if (outcome is RenewalOutcome.Fresh) {
            outcome.session.accessToken
        } else {
            sessions.validAccessToken()
        }
    }

    /** Authenticator-facing alias of [freshAccessToken]. */
    suspend fun refreshAccessToken(): String? = freshAccessToken()

    /**
     * One renewal attempt: refresh-token rotation when a usable refresh
     * token is stored, otherwise (or when the server definitively rejects
     * it) a fresh exchange with a new Firebase ID token. Caller holds
     * [refreshMutex] and owns storing the result.
     */
    private suspend fun attemptRenewal(user: AuthUser): RenewalOutcome {
        val client = backend ?: return RenewalOutcome.Invalid(null)
        sessions.validRefreshTokenFor(user.uid)?.let { refreshToken ->
            try {
                return RenewalOutcome.Fresh(client.refresh(refreshToken))
            } catch (e: CancellationException) {
                throw e
            } catch (e: BackendAuthException) {
                if (e.isTransient) return RenewalOutcome.Transient(e)
                // Definitively rejected: fall through to a fresh exchange.
            } catch (e: Exception) {
                return RenewalOutcome.Transient(
                    BackendAuthException(null, null, "Backend unreachable", e),
                )
            }
        }
        val idToken = try {
            provider.accessToken()?.value
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return RenewalOutcome.Transient(
                BackendAuthException(null, null, "Identity token unavailable", e),
            )
        } ?: return RenewalOutcome.Invalid(
            BackendAuthException(401, null, "No identity token available"),
        )
        return try {
            RenewalOutcome.Fresh(client.exchange(idToken, deviceLabel))
        } catch (e: CancellationException) {
            throw e
        } catch (e: BackendAuthException) {
            if (e.isTransient) RenewalOutcome.Transient(e) else RenewalOutcome.Invalid(e)
        } catch (e: Exception) {
            RenewalOutcome.Transient(
                BackendAuthException(null, null, "Backend unreachable", e),
            )
        }
    }

    /**
     * Single-flight wrapper around [attemptRenewal]: waiters re-check
     * freshness after acquiring the lock (another caller may just have
     * renewed), and a Fresh result is stored only if no sign-out happened
     * while the network call was in flight.
     */
    private suspend fun renewSingleFlight(user: AuthUser): RenewalOutcome {
        refreshMutex.withLock {
            sessions.freshAccessTokenValue(user.uid, ACCESS_SKEW_MS)?.let {
                sessions.current()?.let { stored ->
                    return RenewalOutcome.Fresh(stored.toBackendSession())
                }
            }
            val generation = refreshGeneration.get()
            val outcome = attemptRenewal(user)
            if (refreshGeneration.get() != generation) {
                // Signed out mid-flight: discard whatever came back.
                return RenewalOutcome.Invalid(null)
            }
            if (outcome is RenewalOutcome.Fresh) {
                sessions.issueBackend(
                    user.uid,
                    AccessToken(outcome.session.accessToken, outcome.session.accessExpiresAtMs),
                    outcome.session.refreshToken,
                    outcome.session.refreshExpiresAtMs,
                )
            }
            return outcome
        }
    }

    private fun AuthSessionStore.Session.toBackendSession() = BackendSession(
        accessToken = token.value,
        accessExpiresAtMs = token.expiresAtMs,
        refreshToken = refreshToken,
        refreshExpiresAtMs = refreshExpiresAtMs,
    )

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
                when (restoreBackendSession(user)) {
                    RestoreBackendOutcome.READY -> {
                        _state.update { it.copy(user = user, authenticated = true) }
                    }
                    RestoreBackendOutcome.TRANSIENT -> {
                        // The bridge could not be reached (asleep, offline,
                        // timing out) — that says nothing about the
                        // session, which stays stored untouched. Firebase
                        // identity is verified, so the gate lifts; the
                        // first token-needing call renews automatically.
                        // This path used to be reported as an expired
                        // session and forced a manual sign-in on every
                        // cold bridge start.
                        _state.update {
                            it.copy(
                                user = user, authenticated = true,
                                notice = "Can't reach the server right now — your session is saved and renews automatically.",
                            )
                        }
                    }
                    RestoreBackendOutcome.DEAD -> {
                        // The server definitively rejected the refresh
                        // token AND a fresh exchange: the session really
                        // is over. Clear the dead record and ask for a
                        // fresh sign-in. No vault data is touched either way.
                        sessions.clear()
                        _state.update {
                            it.copy(
                                user = user, screen = Screen.LOGIN,
                                notice = "Your session expired — sign in again to continue.",
                            )
                        }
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
     * user, in order: still-valid stored access token → single-flight
     * renewal (refresh rotation, else fresh exchange). Connectivity and
     * bridge-availability failures are retried with backoff and reported
     * as [RestoreBackendOutcome.TRANSIENT] — never as expiry; only a
     * definitive server rejection of both paths is
     * [RestoreBackendOutcome.DEAD].
     */
    private suspend fun restoreBackendSession(user: AuthUser): RestoreBackendOutcome {
        if (sessions.isValidFor(user.uid)) return RestoreBackendOutcome.READY
        for (attempt in 0 until RESTORE_RENEW_ATTEMPTS) {
            when (renewSingleFlight(user)) {
                is RenewalOutcome.Fresh -> return RestoreBackendOutcome.READY
                is RenewalOutcome.Invalid -> return RestoreBackendOutcome.DEAD
                is RenewalOutcome.Transient ->
                    if (attempt < RESTORE_RENEW_ATTEMPTS - 1) {
                        delay(renewalRetryDelayMs(attempt))
                    }
            }
        }
        return RestoreBackendOutcome.TRANSIENT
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
        // Invalidate any in-flight renewal first: its result must not be
        // stored after the clear below resurrects the session.
        refreshGeneration.incrementAndGet()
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

        /** Renew this long before the stored access token actually expires. */
        const val ACCESS_SKEW_MS = 60_000L

        /** Restore-time renewal attempts before declaring Transient. */
        const val RESTORE_RENEW_ATTEMPTS = 3
    }
}
