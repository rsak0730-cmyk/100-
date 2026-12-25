package com.aegisvault.app.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/**
 * The active palette, exposed through composition so any composable can read it
 * without threading a parameter through every signature.
 *
 * `staticCompositionLocalOf` is correct here (rather than `compositionLocalOf`):
 * the theme changes at most once per user action, so invalidating the whole
 * subtree on change is cheaper than tracking every reader.
 */
val LocalNeumPalette = staticCompositionLocalOf<NeumPalette> { NeonSkyPalette }

/** The active theme mode, needed by the Settings screen to render the selector. */
val LocalThemeMode = staticCompositionLocalOf<ThemeMode> { ThemeMode.default }

/**
 * Palette accessor. Reads as `NeumTheme.colors.accent`, which keeps call sites
 * short while still being a composition read (so recomposition works).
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

private fun NeumPalette.toColorScheme() =
    if (isLight) {
        // `onPrimary`/`onError` are derived, not hardcoded white. On the neon
        // theme white-on-accent is 2.14:1 and white-on-success 1.92:1 — Material
        // components that paint `onPrimary` (dialogs, snackbars, filled buttons)
        // were unreadable. `base` is the page colour every accent was chosen
        // against, so it is always the legible ink on a saturated fill.
        lightColorScheme(
            primary = accent,
            onPrimary = base,
            primaryContainer = accentSoft,
            onPrimaryContainer = accent,
            secondary = accent,
            onSecondary = base,
            tertiary = success,
            background = base,
            onBackground = textPrimary,
            surface = surface,
            onSurface = textPrimary,
            surfaceVariant = highlight,
            onSurfaceVariant = textSecondary,
            outline = shadow,
            outlineVariant = textTertiary,
            error = danger,
            onError = base,
        )
    } else {
        darkColorScheme(
            primary = accent,
            onPrimary = base,
            primaryContainer = accentSoft,
            onPrimaryContainer = accent,
            secondary = accent,
            onSecondary = base,
            tertiary = success,
            background = base,
            onBackground = textPrimary,
            surface = surface,
            onSurface = textPrimary,
            surfaceVariant = highlight,
            onSurfaceVariant = textSecondary,
            outline = shadow,
            outlineVariant = textTertiary,
            error = danger,
            onError = base,
        )
    }

/**
 * Applies the neomorphic theme.
 *
 * The window background is left to [MaterialTheme] and the root Box in
 * `MainActivity`; we only flip the system-bar icon tint so status bar content
 * stays legible on the porcelain theme.
 */
@Composable
fun AegisVaultTheme(
    mode: ThemeMode = ThemeMode.default,
    content: @Composable () -> Unit,
) {
    val palette = mode.palette
    val view = LocalView.current

    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.setDecorFitsSystemWindows(window, false)
            WindowCompat.getInsetsController(window, view).apply {
                // Light theme => dark icons.
                isAppearanceLightStatusBars = palette.isLight
                isAppearanceLightNavigationBars = palette.isLight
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
            content = content,
        )
    }
}
