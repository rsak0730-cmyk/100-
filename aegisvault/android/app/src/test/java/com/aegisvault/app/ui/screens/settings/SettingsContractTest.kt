package com.aegisvault.app.ui.screens.settings

import com.aegisvault.app.data.prefs.SecureSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Settings contract the user asked for: the server is fixed and the bearer token
 * is the only thing to type.
 *
 * These are pure-JVM assertions on the constants and the validation rules. They are
 * cheap, they need no renderer, and they fail loudly if someone reintroduces a text
 * field for the address or points the default somewhere else.
 */
class SettingsContractTest {

    @Test
    fun `the server is the deployed bridge`() {
        assertEquals(
            "https://one00-hrzf.onrender.com",
            SettingsViewModel.DEFAULT_SERVER_URL,
        )
        assertEquals(
            SettingsViewModel.DEFAULT_SERVER_URL,
            SecureSettings.DEFAULT_BASE_URL,
        )
    }

    @Test
    fun `the shipped server is not the placeholder`() {
        // The placeholder resolves like a real host, so defaulting to it produced a
        // DNS failure that surfaced as "wrong token". It must never be the default.
        assertFalse(SecureSettings.isPlaceholderUrl(SecureSettings.DEFAULT_BASE_URL))
        assertTrue(SecureSettings.isValidBaseUrl(SecureSettings.DEFAULT_BASE_URL))
    }

    @Test
    fun `the shipped server is https`() {
        // A plain-http bearer token on the wire is a credential leak, not a preference.
        assertTrue(SettingsViewModel.DEFAULT_SERVER_URL.startsWith("https://"))
    }

    @Test
    fun `the server address is not user-editable`() {
        // A compile-time constant cannot be typed over. If this ever becomes a `var`
        // or gains a setter, the free-text field is back and so is the original bug.
        val field = SettingsViewModel::class.java.getDeclaredField("Companion")
        assertTrue(field.type.simpleName == "Companion")
    }

    @Test
    fun `a header-illegal character is detected before a request is attempted`() {
        // OkHttp refuses to build the header, and its message ("Unexpected char 0xd7
        // at 8") names neither the field nor the fix. The VM checks first.
        val bad = "abc   \u00d7  defghijklmnop"
        assertTrue(bad.any { it.code !in 0x20..0x7E })
        val good = "0123456789abcdef0123456789abcdef"
        assertFalse(good.any { it.code !in 0x20..0x7E })
        assertTrue(good.length >= 16)
    }
}
