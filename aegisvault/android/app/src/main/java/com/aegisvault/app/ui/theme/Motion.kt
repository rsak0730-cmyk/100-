package com.aegisvault.app.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.ui.unit.Dp

/**
 * The app's motion language.
 *
 * ## One system, not per-screen guesses
 *
 * Every animation in the app draws from this file so that a button press, a card
 * arrival and a screen transition all share a feel. The prior code used `tween(110)`
 * in one place, `spring()` defaults in another and nothing anywhere else, which is
 * why motion read as inconsistent rather than designed.
 *
 * ## Frame rate
 *
 * Compose drives animation from the display's vsync, so on a 90, 120 or 165 Hz panel
 * these springs are integrated at that rate automatically — there is no frame budget
 * to configure and no rAF loop to hand-roll. What *would* break the look is a
 * duration-based tween: a 110 ms tween at 165 Hz shows 18 frames, at 60 Hz only 7, so
 * the same animation visibly differs between devices. Springs are specified by
 * physical constants (stiffness, damping) and integrate against elapsed time, which
 * makes the *motion* identical while the *sampling* gets finer as the panel improves.
 * That is the property the brief asked for, and it is a consequence of using springs
 * rather than a setting that claims "support" for high refresh rates.
 *
 * The one thing that can still stutter is drawing too much per frame. The backdrop
 * blur and the metaball field are both bounded for that reason.
 */
object Motion {

    /**
     * The house spring: quick, barely overshoots, settles without a wobble.
     *
     * Damping ratio ~0.85. Anything under 0.6 reads as bouncy and cheap on a button
     * press; anything over 0.95 loses the sense of momentum entirely.
     */
    val <T> standard: FiniteAnimationSpec<T>
        get() = spring(
            dampingRatio = 0.85f,
            stiffness = 900f,
        )

    /** For things that arrive: slightly softer, more travel, a hint of settle. */
    val <T> arrival: FiniteAnimationSpec<T>
        get() = spring(
            dampingRatio = 0.78f,
            stiffness = 420f,
        )

    /** For the liquid pill: elastic enough to deform, not enough to look broken. */
    val <T> liquid: FiniteAnimationSpec<T>
        get() = spring(
            dampingRatio = 0.62f,
            stiffness = 260f,
        )

    /** Press feedback. Deliberately short — a long press-down feels unresponsive. */
    const val PRESS_SCALE = 0.972f
    const val PRESS_DP = 1.5.dp

    /** Hover/lift for interactive cards. */
    const val LIFT_SCALE = 1.012f

    /**
     * Fast-out-slow-in. Used only where a spring would fight a gesture it is
     * tracking, i.e. a drag that must follow a finger exactly.
     */
    val eased: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** Screen transitions. Long enough to read as travel, short enough not to wait. */
    val screenIn = tween<Float>(durationMillis = 260, easing = eased)
    val screenOut = tween<Float>(durationMillis = 200, easing = eased)

    /** A short fade for content that replaces itself, e.g. a value changing. */
    val quickFade = tween<Float>(durationMillis = 180, easing = eased)

    /**
     * Stagger offset for lists. Small: the point is a wave, not a wait. Capped so a
     * 40-item list does not take 1.2 s to finish arriving.
     */
    fun stagger(index: Int, stepMs: Int = 28, maxMs: Int = 240): Int =
        (index * stepMs).coerceAtMost(maxMs)

    /** Named springs kept for readability at the call site. */
    val springDefault = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = 900f,
    )
}
