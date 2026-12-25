package com.aegisvault.app.ui.theme

import android.app.Activity
import android.graphics.drawable.ColorDrawable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/**
 * The active palette, exposed through composition so any composable can read it
 * without threading a parameter through every signature.
 *
 * `staticCompositionLocalOf` is correct here (rather than `compositionLocalOf`):
 * the theme changes at most once per user action (or when the OS flips light/dark
 * in System mode), so invalidating the whole subtree on change is cheaper than
 * tracking every reader.
 */
val LocalNeumPalette = staticCompositionLocalOf<NeumPalette> { VaultDarkPalette }

/** The active theme mode, needed by the Settings screen to render the selector. */
val LocalThemeMode = staticCompositionLocalOf<ThemeMode> { ThemeMode.default }

/**
 * Palette accessor. Reads as `NeumTheme.colors.accent`, which keeps call sites
 * short while still being a composition read (so recomposition works).
 *
 * This is a compatibility shim over the Material 3 [MaterialTheme.colorScheme];
 * new code should read the colour scheme directly.
 */
object NeumTheme {
    val colors: NeumPalette
        @Composable
        @ReadOnlyComposable
        get() = LocalNeumPalette.current

    val mode: ThemeMode
        @Composable
        @ReadOnlyComposable
        get() = LocalThemeMode.current
}

/**
 * The complete, centralized Material 3 colour scheme for this palette.
 *
 * Every role is specified explicitly — including the surface containers, inverse
 * colours, fixed colours, scrim and surface dim/bright — so dialogs, sheets,
 * menus and snackbars (which paint container/inverse roles) match the page
 * instead of falling back to Material defaults that clash with it. `onPrimary`
 * is the paired ink for a filled primary (`#FFFFFF` on the light accent blue,
 * `#0B2240` on the dark one); both pairs clear 4.5:1, which the previous scheme
 * did not guarantee (it reused the page colour as `onPrimary`/`onError`).
 */
internal fun NeumPalette.toColorScheme() =
    if (isLight) {
        lightColorScheme(
            primary = accent,
            onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFFDCE3FB),
            onPrimaryContainer = Color(0xFF0C1F4D),
            secondary = Color(0xFF5A6172),
            onSecondary = Color(0xFFFFFFFF),
            secondaryContainer = Color(0xFFDFE3EC),
            onSecondaryContainer = Color(0xFF181C26),
            tertiary = Color(0xFF6E5A00),
            onTertiary = Color(0xFFFFFFFF),
            tertiaryContainer = Color(0xFFF9EBC8),
            onTertiaryContainer = Color(0xFF221A00),
            error = danger,
            onError = Color(0xFFFFFFFF),
            errorContainer = Color(0xFFF9DEDC),
            onErrorContainer = Color(0xFF93000A),
            background = base,
            onBackground = textPrimary,
            surface = surface,
            onSurface = textPrimary,
            surfaceVariant = Color(0xFFE2E4EB),
            onSurfaceVariant = textSecondary,
            surfaceTint = accent,
            inverseSurface = Color(0xFF2E3036),
            inverseOnSurface = Color(0xFFF1F1F4),
            inversePrimary = Color(0xFFA8C4FA),
            outline = Color(0xFF747886),
            outlineVariant = shadow,
            scrim = Color(0xFF000000),
            surfaceBright = base,
            surfaceDim = Color(0xFFD9DAE0),
            surfaceContainerLowest = Color(0xFFFFFFFF),
            surfaceContainerLow = Color(0xFFF2F3F7),
            surfaceContainer = Color(0xFFECECF1),
            surfaceContainerHigh = Color(0xFFE6E7EC),
            surfaceContainerHighest = highlight,
            primaryFixed = Color(0xFFDCE3FB),
            onPrimaryFixed = Color(0xFF0C1F4D),
            primaryFixedDim = Color(0xFFB7C6FF),
            onPrimaryFixedVariant = Color(0xFF24437C),
            secondaryFixed = Color(0xFFDFE3EC),
            onSecondaryFixed = Color(0xFF181C26),
            secondaryFixedDim = Color(0xFFC3C8D8),
            onSecondaryFixedVariant = Color(0xFF3E475A),
            tertiaryFixed = Color(0xFFF9EBC8),
            onTertiaryFixed = Color(0xFF221A00),
            tertiaryFixedDim = Color(0xFFE3C36A),
            onTertiaryFixedVariant = Color(0xFF574400),
        )
    } else {
        darkColorScheme(
            primary = accent,
            onPrimary = Color(0xFF0B2240),
            primaryContainer = Color(0xFF24437C),
            onPrimaryContainer = Color(0xFFD9E2FF),
            secondary = Color(0xFFBEC6DC),
            onSecondary = Color(0xFF283041),
            secondaryContainer = Color(0xFF3E475A),
            onSecondaryContainer = Color(0xFFDAE2F9),
            tertiary = Color(0xFFE3C36A),
            onTertiary = Color(0xFF3A2E00),
            tertiaryContainer = Color(0xFF574400),
            onTertiaryContainer = Color(0xFFFFE9A8),
            error = danger,
            onError = Color(0xFF601410),
            errorContainer = Color(0xFF8C1D18),
            onErrorContainer = Color(0xFFF9DEDC),
            background = base,
            onBackground = textPrimary,
            surface = surface,
            onSurface = textPrimary,
            surfaceVariant = shadow,
            onSurfaceVariant = textSecondary,
            surfaceTint = accent,
            inverseSurface = Color(0xFFE7E8EC),
            inverseOnSurface = base,
            inversePrimary = Color(0xFF3555C4),
            outline = Color(0xFF8E9099),
            outlineVariant = shadow,
            scrim = Color(0xFF000000),
            surfaceBright = Color(0xFF36383F),
            surfaceDim = base,
            surfaceContainerLowest = Color(0xFF0C0D10),
            surfaceContainerLow = Color(0xFF191A1E),
            surfaceContainer = Color(0xFF1E1F24),
            surfaceContainerHigh = Color(0xFF282A30),
            surfaceContainerHighest = highlight,
            primaryFixed = Color(0xFFD9E2FF),
            onPrimaryFixed = Color(0xFF001A42),
            primaryFixedDim = Color(0xFFA8C4FA),
            onPrimaryFixedVariant = Color(0xFF24437C),
            secondaryFixed = Color(0xFFDAE2F9),
            onSecondaryFixed = Color(0xFF131C2B),
            secondaryFixedDim = Color(0xFFBEC6DC),
            onSecondaryFixedVariant = Color(0xFF3E475A),
            tertiaryFixed = Color(0xFFFFE9A8),
            onTertiaryFixed = Color(0xFF221A00),
            tertiaryFixedDim = Color(0xFFE3C36A),
            onTertiaryFixedVariant = Color(0xFF574400),
        )
    }

/**
 * Applies the Material 3 theme for [mode].
 *
 * [ThemeMode.SYSTEM] resolves against [isSystemInDarkTheme], so the whole app
 * follows an OS light/dark flip live with no restart and no DataStore write.
 *
 * The window background drawable is kept in step with the palette base whenever
 * the resolved appearance changes. Without this, switching theme left the
 * framework window painted with the *previous* appearance's colour behind the
 * (transparent) system bars — the "stale background" flash on rotation or theme
 * switch. The XML `windowBackground` (values / values-night) covers the first
 * frame before composition; this covers every change after it.
 *
 * System-bar icon appearance follows the *resolved* appearance, not the raw
 * mode, so System mode gets correct contrast in both OS states.
 */
@Composable
fun AegisVaultTheme(
    mode: ThemeMode = ThemeMode.default,
    content: @Composable () -> Unit,
) {
    val isSystemDark = isSystemInDarkTheme()
    val palette = mode.palette(isSystemDark)
    val view = LocalView.current
    var appliedBackground by remember { mutableStateOf<Color?>(null) }

    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowCompat.getInsetsController(window, view).apply {
                // Light appearance => dark icons; dark appearance => light icons.
                isAppearanceLightStatusBars = palette.isLight
                isAppearanceLightNavigationBars = palette.isLight
            }
            if (appliedBackground != palette.base) {
                window.setBackgroundDrawable(ColorDrawable(palette.base.toArgb()))
                appliedBackground = palette.base
            }
        }
    }

    CompositionLocalProvider(
        LocalNeumPalette provides palette,
        LocalThemeMode provides mode,
    ) {
        MaterialTheme(
            colorScheme = palette.toColorScheme(),
            typography = AegisTypography,
            shapes = AegisShapes,
            content = content,
        )
    }
}
