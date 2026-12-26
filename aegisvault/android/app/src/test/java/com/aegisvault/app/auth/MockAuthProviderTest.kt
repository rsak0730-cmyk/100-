package com.aegisvault.app.auth

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** In-memory KeyValueStore so provider logic runs on the bare JVM. */
private class MemoryStore : KeyValueStore {
    val map = mutableMapOf<String, String>()
    override fun get(key: String): String? = map[key]
    override fun put(key: String, value: String) {
        map[key] = value
    }
    override fun remove(key: String) {
        map.remove(key)
    }
}

class MockAuthProviderTest {

    private lateinit var store: MemoryStore
    private lateinit var provider: MockAuthProvider

    @Before
    fun setUp() {
        store = MemoryStore()
        provider = MockAuthProvider(store, clock = { 1_000L })
    }

    @Test
    fun createAccountSucceedsUnverifiedAndStoresNoPlaintextPassword() = runBlocking {
        val result = provider.createAccount("Ada@Example.com", "correct horse battery")
        assertTrue(result is AuthResult.Success)
        val user = (result as AuthResult.Success).user
        assertFalse(user.emailVerified)
        assertEquals(user, provider.currentUser())
        // The whole point of the salted hash: plaintext never at rest.
        assertTrue(store.map.values.none { it.contains("correct horse battery") })
    }

    @Test
    fun duplicateAccountIsRejected() = runBlocking {
        provider.createAccount("ada@example.com", "password1")
        val second = provider.createAccount("ADA@example.com", "password2")
        assertTrue(second is AuthResult.Error)
        assertTrue((second as AuthResult.Error).message.contains("already exists"))
    }

    @Test
    fun shortPasswordIsRejected() = runBlocking {
        val result = provider.createAccount("ada@example.com", "12345")
        assertTrue(result is AuthResult.Error)
    }

    @Test
    fun wrongPasswordAndUnknownAccountShareOneMessage() = runBlocking {
        provider.createAccount("ada@example.com", "password1")
        provider.signOut()
        val wrongPassword = provider.signInWithEmail("ada@example.com", "password9")
        val unknownUser = provider.signInWithEmail("nobody@example.com", "password1")
        assertEquals(wrongPassword, unknownUser)
        assertEquals(
            AuthResult.Error(MockAuthProvider.INVALID_CREDENTIALS_MESSAGE),
            wrongPassword,
        )
        assertNull(provider.currentUser())
    }

    @Test
    fun verificationFlowFlipsFlagOnReload() = runBlocking {
        provider.createAccount("ada@example.com", "password1")
        assertFalse(provider.currentUser()!!.emailVerified)
        provider.sendVerificationEmail()
        val reloaded = provider.reloadCurrentUser()
        assertTrue(reloaded is AuthResult.Success)
        assertTrue((reloaded as AuthResult.Success).user.emailVerified)
    }

    @Test
    fun passwordResetDoesNotRevealExistence() = runBlocking {
        provider.createAccount("ada@example.com", "password1")
        val known = provider.sendPasswordReset("ada@example.com")
        val unknown = provider.sendPasswordReset("ghost@example.com")
        assertTrue(known is AuthResult.Success)
        assertTrue(unknown is AuthResult.Success)
    }

    @Test
    fun googleDemoIdentityIsStableAndVerified() = runBlocking {
        val first = provider.signInWithDemoGoogle()
        assertTrue(first is AuthResult.Success)
        val firstUser = (first as AuthResult.Success).user
        assertTrue(firstUser.emailVerified)
        provider.signOut()
        val second = provider.signInWithDemoGoogle()
        assertEquals(firstUser.uid, (second as AuthResult.Success).user.uid)
        assertEquals(MockAuthProvider.DEMO_GOOGLE_EMAIL, second.user.email)
    }

    @Test
    fun accessTokenOnlyWhenSignedIn() = runBlocking {
        assertNull(provider.accessToken())
        provider.createAccount("ada@example.com", "password1")
        val token = provider.accessToken()
        assertNotNull(token)
        assertTrue(token!!.expiresAtMs > 1_000L)
        provider.signOut()
        assertNull(provider.accessToken())
        assertNull(provider.currentUser())
    }
}

class AuthSessionStoreTest {

    private var now = 10_000L
    private val store = MemoryStore()
    private val sessions = AuthSessionStore(store, clock = { now })

    @Test
    fun issuedSessionIsValidUntilExpiry() {
        sessions.issue("uid-1", AccessToken("tok", expiresAtMs = 20_000L))
        assertTrue(sessions.isValidFor("uid-1"))
        now = 19_999L
        assertTrue(sessions.isValidFor("uid-1"))
        now = 20_000L
        assertFalse(sessions.isValidFor("uid-1"))
    }

    @Test
    fun sessionDoesNotTransferAcrossUsers() {
        sessions.issue("uid-1", AccessToken("tok", expiresAtMs = 20_000L))
        assertFalse(sessions.isValidFor("uid-2"))
    }

    @Test
    fun clearAndMalformedStateAreInvalid() {
        sessions.issue("uid-1", AccessToken("tok", expiresAtMs = 20_000L))
        sessions.clear()
        assertFalse(sessions.isValidFor("uid-1"))
        assertNull(sessions.current())
        store.put("auth_session_v1", "garbage")
        assertNull(sessions.current())
        assertFalse(sessions.isValidFor("uid-1"))
    }

    @Test
    fun backendPairRoundTripsWithRefreshToken() {
        sessions.issueBackend(
            uid = "uid-1",
            access = AccessToken("access-1", expiresAtMs = 20_000L),
            refreshToken = "refresh-1",
            refreshExpiresAtMs = 90_000L,
        )
        val current = sessions.current()
        assertNotNull(current)
        assertEquals("access-1", current!!.token.value)
        assertEquals("refresh-1", current.refreshToken)
        assertEquals(90_000L, current.refreshExpiresAtMs)
        assertEquals("access-1", sessions.validAccessToken())
        assertEquals("refresh-1", sessions.validRefreshTokenFor("uid-1"))
        // Refresh tokens never cross accounts.
        assertNull(sessions.validRefreshTokenFor("uid-2"))

        now = 20_000L // access expired, refresh still valid
        assertNull(sessions.validAccessToken())
        assertEquals("refresh-1", sessions.validRefreshTokenFor("uid-1"))

        now = 90_000L // refresh expired too
        assertNull(sessions.validRefreshTokenFor("uid-1"))
    }

    @Test
    fun legacyV1FirebaseTokenIsDiscardedNeverPresented() {
        // Pre-Batch-3 builds stored the raw Firebase ID token under v1.
        // It is not a backend session and must never be read back as one.
        store.put("auth_session_v1", "uid-1|firebase-id-token|9999999999999")
        assertNull(sessions.current())
        assertNull(sessions.validAccessToken())
        assertNull(store.get("auth_session_v1"))
    }
}
