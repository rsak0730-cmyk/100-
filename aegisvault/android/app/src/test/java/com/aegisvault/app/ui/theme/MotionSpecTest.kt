package com.aegisvault.app.ui.theme

import androidx.compose.animation.core.TweenSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The motion language's invariants after the flat redesign.
 *
 * The previous system deliberately used springs (and asserted that a tween
 * would feel different per device). The redesign removed the effects those
 * springs existed for — press scaling, the liquid bottom-bar blob — in favour
 * of standard Material state animations, leaving only quiet value tweens here.
 * These assertions pin the new contract instead: every preset is a short tween
 * (≤300 ms) so motion reads as feedback, never as a wait, and the list stagger
 * stays capped.
 */
class MotionSpecTest {

    private fun durationOf(spec: Any): Int {
        assertTrue("expected a TweenSpec but was $spec", spec is TweenSpec<*>)
        return (spec as TweenSpec<*>).durationMillis
    }

    @Test
    fun `house specs are short tweens`() {
        assertEquals(200, durationOf(Motion.standard<Float>()))
        assertEquals(250, durationOf(Motion.arrival<Float>()))
        assertEquals(300, durationOf(Motion.liquid<Float>()))
        assertEquals(260, durationOf(Motion.screenIn))
        assertEquals(180, durationOf(Motion.quickFade))
    }

    @Test
    fun `no preset exceeds the motion budget`() {
        val durations = listOf(
            durationOf(Motion.standard<Float>()),
            durationOf(Motion.arrival<Float>()),
            durationOf(Motion.liquid<Float>()),
            durationOf(Motion.screenIn),
            durationOf(Motion.screenOut),
            durationOf(Motion.quickFade),
        )
        assertTrue("durations $durations exceed 300ms", durations.all { it <= 300 })
    }

    @Test
    fun `stagger is capped so long lists do not take seconds to arrive`() {
        assertEquals(0, Motion.stagger(0))
        assertEquals(28 * 3, Motion.stagger(3))
        // Beyond the cap every item arrives together rather than queueing forever.
        assertEquals(240, Motion.stagger(100))
        assertTrue(Motion.stagger(9) <= 240)
    }
}
