package com.aegisvault.app.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Theme-mode resolution: the persisted value must always resolve (including
 * values written by the previous two-theme version), and System mode must
 * follow the OS setting in both directions.
 */
class ThemeModeTest {

    @Test
    fun `storage keys round-trip`() {
        for (mode in ThemeMode.entries) {
            assertEquals(mode, ThemeMode.fromStorage(mode.storageKey))
        }
    }

    @Test
    fun `legacy storage keys map to the same appearance`() {
        // The pre-redesign app persisted these for its dark/light themes.
        assertEquals(ThemeMode.DARK, ThemeMode.fromStorage("neon_sky"))
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromStorage("porcelain"))
    }

    @Test
    fun `unknown and missing values fall back to the default`() {
        assertEquals(ThemeMode.default, ThemeMode.fromStorage(null))
        assertEquals(ThemeMode.default, ThemeMode.fromStorage("sepia"))
        assertEquals(ThemeMode.default, ThemeMode.fromStorage(""))
    }

    @Test
    fun `the default follows the system`() {
        // Fresh installs (and the first frame on every launch, before DataStore
        // answers) start at System so they match the OS and the XML window
        // background instead of always flashing dark.
        assertEquals(ThemeMode.SYSTEM, ThemeMode.default)
    }

    @Test
    fun `system mode resolves with the OS setting`() {
        assertTrue(ThemeMode.SYSTEM.resolveDarkTheme(isSystemDark = true))
        assertFalse(ThemeMode.SYSTEM.resolveDarkTheme(isSystemDark = false))
        assertEquals(VaultDarkPalette, ThemeMode.SYSTEM.palette(isSystemDark = true))
        assertEquals(VaultLightPalette, ThemeMode.SYSTEM.palette(isSystemDark = false))
    }

    @Test
    fun `explicit modes ignore the OS setting`() {
        assertFalse(ThemeMode.LIGHT.resolveDarkTheme(isSystemDark = true))
        assertTrue(ThemeMode.DARK.resolveDarkTheme(isSystemDark = false))
        assertEquals(VaultLightPalette, ThemeMode.LIGHT.palette(isSystemDark = true))
        assertEquals(VaultDarkPalette, ThemeMode.DARK.palette(isSystemDark = false))
    }
}
