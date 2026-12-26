package com.aegisvault.app.ui.theme

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.aegisvault.app.R

/**
 * TELEVAULT identity tokens for the welcome / onboarding / authentication
 * experience: deep-navy + AMOLED-black surfaces, electric blue and cyan
 * accents, Space Grotesk display type over a Manrope text face.
 *
 * These tokens are scoped to the entry experience (intro + auth screens).
 * The rest of the app keeps [AegisTypography] / the Neum palette untouched,
 * so restyling the front door cannot regress the vault UI. The auth/intro
 * surfaces are always dark (like banking apps): the generated artwork is
 * rendered on this navy, and every text token clears WCAG AA on it —
 * measured ratios on [TeleVaultColors.bg]: textPrimary ≈ 18:1,
 * textSecondary ≈ 10:1, textMuted ≈ 6.7:1, cyan ≈ 12.6:1, electricBlue
 * ≈ 5:1; white on either primary-gradient stop ≥ 4.7:1.
 *
 * Fonts are SIL Open Font License 1.1 (see `aegisvault/android/FONTS_AND_ARTWORK.md`
 * and the license texts shipped in `assets/fonts/`): static weights instanced
 * from the google/fonts variable originals.
 */
object TeleVaultColors {

    /** Page background: near-black navy, matches the artwork corners. */
    val bg: Color = Color(0xFF04070F)

    /** Raised surface for panels/cards (always used with an alpha at call sites). */
    val bgElevated: Color = Color(0xFF0A1526)

    val electricBlue: Color = Color(0xFF2E7CF6)
    val cyan: Color = Color(0xFF38E1FF)
    val cyanDeep: Color = Color(0xFF22D3EE)

    val textPrimary: Color = Color(0xFFF4F8FF)
    val textSecondary: Color = Color(0xFFA9BEDD)
    val textMuted: Color = Color(0xFF8098BC)

    /** Error ink on the navy ground (never paired with white text on red). */
    val error: Color = Color(0xFFFF9D94)
    val success: Color = Color(0xFF4ADE80)

    /**
     * Primary-action gradient. Both stops are deep enough that white bold
     * button text clears 4.5:1 on them, while still reading electric.
     */
    fun primaryGradient(): Brush = Brush.horizontalGradient(
        colors = listOf(Color(0xFF1B6AE0), Color(0xFF077BA6)),
        startX = 0f,
        endX = Float.POSITIVE_INFINITY,
    )

    /** Hairline gradient border for glass panels. */
    fun borderGradient(): Brush = Brush.horizontalGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.34f),
            cyan.copy(alpha = 0.32f),
            electricBlue.copy(alpha = 0.28f),
        ),
    )
}

/** Display face: Space Grotesk (Medium/Bold statics). */
val TeleVaultDisplayFamily: FontFamily = FontFamily(
    androidx.compose.ui.text.font.Font(R.font.space_grotesk_medium, FontWeight.Medium),
    androidx.compose.ui.text.font.Font(R.font.space_grotesk_bold, FontWeight.Bold),
)

/** Text face: Manrope (Regular → ExtraBold statics). */
val TeleVaultBodyFamily: FontFamily = FontFamily(
    androidx.compose.ui.text.font.Font(R.font.manrope_regular, FontWeight.Normal),
    androidx.compose.ui.text.font.Font(R.font.manrope_medium, FontWeight.Medium),
    androidx.compose.ui.text.font.Font(R.font.manrope_semibold, FontWeight.SemiBold),
    androidx.compose.ui.text.font.Font(R.font.manrope_bold, FontWeight.Bold),
    androidx.compose.ui.text.font.Font(R.font.manrope_extrabold, FontWeight.ExtraBold),
)

/**
 * Editorial type scale for the entry experience. Styles carry family, weight,
 * size, leading and tracking only — colour is applied at the call site from
 * [TeleVaultColors] so light-surface variants stay possible later.
 */
object TeleVaultType {

    /** Small uppercase eyebrow label (text supplied pre-uppercased). */
    val eyebrow = TextStyle(
        fontFamily = TeleVaultBodyFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 2.2.sp,
    )

    /** Welcome headline. */
    val display = TextStyle(
        fontFamily = TeleVaultDisplayFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 38.sp,
        lineHeight = 44.sp,
        letterSpacing = (-0.4).sp,
    )

    /** Onboarding page headlines. */
    val headline = TextStyle(
        fontFamily = TeleVaultDisplayFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 29.sp,
        lineHeight = 35.sp,
        letterSpacing = (-0.3).sp,
    )

    /** Auth screen titles ("Welcome to your private space"). */
    val screenTitle = TextStyle(
        fontFamily = TeleVaultDisplayFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 25.sp,
        lineHeight = 31.sp,
        letterSpacing = (-0.2).sp,
    )

    val title = TextStyle(
        fontFamily = TeleVaultBodyFamily,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
    )

    val body = TextStyle(
        fontFamily = TeleVaultBodyFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.1.sp,
    )

    val bodyMedium = TextStyle(
        fontFamily = TeleVaultBodyFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    )

    val caption = TextStyle(
        fontFamily = TeleVaultBodyFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.5.sp,
        lineHeight = 17.sp,
        letterSpacing = 0.2.sp,
    )

    val button = TextStyle(
        fontFamily = TeleVaultBodyFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 16.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.2.sp,
    )

    val link = TextStyle(
        fontFamily = TeleVaultBodyFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 14.sp,
        lineHeight = 18.sp,
    )
}
