package com.aegisvault.app.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WCAG contrast floors for the type ramp.
 *
 * ## Why this exists
 *
 * The user reported "the background and the text are mixed with each other". That is
 * not a matter of taste: it is a measurable ratio, and a colour token can be checked
 * against every surface it is actually drawn on. This test pins each text token to
 * the worst background it sits on and fails below the floor, so a future palette
 * tweak cannot quietly make a label unreadable again.
 *
 * Floors used: 4.5:1 for body and label text (WCAG AA for normal text), 3:1 for large
 * display text and for purely graphical affordances (AA for large text and for
 * non-text contrast).
 */
class ContrastTest {

    /** Relative luminance per WCAG 2.1, on linearised sRGB. */
    private fun luminance(c: Color): Double {
        fun channel(v: Float): Double {
            val s = v.toDouble()
            return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)
    }

    private fun ratio(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        val lighter = maxOf(la, lb)
        val darker = minOf(la, lb)
        return (lighter + 0.05) / (darker + 0.05)
    }

    /** Every surface a text token can be drawn on. */
    private fun surfaces(p: NeumPalette): List<Pair<String, Color>> = listOf(
        "base" to p.base,
        "surface" to p.surface,
        "highlight" to p.highlight,
    )

    private fun assertFloor(
        p: NeumPalette,
        paletteName: String,
        tokenName: String,
        token: Color,
        floor: Double,
    ) {
        for ((surfaceName, surface) in surfaces(p)) {
            val r = ratio(token, surface)
            assertTrue(
                "$paletteName: $tokenName on $surfaceName is ${"%.2f".format(r)}:1, " +
                    "below the $floor:1 floor — this is the 'text and background mixed " +
                    "together' class of bug",
                r >= floor,
            )
        }
    }

    @Test
    fun `neon sky text is readable on every surface`() {
        val p = NeonSkyPalette
        assertFloor(p, "NeonSky", "textPrimary", p.textPrimary, 4.5)
        assertFloor(p, "NeonSky", "textSecondary", p.textSecondary, 4.5)
        // Tertiary is used for hint and meta text at ~11sp, so it is body text, not
        // decoration; it gets the same 4.5 floor.
        assertFloor(p, "NeonSky", "textTertiary", p.textTertiary, 4.5)
    }

    @Test
    fun `porcelain text is readable on every surface`() {
        val p = PorcelainPalette
        assertFloor(p, "Porcelain", "textPrimary", p.textPrimary, 4.5)
        assertFloor(p, "Porcelain", "textSecondary", p.textSecondary, 4.5)
        assertFloor(p, "Porcelain", "textTertiary", p.textTertiary, 4.5)
    }

    @Test
    fun `accent ink is readable where it is used as text`() {
        // `accent` is used for labels and icons; `accentFill` is a background, so it
        // only needs non-text contrast against the page.
        assertFloor(NeonSkyPalette, "NeonSky", "accent", NeonSkyPalette.accent, 4.5)
        assertFloor(PorcelainPalette, "Porcelain", "accent", PorcelainPalette.accent, 4.5)
    }

    @Test
    fun `accent fills are distinguishable from the page`() {
        for (p in listOf("NeonSky" to NeonSkyPalette, "Porcelain" to PorcelainPalette)) {
            val (name, palette) = p
            val r = ratio(palette.accentFill, palette.base)
            assertTrue(
                "$name: accentFill on base is ${"%.2f".format(r)}:1, below 3:1 — the pill " +
                    "and active states would be invisible",
                r >= 3.0,
            )
        }
    }

    @Test
    fun `danger and success are readable when used as text`() {
        for ((name, palette) in listOf("NeonSky" to NeonSkyPalette, "Porcelain" to PorcelainPalette)) {
            val danger = ratio(palette.danger, palette.base)
            assertTrue("$name: danger on base is ${"%.2f".format(danger)}:1", danger >= 4.5)
            val success = ratio(palette.success, palette.base)
            assertTrue("$name: success on base is ${"%.2f".format(success)}:1", success >= 4.5)
        }
    }

    @Test
    fun `the type ramp is ordered`() {
        // If tertiary is ever brighter than secondary the hierarchy inverts and every
        // hint reads louder than the label it annotates.
        for ((name, palette) in listOf("NeonSky" to NeonSkyPalette, "Porcelain" to PorcelainPalette)) {
            val primary = luminance(palette.textPrimary)
            val secondary = luminance(palette.textSecondary)
            val tertiary = luminance(palette.textTertiary)
            val base = luminance(palette.base)
            // Distance from the background, not raw luminance: Porcelain is light-on-
            // light, so "brighter" is the wrong direction there.
            val dPrimary = Math.abs(primary - base)
            val dSecondary = Math.abs(secondary - base)
            val dTertiary = Math.abs(tertiary - base)
            assertTrue(
                "$name: ramp out of order — primary $dPrimary, secondary $dSecondary, " +
                    "tertiary $dTertiary",
                dPrimary >= dSecondary && dSecondary >= dTertiary,
            )
        }
    }
}
