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
    fun `the factory placeholder is recognised`() {
        // The placeholder is still recognised as a placeholder — that is what the
        // function is for. What changed is that it is no longer the *shipped default*:
        // defaulting to a resolvable-but-wrong host made a fresh install dial nothing
        // and report it as a credential failure. The old assertion pinned that bug in
        // place.
        assertFalse(SecureSettings.isPlaceholderUrl(SecureSettings.DEFAULT_BASE_URL))
        assertTrue(SecureSettings.isPlaceholderUrl("https://your-service.onrender.com"))
        assertFalse(SecureSettings.isPlaceholderUrl("https://my-bridge.onrender.com"))
    }

    @Test
    fun `the shipped default points at the real bridge`() {
        assertTrue(SecureSettings.isValidBaseUrl(SecureSettings.DEFAULT_BASE_URL))
        assertEquals(
            "https://one00-hrzf.onrender.com",
            SecureSettings.DEFAULT_BASE_URL,
        )
    }
}
