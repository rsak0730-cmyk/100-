package com.aegisvault.app.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * A complete palette for the app's raised-and-recessed surfaces.
 *
 * Every surface must know the colour of the light it is lit by (top-left) and the
 * colour of the shadow it casts (bottom-right). Those two values are what make a
 * shape look lifted from — or pressed into — the page, so they live in the palette
 * rather than being derived at the call site.
 *
 * ## What changed in this redesign
 *
 * The previous palettes put a card (`surface`) within 4% of the page (`base`), so a
 * card was told apart from the page only by a faint shadow. On a phone in daylight
 * that read as one grey smear with text floating on it. Here a card is visibly a
 * different surface: about 1.14:1 lighter than the page in the dark theme, and pure
 * white on a warm paper page in the light one. The shadows then only have to polish
 * an edge that is already there.
 *
 * Every text token clears WCAG AA on the page, on a card and on the rim colour, and
 * primary text clears AAA. [PaletteContrastTest] pins that, so a retune that breaks
 * readability fails the build instead of shipping.
 *
 * @property base the page colour; recessed wells (search fields, tracks) use it too.
 * @property surface the colour of a raised card, one clear step off [base].
 * @property highlight top-left light and the rim of a raised card.
 * @property shadow bottom-right shadow.
 * @property accent brand colour as *ink*: text, icons, outlines. Must clear 4.5:1.
 * @property accentFill the same hue as a *fill*: badges, progress ends, big shapes.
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
     * Ink must clear 4.5:1 against the page; a fill must look saturated.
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
 * Midnight — the default dark theme.
 *
 * A deep blue-black page (`#0B1020`) with cards one clear step lighter (`#161D36`)
 * and a periwinkle accent. The page is deliberately not pure black: black has no
 * room for a shadow, and it makes a cool-toned card look like a hole.
 *
 * Measured on page / card / rim: primary text 17.5 / 15.4 / 12.4, secondary
 * 10.1 / 8.9 / 7.1, tertiary 7.3 / 6.4 / 5.1, accent ink 8.3 / 7.3 / 5.9.
 */
val NeonSkyPalette = NeumPalette(
    name = "Midnight",
    base = Color(0xFF0B1020),
    surface = Color(0xFF161D36),
    highlight = Color(0xFF232D52),
    shadow = Color(0xFF04070F),
    accent = Color(0xFF8FA8FF),
    accentFill = Color(0xFF6F8CFF),
    accentGlow = Color(0x556F8CFF),
    accentSoft = Color(0x226F8CFF),
    textPrimary = Color(0xFFF3F6FF),
    textSecondary = Color(0xFFB3BDD8),
    textTertiary = Color(0xFF94A0C0),
    success = Color(0xFF41E0A0),
    warning = Color(0xFFFFC857),
    danger = Color(0xFFFF7A8C),
    isLight = false,
    shimmer = listOf(
        Color(0xFF8FA8FF),
        Color(0xFF6FD3FF),
        Color(0xFFB28CFF),
        Color(0xFF8FA8FF),
    ),
)

/**
 * Linen — the light theme.
 *
 * A warm paper page (`#F3F1EC`) with pure-white cards, so a card is unmistakable
 * without any shadow at all, and an ink-blue accent (`#2B49C9`). Warm rather than
 * the previous blue-grey, which turned every grey label into a cold smudge.
 *
 * Measured on page / card: primary text 16.0 / 18.1, secondary 7.2 / 8.2,
 * tertiary 5.5 / 6.3, accent ink 6.4 / 7.2; the status colours all clear 4.8.
 */
val PorcelainPalette = NeumPalette(
    name = "Linen",
    base = Color(0xFFF3F1EC),
    surface = Color(0xFFFFFFFF),
    highlight = Color(0xFFFFFFFF),
    shadow = Color(0xFFD6D0C4),
    accent = Color(0xFF2B49C9),
    accentFill = Color(0xFF4A67F0),
    accentGlow = Color(0x444A67F0),
    accentSoft = Color(0x1A4A67F0),
    textPrimary = Color(0xFF14161D),
    textSecondary = Color(0xFF484F63),
    textTertiary = Color(0xFF586078),
    success = Color(0xFF0F7A4D),
    warning = Color(0xFF8F5200),
    danger = Color(0xFFB3202B),
    isLight = true,
    shimmer = listOf(
        Color(0xFF2B49C9),
        Color(0xFF4A67F0),
        Color(0xFF7A5CF0),
        Color(0xFF2B49C9),
    ),
)

/**
 * Persisted identity of a theme; stored in DataStore as [storageKey].
 *
 * The storage keys are unchanged on purpose so a saved preference still resolves;
 * only the display names and the colours behind them are new.
 */
enum class ThemeMode(val storageKey: String, val label: String, val palette: NeumPalette) {
    NEON_SKY("neon_sky", "Midnight", NeonSkyPalette),
    PORCELAIN("porcelain", "Linen", PorcelainPalette),
    ;

    val next: ThemeMode
        get() = if (this == NEON_SKY) PORCELAIN else NEON_SKY

    companion object {
        val default: ThemeMode = NEON_SKY

        fun fromStorage(value: String?): ThemeMode =
            entries.firstOrNull { it.storageKey == value } ?: default
    }
}

/** Bright accent for thin glows and focus rings; legible as a line on either page. */
val NeumPalette.neonCyan: Color get() = if (isLight) Color(0xFF4A67F0) else Color(0xFF9DB4FF)

/**
 * A distinct hue per category, each legible as an icon or tag on both themes
 * (every value clears 4.5:1 on the page and on a card; the light ones are darker
 * so they do not wash out on white).
 */
fun NeumPalette.categoryAccent(category: com.aegisvault.app.domain.model.VaultCategory): Color =
    when (category) {
        com.aegisvault.app.domain.model.VaultCategory.PHOTOS -> accent
        com.aegisvault.app.domain.model.VaultCategory.VIDEOS ->
            if (isLight) Color(0xFFC2410C) else Color(0xFFFF9F6B)
        com.aegisvault.app.domain.model.VaultCategory.DOCS ->
            if (isLight) Color(0xFF0E7490) else Color(0xFF5CD6E0)
        com.aegisvault.app.domain.model.VaultCategory.APKS -> success
        com.aegisvault.app.domain.model.VaultCategory.MUSIC ->
            if (isLight) Color(0xFFBE185D) else Color(0xFFF58BD4)
        com.aegisvault.app.domain.model.VaultCategory.OTHER -> textSecondary
    }
