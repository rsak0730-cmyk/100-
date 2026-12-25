package com.aegisvault.app.ui.theme

import androidx.compose.animation.core.SpringSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The motion language's invariants.
 *
 * ## Why these are assertions rather than comments
 *
 * The user asked for animation that "feels like 120 fps, supported up to 165". The
 * honest mechanism is that every animation is a *spring*: Compose samples at the
 * display's vsync, so a 165 Hz panel gets finer sampling for free, while the motion
 * itself is defined by physical constants and is therefore identical everywhere.
 *
 * A `tween` breaks that: it is specified in milliseconds, so the same 110 ms press
 * shows 7 frames at 60 Hz and 18 at 165 Hz and looks different per device. The first
 * assertion below is the guard — if the house spec ever becomes a duration, the feel
 * silently degrades per device and nothing else would notice.
 */
class MotionSpecTest {

    @Test
    fun `the house spec is a spring, not a duration`() {
        assertTrue(
            "Motion.standard() must be a SpringSpec — a tween's duration is measured in " +
                "milliseconds, so the animation would differ between refresh rates",
            Motion.standard<Float>() is SpringSpec<Float>,
        )
        assertTrue(Motion.arrival<Float>() is SpringSpec<Float>)
        assertTrue(Motion.liquid<Float>() is SpringSpec<Float>)
    }

    @Test
    fun `the liquid spec is under-damped so it deforms`() {
        val liquid = Motion.liquid<Float>() as SpringSpec<Float>
        val standard = Motion.standard<Float>() as SpringSpec<Float>
        // Damping is a public field on SpringSpec; a liquid indicator has to overshoot,
        // and a button press must not.
        assertTrue(
            "liquid dampingRatio ${liquid.dampingRatio} should be below standard " +
                "${standard.dampingRatio} so the pill overshoots",
            liquid.dampingRatio < standard.dampingRatio,
        )
    }

    @Test
    fun `the liquid spec is softer than the press spec`() {
        val liquid = Motion.liquid<Float>() as SpringSpec<Float>
        val standard = Motion.standard<Float>() as SpringSpec<Float>
        assertTrue(
            "liquid stiffness ${liquid.stiffness} should be below standard " +
                "${standard.stiffness} so travel takes longer than a press",
            liquid.stiffness < standard.stiffness,
        )
    }

    @Test
    fun `press scale is subtle but visible`() {
        // Below ~0.99 the press is imperceptible; below ~0.94 it reads as a broken
        // layout rather than a push.
        assertTrue(Motion.PRESS_SCALE in 0.94f..0.99f)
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
