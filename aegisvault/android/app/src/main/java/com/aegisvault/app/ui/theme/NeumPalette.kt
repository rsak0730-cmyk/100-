package com.aegisvault.app.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * A complete neomorphic palette.
 *
 * Neomorphism needs more than a set of accents: every surface must know the
 * colour of the light it is lit by (top-left highlight) and the colour of the
 * shadow it casts (bottom-right). Those two values are what make a shape look
 * extruded from — or pressed into — the background, so they live in the
 * palette rather than being derived at the call site.
 *
 * @property base the page/background colour everything is carved from.
 * @property surface the colour of a raised card (usually base, or one step up).
 * @property highlight top-left light. Lighter than [base].
 * @property shadow bottom-right shadow. Darker than [base].
 * @property accent the neon/brand colour used for active state.
 * @property accentGlow a translucent accent used for outer glows.
 * @property textPrimary / textSecondary / textTertiary the type ramp.
 * @property isLight whether the theme is light (drives status bar icons).
 */
data class NeumPalette(
    val name: String,
    val base: Color,
    val surface: Color,
    val highlight: Color,
    val shadow: Color,
    val accent: Color,

    /**
     * Vivid accent for *large fills* — a 22dp selection badge, a progress arc's
     * thick end, a decorative dot — where the shape is big enough to read as
     * "accent-coloured" without the hue having to carry meaning at small size.
     *
     * Separate from [accent] because the two roles have opposite contrast needs.
     * Ink must clear 4.5:1 against the page; a fill must look saturated. Driving
     * both from one value forces a choice: Porcelain's original #0284C7 was the
     * right fill and a 3.45:1 text colour. On the dark theme the vivid hue is
     * already legible, so this is the same value there.
     */
    val accentFill: Color,
    val accentGlow: Color,
    val accentSoft: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val isLight: Boolean,
    /** Gradient stops for the shimmering header text. */
    val shimmer: List<Color>,
)

/**
 * Neon Sky-Blue Dark Neomorphism — the default.
 *
 * Base `#141923`, light `#202838`, shadow `#090C11`, accent `#38BDF8`/`#00E5FF`.
 * The base is deliberately not black: pure black has no room for a shadow, so
 * neomorphism collapses into flat squares on an AMOLED surface.
 */
val NeonSkyPalette = NeumPalette(
    name = "Neon Sky",
    base = Color(0xFF141923),
    surface = Color(0xFF181E29),
    highlight = Color(0xFF202838),
    shadow = Color(0xFF090C11),
    accent = Color(0xFF38BDF8),
    // 8.22:1 on the page, so the vivid hue is already legible as ink; no split
    // needed. Kept as an explicit token so call sites do not branch on theme.
    accentFill = Color(0xFF38BDF8),
    accentGlow = Color(0x5538BDF8),
    accentSoft = Color(0x1F38BDF8),
    textPrimary = Color(0xFFEAF2FF),
    textSecondary = Color(0xFF93A4BE),
    // #5A6880 measured 2.97:1 on `surface` and 3.12:1 on `base` — under the 3:1
    // floor for even large text. #7A8A9F cleared base and surface (5.00 and 4.75)
    // but measured 4.19:1 on `highlight`, which is the colour of every raised card's
    // top-left rim; hint text sitting there was the "text and background mixed"
    // report. #869BB2 clears all three (worst 5.17:1) and the contrast test pins it.
    textTertiary = Color(0xFF869BB2),
    success = Color(0xFF34D399),
    warning = Color(0xFFFBBF24),
    danger = Color(0xFFFB7185),
    isLight = false,
    shimmer = listOf(
        Color(0xFF38BDF8),
        Color(0xFF00E5FF),
        Color(0xFF8B9CFF),
        Color(0xFF38BDF8),
    ),
)

/**
 * Porcelain White Neomorphism.
 *
 * Base `#E6ECF5`, light `#FFFFFF`, shadow `#C3CEE0`, accent `#0284C7`.
 * Light neomorphism is harder than dark: too much contrast reads as a drop
 * shadow, too little as a smudge. These values keep the shadow ~12% darker
 * than the base and the highlight pure white.
 */
val PorcelainPalette = NeumPalette(
    name = "Porcelain",
    base = Color(0xFFE6ECF5),
    surface = Color(0xFFEDF1F8),
    highlight = Color(0xFFFFFFFF),
    shadow = Color(0xFFC3CEE0),
    // #0284C7 is 3.45:1 on the base: the right fill, the wrong ink. `accent`
    // carries the darkened, legible value; `accentFill` keeps the original hue
    // so large shapes stay saturated. Glows and soft tints follow the fill, since
    // they are translucent washes of that hue, not of the text colour.
    accent = Color(0xFF02679B),
    accentFill = Color(0xFF0284C7),
    accentGlow = Color(0x440284C7),
    accentSoft = Color(0x1A0284C7),
    textPrimary = Color(0xFF152436),
    // Was #5C7089 / #90A1B8: 4.28:1 and 2.22:1 on the tinted base, so the
    // secondary ramp was only readable at large sizes and the tertiary barely
    // visible at all. These clear 4.5:1 on both base and surface.
    textSecondary = Color(0xFF4A5B70),
    textTertiary = Color(0xFF586A7F),
    // Was #059669 / #D97706 / #DC2626: warning was 2.68:1, i.e. an amber that
    // vanished on the pale blue page. Darkened to stay legible on a tint.
    success = Color(0xFF047857),
    warning = Color(0xFFA94C07),
    danger = Color(0xFFC81E1E),
    isLight = true,
    shimmer = listOf(
        Color(0xFF0284C7),
        Color(0xFF0EA5E9),
        Color(0xFF38BDF8),
        Color(0xFF0284C7),
    ),
)

/** Persisted identity of a theme; stored in DataStore as [storageKey]. */
enum class ThemeMode(val storageKey: String, val label: String, val palette: NeumPalette) {
    NEON_SKY("neon_sky", "Neon Sky", NeonSkyPalette),
    PORCELAIN("porcelain", "Porcelain", PorcelainPalette),
    ;

    val next: ThemeMode
        get() = if (this == NEON_SKY) PORCELAIN else NEON_SKY

    companion object {
        val default: ThemeMode = NEON_SKY

        fun fromStorage(value: String?): ThemeMode =
            entries.firstOrNull { it.storageKey == value } ?: default
    }
}

/** Convenience accessors so call sites read `palette.accent` not `AegisColors.Cyan`. */
val NeumPalette.neonCyan: Color get() = if (isLight) Color(0xFF0284C7) else Color(0xFF00E5FF)

/** Category accent that stays legible on both themes. */
fun NeumPalette.categoryAccent(category: com.aegisvault.app.domain.model.VaultCategory): Color =
    when (category) {
        com.aegisvault.app.domain.model.VaultCategory.PHOTOS -> accent
        com.aegisvault.app.domain.model.VaultCategory.VIDEOS -> Color(0xFF8B9CFF)
        com.aegisvault.app.domain.model.VaultCategory.DOCS -> Color(0xFF6FA8FF)
        com.aegisvault.app.domain.model.VaultCategory.APKS -> success
        com.aegisvault.app.domain.model.VaultCategory.MUSIC -> Color(0xFFF472B6)
        com.aegisvault.app.domain.model.VaultCategory.OTHER -> textSecondary
    }
