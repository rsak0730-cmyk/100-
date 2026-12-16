package com.aegisvault.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Text must stay readable on the surfaces it is drawn on, in BOTH themes.
 *
 * "Fix the text colour according to the background" was a recurring complaint, and
 * each time the cause was a background the palette was not designed for (a photo
 * behind the header, a scrim that let mid-tones through) rather than a wrong text
 * colour. This pins the palette side of the contract: every text token against the
 * two page colours it is meant for, at the WCAG AA ratios. If someone retunes a
 * colour and breaks readability, this fails with the pair and the ratio.
 */
class PaletteContrastTest {

    private fun ratio(a: Color, b: Color): Double {
        val l1 = a.luminance().toDouble()
        val l2 = b.luminance().toDouble()
        val hi = maxOf(l1, l2)
        val lo = minOf(l1, l2)
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun check(name: String, palette: NeumPalette) {
        val pages = mapOf("base" to palette.base, "surface" to palette.surface)
        // token -> minimum ratio. Primary text gets the AAA ramp; secondary, hint and
        // status colours (used as small labels) get AA.
        val tokens = listOf(
            Triple("textPrimary", palette.textPrimary, 7.0),
            Triple("textSecondary", palette.textSecondary, 4.5),
            Triple("textTertiary", palette.textTertiary, 4.5),
            Triple("accent", palette.accent, 4.5),
            Triple("success", palette.success, 4.5),
            Triple("warning", palette.warning, 4.5),
            Triple("danger", palette.danger, 4.5),
        )
        for ((pageName, page) in pages) {
            for ((tokenName, color, minimum) in tokens) {
                val actual = ratio(color, page)
                assertTrue(
                    "$name: $tokenName on $pageName is %.2f:1, needs at least %.1f:1".format(actual, minimum),
                    actual >= minimum,
                )
            }
        }
    }

    @Test
    fun `dark theme text is readable on its page colours`() = check("NeonSky", NeonSkyPalette)

    @Test
    fun `light theme text is readable on its page colours`() = check("Porcelain", PorcelainPalette)
}
