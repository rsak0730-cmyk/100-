package com.aegisvault.app.auth

import android.content.Context
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** In-memory KeyValueStore (the one in MockAuthProviderTest is file-private). */
private class BackendMemoryStore : KeyValueStore {
    val map = mutableMapOf<String, String>()
    override fun get(key: String): String? = map[key]
    override fun put(key: String, value: String) {
        map[key] = value
    }
    override fun remove(key: String) {
        map.remove(key)
    }
}

/** Scriptable Firebase-shaped provider: no Android framework types touched. */
private class FakeFirebaseProvider(
    initialUser: AuthUser? = null,
    private val signedInUser: AuthUser? = null,
) : AuthProvider {
    override val kind: ProviderKind = ProviderKind.FIREBASE
    override val isConfigured: Boolean = true

    private var user: AuthUser? = initialUser
    var signedOut: Boolean = false

    override suspend fun createAccount(email: String, password: String): AuthResult =
        signInWithEmail(email, password)

    override suspend fun signInWithEmail(email: String, password: String): AuthResult {
        val user = signedInUser ?: AuthUser("uid-1", email, emailVerified = true)
        this.user = user
        return AuthResult.Success(user)
    }

    override suspend fun signInWithGoogle(context: Context): AuthResult = signInWithEmail("", "")

    override suspend fun sendVerificationEmail(): AuthResult =
        AuthResult.Success(user ?: AuthUser("", null, emailVerified = false))

    override suspend fun sendPasswordReset(email: String): AuthResult =
        AuthResult.Success(AuthUser("", email, emailVerified = false))

    override suspend fun reloadCurrentUser(): AuthResult =
        user?.let { AuthResult.Success(it) }
            ?: AuthResult.Error("Your session has expired. Please sign in again.")

    override suspend fun accessToken(): AccessToken? =
        if (user == null) null else AccessToken("firebase-id-token", expiresAtMs = 9_999_999_999L)

    override fun currentUser(): AuthUser? = user

    override fun signOut() {
        signedOut = true
        user = null
    }
}

/** Records exchange/refresh/logout and rotates tokens like the bridge. */
private class FakeBackend(
    var exchangeError: BackendAuthException? = null,
) : BackendSessionClient {
    val exchangeCalls = AtomicInteger(0)
    val refreshCalls = AtomicInteger(0)
    val logoutTokens = CopyOnWriteArrayList<String>()

    /** Errors thrown by successive refresh calls before it starts succeeding. */
    val refreshFailures = ConcurrentLinkedQueue<BackendAuthException>()

    /** When set, refresh blocks until released (concurrency/sign-out tests). */
    @Volatile var refreshGate: CountDownLatch? = null

    override suspend fun exchange(idToken: String, deviceLabel: String?): BackendSession {
        exchangeCalls.incrementAndGet()
        exchangeError?.let { throw it }
        check(idToken == "firebase-id-token") { "must exchange the Firebase ID token, got: $idToken" }
        return BackendSession(
            accessToken = "backend-access-1",
            accessExpiresAtMs = 9_999_999_999L,
            refreshToken = "backend-refresh-1",
            refreshExpiresAtMs = 9_999_999_999L,
        )
    }

    override suspend fun refresh(refreshToken: String): BackendSession {
        refreshCalls.incrementAndGet()
        refreshGate?.await(10, TimeUnit.SECONDS)
        refreshFailures.poll()?.let { throw it }
        check(
            refreshToken == "backend-refresh-1" ||
                refreshToken == "backend-refresh-2" ||
                refreshToken == "old-refresh"
        ) {
            "unexpected refresh token: $refreshToken"
        }
        return BackendSession(
            accessToken = "backend-access-2",
            accessExpiresAtMs = 9_999_999_999L,
            refreshToken = "backend-refresh-2",
            refreshExpiresAtMs = 9_999_999_999L,
        )
    }

    override suspend fun logout(accessToken: String) {
        logoutTokens.add(accessToken)
    }
}

/**
 * Batch 3 wiring: Firebase identity → bridge session exchange, refresh on
 * restore, verification gate on restore, and revoking logout — all against
 * fakes, so the state machine is proven without a device or a server.
 */
class AuthViewModelBackendTest {

    private fun awaitCondition(timeoutMs: Long = 10_000, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > deadline) fail("condition not met within ${timeoutMs}ms")
            Thread.sleep(10)
        }
    }

    private fun viewModel(
        provider: FakeFirebaseProvider,
        backend: FakeBackend,
        sessions: AuthSessionStore,
    ) = AuthViewModel(
        provider = provider,
        sessions = sessions,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        backend = backend,
        deviceLabel = "Test Phone",
        renewalRetryDelayMs = { 0L },
    )

    private fun transient(message: String = "Backend unreachable") =
        BackendAuthException(null, null, message)

    private fun seedExpiredSession(sessions: AuthSessionStore) {
        sessions.issueBackend(
            uid = "uid-1",
            access = AccessToken("old-access", expiresAtMs = 5_000L),
            refreshToken = "old-refresh",
            refreshExpiresAtMs = 50_000L,
        )
    }

    private fun verifiedProvider() = FakeFirebaseProvider(
        initialUser = AuthUser("uid-1", "ada@example.com", emailVerified = true),
    )

    private fun signIn(vm: AuthViewModel) {
        vm.onEmailChange("ada@example.com")
        vm.onPasswordChange("password1")
        vm.submitSignIn()
    }

    @Test
    fun verifiedSignInExchangesIdTokenAndStoresBackendSession() {
        val kv = BackendMemoryStore()
        val sessions = AuthSessionStore(kv, clock = { 1_000L })
        val provider = FakeFirebaseProvider()
        val backend = FakeBackend()
        val vm = viewModel(provider, backend, sessions)

        signIn(vm)

        awaitCondition { vm.state.value.authenticated }
        assertEquals(1, backend.exchangeCalls.get())
        assertEquals(0, backend.refreshCalls.get())
        val stored = sessions.current()
        assertEquals("backend-access-1", stored?.token?.value)
        assertEquals("backend-refresh-1", stored?.refreshToken)
        assertEquals("uid-1", vm.state.value.user?.uid)
    }

    @Test
    fun exchangeFailureStillLiftsGateWhileBackendUnconfigured() {
        // AUTH_NOT_CONFIGURED (bridge has no FIREBASE_PROJECT_ID yet) or a
        // sleeping Render instance must not lock the owner out: Firebase
        // identity is verified and vault calls fall back to the legacy
        // secret while AUTH_REQUIRED=false. Next launch retries exchange.
        val kv = BackendMemoryStore()
        val sessions = AuthSessionStore(kv, clock = { 1_000L })
        val provider = FakeFirebaseProvider()
        val backend = FakeBackend(
            exchangeError = BackendAuthException(501, "AUTH_NOT_CONFIGURED", "not configured"),
        )
        val vm = viewModel(provider, backend, sessions)

        signIn(vm)

        awaitCondition { vm.state.value.authenticated }
        assertEquals(1, backend.exchangeCalls.get())
        assertNull(sessions.current())
    }

    @Test
    fun restoreWithExpiredAccessRotatesViaStoredRefreshToken() {
        var now = 10_000L
        val kv = BackendMemoryStore()
        val sessions = AuthSessionStore(kv, clock = { now })
        sessions.issueBackend(
            uid = "uid-1",
            access = AccessToken("old-access", expiresAtMs = 5_000L),
            refreshToken = "old-refresh",
            refreshExpiresAtMs = 50_000L,
        )
        val provider = FakeFirebaseProvider(
            initialUser = AuthUser("uid-1", "ada@example.com", emailVerified = true),
        )
        val backend = FakeBackend()
        val vm = viewModel(provider, backend, sessions)

        awaitCondition { vm.state.value.authenticated }
        assertEquals(1, backend.refreshCalls.get())
        assertEquals(0, backend.exchangeCalls.get())
        assertEquals("backend-access-2", sessions.current()?.token?.value)
        assertEquals("backend-refresh-2", sessions.current()?.refreshToken)
        now = 20_000L // silence unused warnings; clock stays injectable
    }

    @Test
    fun restoreWithUnverifiedUserRoutesToVerifyAndDoesNotAuthenticate() {
        val kv = BackendMemoryStore()
        val sessions = AuthSessionStore(kv, clock = { 1_000L })
        val provider = FakeFirebaseProvider(
            initialUser = AuthUser("uid-9", "new@example.com", emailVerified = false),
        )
        val backend = FakeBackend()
        val vm = viewModel(provider, backend, sessions)

        // Restore runs synchronously up to the verify routing.
        assertFalse(vm.state.value.authenticated)
        assertEquals(AuthViewModel.Screen.VERIFY_EMAIL, vm.state.value.screen)
        assertEquals(0, backend.exchangeCalls.get())
    }

    @Test
    fun signOutRevokesBackendSessionAndClearsLocalState() {
        val kv = BackendMemoryStore()
        val sessions = AuthSessionStore(kv, clock = { 1_000L })
        val provider = FakeFirebaseProvider()
        val backend = FakeBackend()
        val vm = viewModel(provider, backend, sessions)

        signIn(vm)
        awaitCondition { vm.state.value.authenticated }

        vm.signOut()

        awaitCondition { backend.logoutTokens.isNotEmpty() }
        assertEquals(listOf("backend-access-1"), backend.logoutTokens.toList())
        assertTrue(provider.signedOut)
        assertNull(sessions.current())
        assertFalse(vm.state.value.authenticated)
        assertNull(vm.state.value.user)
    }

    // --- session renewal hardening ----------------------------------------
    // Transient bridge failures (asleep/offline/timing out) must never be
    // reported as an expired session; only definitive server rejection is.

    @Test
    fun restoreRetriesTransientRefreshFailuresThenSucceeds() {
        val kv = BackendMemoryStore()
        val sessions = AuthSessionStore(kv, clock = { 10_000L })
        seedExpiredSession(sessions)
        val backend = FakeBackend()
        backend.refreshFailures += transient()
        backend.refreshFailures += transient()
        val vm = viewModel(verifiedProvider(), backend, sessions)

        awaitCondition { vm.state.value.authenticated }
        assertEquals(3, backend.refreshCalls.get())
        assertEquals(0, backend.exchangeCalls.get())
        assertEquals("backend-access-2", sessions.current()?.token?.value)
    }

    @Test
    fun restoreStaysSignedInAndKeepsStoredSessionWhenBridgeUnreachable() {
        val kv = BackendMemoryStore()
        val sessions = AuthSessionStore(kv, clock = { 10_000L })
        seedExpiredSession(sessions)
        val backend = FakeBackend()
        repeat(10) { backend.refreshFailures += transient() }
        val vm = viewModel(verifiedProvider(), backend, sessions)

        // Firebase identity is verified, so the gate lifts even though no
        // backend renewal succeeded yet; the stored session is untouched
        // and the next token-needing call retries the renewal.
        awaitCondition { vm.state.value.authenticated }
        assertEquals("old-refresh", sessions.current()?.refreshToken)
        assertFalse(vm.state.value.notice?.contains("expired") == true)
        assertEquals(AuthViewModel.Screen.WELCOME, vm.state.value.screen)
        assertTrue(backend.refreshCalls.get() >= 3)
        assertEquals(0, backend.exchangeCalls.get())
    }

    @Test
    fun restoreDeclaresExpiryOnlyWhenServerDefinitivelyRejects() {
        val kv = BackendMemoryStore()
        val sessions = AuthSessionStore(kv, clock = { 10_000L })
        seedExpiredSession(sessions)
        val backend = FakeBackend(
            exchangeError = BackendAuthException(401, null, "Invalid or expired sign-in token"),
        )
        backend.refreshFailures += BackendAuthException(401, null, "Invalid refresh token")
        val vm = viewModel(verifiedProvider(), backend, sessions)

        awaitCondition { vm.state.value.screen == AuthViewModel.Screen.LOGIN }
        assertFalse(vm.state.value.authenticated)
        assertNull(sessions.current())
        assertTrue(vm.state.value.notice?.contains("expired") == true)
    }

    @Test
    fun concurrentFreshAccessTokenCallsShareOneRefresh() {
        val kv = BackendMemoryStore()
        val sessions = AuthSessionStore(kv, clock = { 10_000L })
        seedExpiredSession(sessions)
        val backend = FakeBackend()
        backend.refreshGate = CountDownLatch(1)
        val vm = viewModel(verifiedProvider(), backend, sessions)

        // Restore's renewal is blocked inside refresh; pile ten more
        // token requests onto the same single flight.
        runBlocking {
            val calls = (1..10).map { async(Dispatchers.Default) { vm.freshAccessToken() } }
            Thread.sleep(300)
            backend.refreshGate?.countDown()
            val results = calls.map { it.await() }
            assertEquals(1, backend.refreshCalls.get())
            assertTrue(results.all { it == "backend-access-2" })
        }
    }

    @Test
    fun signOutDuringInFlightRefreshDoesNotResurrectSession() {
        val kv = BackendMemoryStore()
        val sessions = AuthSessionStore(kv, clock = { 10_000L })
        seedExpiredSession(sessions)
        val backend = FakeBackend()
        backend.refreshGate = CountDownLatch(1)
        val vm = viewModel(verifiedProvider(), backend, sessions)

        awaitCondition { backend.refreshCalls.get() >= 1 }
        vm.signOut()
        backend.refreshGate?.countDown()

        // The late refresh response must be discarded, not stored.
        Thread.sleep(300)
        assertNull(sessions.current())
        assertFalse(vm.state.value.authenticated)
        assertTrue(backend.refreshCalls.get() == 1)
    }

    @Test
    fun freshAccessTokenRenewsInsideSkewWindow() {
        val kv = BackendMemoryStore()
        val sessions = AuthSessionStore(kv, clock = { 10_000L })
        // Access token still valid, but for only 30s more — inside the
        // 60s renewal skew, so token-needing calls renew proactively.
        sessions.issueBackend(
            uid = "uid-1",
            access = AccessToken("old-access", expiresAtMs = 40_000L),
            refreshToken = "old-refresh",
            refreshExpiresAtMs = 50_000L,
        )
        val backend = FakeBackend()
        val vm = viewModel(verifiedProvider(), backend, sessions)

        awaitCondition { vm.state.value.authenticated }
        assertEquals(0, backend.refreshCalls.get()) // restore needed no renewal

        val token = runBlocking { vm.freshAccessToken() }
        assertEquals("backend-access-2", token)
        assertEquals(1, backend.refreshCalls.get())
    }
}
