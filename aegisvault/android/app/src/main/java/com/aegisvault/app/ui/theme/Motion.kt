package com.aegisvault.app.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween

/**
 * The app's motion language: short, standard tweens and nothing else.
 *
 * The previous system drove presses, arrivals and the bottom-bar indicator with
 * under-damped springs (overshoot, press-scaling, a "liquid" blob). The flat
 * Material 3 redesign removes those decorative effects: components use the
 * framework's built-in state animations (ripple, state-layer colour changes)
 * and this object only supplies quiet duration/easing presets for values that
 * genuinely animate (progress, selection, screen fades).
 *
 * Durations are bounded (≤300 ms) so motion reads as feedback, never as a wait.
 * `liquid()` keeps its name for call-site compatibility but is now a plain tween.
 */
object Motion {

    /** Everyday state change: selection, progress, value swaps. */
    fun <T> standard(): FiniteAnimationSpec<T> =
        tween(durationMillis = 200, easing = eased)

    /** Content arriving on screen: a touch longer, same easing. */
    fun <T> arrival(): FiniteAnimationSpec<T> =
        tween(durationMillis = 250, easing = eased)

    /** Legacy name (formerly the bottom-bar spring); now a plain, calm tween. */
    fun <T> liquid(): FiniteAnimationSpec<T> =
        tween(durationMillis = 300, easing = eased)

    /** Fast-out-slow-in, the Material standard easing. */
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
}
