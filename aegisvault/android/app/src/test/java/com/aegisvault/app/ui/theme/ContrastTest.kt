package com.aegisvault.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import com.aegisvault.app.domain.model.VaultCategory
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WCAG AA contrast floors for the flat Material 3 palettes and colour schemes.
 *
 * Pins every text-bearing token against every surface it can land on — page,
 * card and highest container for palette tokens; every onX/X role pair (plus
 * onSurface over all container tones) for the schemes themselves. The scheme
 * pairs are what dialogs, sheets, menus and snackbars actually paint, so a
 * retune that leaves body text readable but breaks, say, `onPrimaryContainer`
 * fails here instead of shipping.
 *
 * All tokens are opaque, so alpha is ignored below.
 */
class ContrastTest {

    private fun luminance(c: Color): Double {
        fun channel(s: Float): Double =
            if (s <= 0.03928f) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        return 0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)
    }

    private fun Double.pow(e: Double): Double = Math.pow(this, e)

    private fun ratio(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun assertFloor(scheme: String, what: String, fg: Color, bg: Color, floor: Double) {
        val r = ratio(fg, bg)
        assertTrue(
            "$scheme $what contrast %.2f is below %.1f".format(r, floor),
            r >= floor,
        )
    }

    private fun checkPalette(p: NeumPalette) {
        val surfaces = listOf(
            "base" to p.base,
            "surface" to p.surface,
            "highlight(containerHighest)" to p.highlight,
        )
        for ((surfaceName, surfaceColor) in surfaces) {
            assertFloor(p.name, "textPrimary on $surfaceName", p.textPrimary, surfaceColor, 4.5)
            assertFloor(p.name, "textSecondary on $surfaceName", p.textSecondary, surfaceColor, 4.5)
            assertFloor(p.name, "textTertiary on $surfaceName", p.textTertiary, surfaceColor, 4.5)
            assertFloor(p.name, "accent on $surfaceName", p.accent, surfaceColor, 4.5)
            assertFloor(p.name, "success on $surfaceName", p.success, surfaceColor, 4.5)
            assertFloor(p.name, "warning on $surfaceName", p.warning, surfaceColor, 4.5)
            assertFloor(p.name, "danger on $surfaceName", p.danger, surfaceColor, 4.5)
        }
        // Primary text is body copy everywhere: hold it to AAA, not just AA.
        for ((surfaceName, surfaceColor) in surfaces) {
            assertFloor(p.name, "textPrimary(AAA) on $surfaceName", p.textPrimary, surfaceColor, 7.0)
        }
        assertFloor(p.name, "accent", p.accent, p.base, 4.5)
        assertFloor(p.name, "accent", p.accent, p.surface, 4.5)
    }

    @Test
    fun `dark theme text is readable on its page colours`() = checkPalette(VaultDarkPalette)

    @Test
    fun `light theme text is readable on its page colours`() = checkPalette(VaultLightPalette)

    private fun checkScheme(name: String, scheme: ColorScheme) {
        val pairs = listOf(
            Triple("onPrimary/primary", scheme.onPrimary, scheme.primary),
            Triple("onPrimaryContainer/primaryContainer", scheme.onPrimaryContainer, scheme.primaryContainer),
            Triple("onSecondary/secondary", scheme.onSecondary, scheme.secondary),
            Triple("onSecondaryContainer/secondaryContainer", scheme.onSecondaryContainer, scheme.secondaryContainer),
            Triple("onTertiary/tertiary", scheme.onTertiary, scheme.tertiary),
            Triple("onTertiaryContainer/tertiaryContainer", scheme.onTertiaryContainer, scheme.tertiaryContainer),
            Triple("onError/error", scheme.onError, scheme.error),
            Triple("onErrorContainer/errorContainer", scheme.onErrorContainer, scheme.errorContainer),
            Triple("onBackground/background", scheme.onBackground, scheme.background),
            Triple("onSurface/surface", scheme.onSurface, scheme.surface),
            Triple("onSurfaceVariant/surfaceVariant", scheme.onSurfaceVariant, scheme.surfaceVariant),
            Triple("inverseOnSurface/inverseSurface", scheme.inverseOnSurface, scheme.inverseSurface),
        )
        for ((what, fg, bg) in pairs) {
            assertFloor(name, what, fg, bg, 4.5)
        }
        // Dialogs and sheets paint onSurface / onSurfaceVariant over container tones.
        val containers = listOf(
            scheme.surfaceContainerLowest,
            scheme.surfaceContainerLow,
            scheme.surfaceContainer,
            scheme.surfaceContainerHigh,
            scheme.surfaceContainerHighest,
        )
        containers.forEachIndexed { index, container ->
            assertFloor(name, "onSurface/container[$index]", scheme.onSurface, container, 4.5)
            assertFloor(name, "onSurfaceVariant/container[$index]", scheme.onSurfaceVariant, container, 4.5)
        }
    }

    @Test
    fun `dark scheme role pairs clear AA`() = checkScheme("Dark", VaultDarkPalette.toColorScheme())

    @Test
    fun `light scheme role pairs clear AA`() = checkScheme("Light", VaultLightPalette.toColorScheme())

    @Test
    fun `accent fill carries its paired onPrimary ink`() {
        for (p in listOf(VaultDarkPalette, VaultLightPalette)) {
            val scheme = p.toColorScheme()
            assertFloor(
                p.name,
                "onPrimary/accentFill",
                scheme.onPrimary,
                p.accentFill,
                4.5,
            )
        }
    }

    @Test
    fun `category accents are legible on page and card`() {
        for (p in listOf(VaultDarkPalette, VaultLightPalette)) {
            for (category in VaultCategory.entries) {
                val accent = p.categoryAccent(category)
                assertFloor(p.name, "$category on base", accent, p.base, 4.5)
                assertFloor(p.name, "$category on surface", accent, p.surface, 4.5)
            }
        }
    }
}
