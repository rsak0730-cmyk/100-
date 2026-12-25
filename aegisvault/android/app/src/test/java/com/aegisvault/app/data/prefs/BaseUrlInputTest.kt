package com.aegisvault.app.data.prefs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What people paste into the server field on a phone: stray spaces, no scheme,
 * the `/health` link they were sent. All of it should mean "this server".
 */
class BaseUrlInputTest {

    @Test
    fun `missing scheme defaults to https`() {
        assertEquals(
            "https://my-bridge.onrender.com",
            SecureSettings.normalizeBaseUrlInput("my-bridge.onrender.com"),
        )
    }

    @Test
    fun `whitespace and trailing slash are removed`() {
        assertEquals(
            "https://a.onrender.com",
            SecureSettings.normalizeBaseUrlInput("  https://a.onrender.com/  "),
        )
    }

    @Test
    fun `a pasted health link becomes the server root`() {
        assertEquals(
            "https://a.onrender.com",
            SecureSettings.normalizeBaseUrlInput("https://a.onrender.com/health"),
        )
        assertEquals(
            "https://a.onrender.com",
            SecureSettings.normalizeBaseUrlInput("https://a.onrender.com/ping/"),
        )
    }

    @Test
    fun `blank and non http input is rejected`() {
        assertNull(SecureSettings.normalizeBaseUrlInput(""))
        assertNull(SecureSettings.normalizeBaseUrlInput("   "))
        assertNull(SecureSettings.normalizeBaseUrlInput("ftp://example.com"))
    }

    @Test
    fun `the example address is recognised as a placeholder and a real one is not`() {
        // A literal, not DEFAULT_BASE_URL: the app now ships pointing at the real
        // server, so the default is no longer the placeholder.
        assertTrue(SecureSettings.isPlaceholderUrl("https://your-service.onrender.com"))
        assertFalse(SecureSettings.isPlaceholderUrl("https://my-bridge.onrender.com"))
    }
}
