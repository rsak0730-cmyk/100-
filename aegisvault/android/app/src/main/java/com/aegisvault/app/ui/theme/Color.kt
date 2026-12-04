package com.aegisvault.app.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Neon Glass / Deep Ocean AMOLED palette.
 * Backgrounds are near-black so AMOLED pixels are truly off.
 */
object AegisColors {
    // Backgrounds
    val Abyss = Color(0xFF050811)
    val AbyssElevated = Color(0xFF0A1020)
    val AbyssCard = Color(0xFF0C1426)

    // Neon accents
    val Cyan = Color(0xFF35E6D0)
    val CyanDim = Color(0xFF1FA497)
    val Violet = Color(0xFF8B6CFF)
    val VioletDim = Color(0xFF5B44B8)
    val Magenta = Color(0xFFFF5CC8)

    // Text
    val TextPrimary = Color(0xFFE8F3FF)
    val TextSecondary = Color(0xFF8FA3BF)
    val TextTertiary = Color(0xFF56657E)

    // Semantic
    val Success = Color(0xFF3ADF9A)
    val Warning = Color(0xFFFFC36B)
    val Danger = Color(0xFFFF5F6D)

    // Glass layers
    val GlassFill = Color(0x14A8C6E0)
    val GlassFillStrong = Color(0x22A8C6E0)
    val GlassBorder = Color(0x3335E6D0)
    val GlassBorderViolet = Color(0x338B6CFF)

    /** Category accent colours used by chips, icons and thumbnail placeholders. */
    fun categoryAccent(category: com.aegisvault.app.domain.model.VaultCategory): Color =
        when (category) {
            com.aegisvault.app.domain.model.VaultCategory.PHOTOS -> Cyan
            com.aegisvault.app.domain.model.VaultCategory.VIDEOS -> Violet
            com.aegisvault.app.domain.model.VaultCategory.DOCS -> Color(0xFF6FA8FF)
            com.aegisvault.app.domain.model.VaultCategory.APKS -> Color(0xFF3ADF9A)
            com.aegisvault.app.domain.model.VaultCategory.AUDIO -> Magenta
            com.aegisvault.app.domain.model.VaultCategory.OTHER -> TextSecondary
        }
}
