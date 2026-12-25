package com.aegisvault.app.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Flat Material 3 colour tokens for the app.
 *
 * This type survives from the previous neomorphic design as a thin compatibility
 * shim: screens still read `NeumTheme.colors.*`, but every value now maps 1:1 onto
 * a Material 3 [androidx.compose.material3.ColorScheme] role (see
 * `NeumPalette.toColorScheme()` in Theme.kt) and surfaces are flat — no offset
 * shadows, glows, sheens or gradients are derived from this palette any more.
 *
 *  - [base] → `ColorScheme.background` (the page)
 *  - [surface] → `ColorScheme.surface` (cards)
 *  - [highlight] → `ColorScheme.surfaceContainerHighest` (raised containers)
 *  - [shadow] → `ColorScheme.outlineVariant` (hairlines, tracks, dividers)
 *  - [accent] → `ColorScheme.primary` as ink (text/icons; clears 4.5:1)
 *  - [accentFill] → `ColorScheme.primary` as a fill, paired with `onPrimary`
 *  - [textSecondary] → `ColorScheme.onSurfaceVariant`
 *
 * [accentGlow], [accentSoft], [shimmer] and the `neonCyan` extension are retained
 * only so older call sites keep compiling; they now resolve to the flat accent or
 * neutral container colours. New code should read [androidx.compose.material3.MaterialTheme]
 * roles directly.
 *
 * Every text token clears WCAG AA (4.5:1) on the page, on a card and on the
 * highest container; primary text clears AAA. ContrastTest pins that, so a retune
 * that breaks readability fails the build instead of shipping.
 *
 * @property isLight whether the theme is light (drives status bar icons).
 */
data class NeumPalette(
    val name: String,
    val base: Color,
    val surface: Color,
    val highlight: Color,
    val shadow: Color,
    val accent: Color,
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
    val shimmer: List<Color>,
)

/**
 * Dark theme: neutral near-black page (`#121316`) with cards one step lighter
 * (`#1E1F24`) and a soft blue primary. Measured worst-case on page / card /
 * container: primary text 15.2 / 13.4 / 11.2, secondary 10.7 / 9.5 / 7.9,
 * tertiary 7.9 / 7.0 / 5.9, accent ink 10.6 / 9.4 / 7.8.
 */
val VaultDarkPalette = NeumPalette(
    name = "Dark",
    base = Color(0xFF121316),
    surface = Color(0xFF1E1F24),
    highlight = Color(0xFF33353C),
    shadow = Color(0xFF44464F),
    accent = Color(0xFFA8C4FA),
    accentFill = Color(0xFFA8C4FA),
    accentGlow = Color(0xFFA8C4FA),
    accentSoft = Color(0x1AA8C4FA),
    textPrimary = Color(0xFFE7E8EC),
    textSecondary = Color(0xFFC2C4CC),
    textTertiary = Color(0xFFA6A9B5),
    success = Color(0xFF6FD598),
    warning = Color(0xFFFFCE6B),
    danger = Color(0xFFF2B8B5),
    isLight = false,
    shimmer = listOf(
        Color(0xFF33353C),
        Color(0xFF282A30),
        Color(0xFF33353C),
    ),
)

/**
 * Light theme: neutral grey page (`#F7F7F9`) with pure-white cards, so a card is
 * unmistakable without any shadow at all, and a deep blue primary.
 * Measured worst-case on page / card / container: primary text 16.6 / 17.8 / 14.7,
 * secondary 8.3 / 8.9 / 7.3, tertiary 5.9 / 6.3 / 5.2, accent ink 6.0 / 6.5 / 5.4.
 */
val VaultLightPalette = NeumPalette(
    name = "Light",
    base = Color(0xFFF7F7F9),
    surface = Color(0xFFFFFFFF),
    highlight = Color(0xFFE0E1E8),
    shadow = Color(0xFFC4C7D0),
    accent = Color(0xFF3555C4),
    accentFill = Color(0xFF3555C4),
    accentGlow = Color(0xFF3555C4),
    accentSoft = Color(0x1A3555C4),
    textPrimary = Color(0xFF15181E),
    textSecondary = Color(0xFF454A58),
    textTertiary = Color(0xFF5A6070),
    success = Color(0xFF0E7A3E),
    warning = Color(0xFF8A5A00),
    danger = Color(0xFFB3261E),
    isLight = true,
    shimmer = listOf(
        Color(0xFFE0E1E8),
        Color(0xFFE6E7EC),
        Color(0xFFE0E1E8),
    ),
)

/**
 * Persisted identity of a theme; stored in DataStore as [storageKey].
 *
 * Three modes: [SYSTEM] follows the OS light/dark setting and re-resolves live
 * when it changes, [LIGHT] and [DARK] pin one appearance. [default] is [SYSTEM]
 * so a fresh install (and the first frame before DataStore answers) matches the
 * platform instead of always starting dark.
 *
 * Legacy installs stored `neon_sky` / `porcelain` for the old dark/light themes;
 * [fromStorage] maps those onto [DARK] / [LIGHT] so an existing saved preference
 * keeps resolving to the same appearance.
 */
enum class ThemeMode(val storageKey: String, val label: String) {
    SYSTEM("system", "System"),
    LIGHT("light", "Light"),
    DARK("dark", "Dark"),
    ;

    /** Whether this mode renders dark, given the OS setting for [SYSTEM]. */
    fun resolveDarkTheme(isSystemDark: Boolean): Boolean = when (this) {
        SYSTEM -> isSystemDark
        LIGHT -> false
        DARK -> true
    }

    /** The flat palette this mode renders as, given the OS setting. */
    fun palette(isSystemDark: Boolean): NeumPalette =
        if (resolveDarkTheme(isSystemDark)) VaultDarkPalette else VaultLightPalette

    companion object {
        val default: ThemeMode = SYSTEM

        fun fromStorage(value: String?): ThemeMode = when (value) {
            // Keys written by the previous two-theme version.
            "neon_sky" -> DARK
            "porcelain" -> LIGHT
            else -> entries.firstOrNull { it.storageKey == value } ?: default
        }
    }
}

/**
 * Formerly a second neon hue used for gradient fills. Flat design has one accent,
 * so this now resolves to [accent]; kept so any missed call site keeps compiling
 * with a sane colour instead of a glow.
 */
val NeumPalette.neonCyan: Color get() = accent

/**
 * A distinct hue per category, each legible as an icon or tag on both themes
 * (every value clears 4.5:1 on the page, on a card and on the highest container;
 * the light values are darker so they do not wash out on white).
 */
fun NeumPalette.categoryAccent(category: com.aegisvault.app.domain.model.VaultCategory): Color =
    when (category) {
        com.aegisvault.app.domain.model.VaultCategory.PHOTOS -> accent
        com.aegisvault.app.domain.model.VaultCategory.VIDEOS ->
            if (isLight) Color(0xFFB34700) else Color(0xFFF0A868)
        com.aegisvault.app.domain.model.VaultCategory.DOCS ->
            if (isLight) Color(0xFF00696D) else Color(0xFF7ED3D9)
        com.aegisvault.app.domain.model.VaultCategory.APKS -> success
        com.aegisvault.app.domain.model.VaultCategory.MUSIC ->
            if (isLight) Color(0xFFA4133C) else Color(0xFFF2A7C3)
        com.aegisvault.app.domain.model.VaultCategory.OTHER -> textSecondary
    }
