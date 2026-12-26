package com.aegisvault.app.ui.screens.applock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockInviteAccumulatorTest {

    @Test
    fun `accumulates sixty seconds of eligible segments`() {
        val timer = AppLockInviteAccumulator()
        timer.beginSegment(0L)
        timer.endSegment(20_000L)
        timer.beginSegment(50_000L)
        assertEquals(40_000L, timer.accumulatedMs(70_000L))
        assertFalse(timer.isDue(70_000L))
        assertTrue(timer.isDue(90_000L)) // 20s banked + 40s open = 60s
    }

    @Test
    fun `ineligible gaps are not counted`() {
        val timer = AppLockInviteAccumulator()
        timer.beginSegment(0L)
        timer.endSegment(10_000L) // banked 10s; paused (e.g. backgrounded)
        assertEquals(10_000L, timer.accumulatedMs(500_000L))
        timer.beginSegment(500_000L)
        assertEquals(10_001L, timer.accumulatedMs(500_001L))
    }

    @Test
    fun `duplicate begins do not restart the segment`() {
        val timer = AppLockInviteAccumulator()
        timer.beginSegment(0L)
        timer.beginSegment(30_000L)
        assertEquals(40_000L, timer.accumulatedMs(40_000L))
    }

    @Test
    fun `clock going backwards never subtracts`() {
        val timer = AppLockInviteAccumulator()
        timer.beginSegment(100_000L)
        timer.endSegment(50_000L)
        assertEquals(0L, timer.accumulatedMs(0L))
    }

    @Test
    fun `reset clears banked time`() {
        val timer = AppLockInviteAccumulator()
        timer.beginSegment(0L)
        timer.endSegment(60_000L)
        assertTrue(timer.isDue(60_000L))
        timer.reset()
        assertFalse(timer.isDue(60_000L))
    }

    @Test
    fun `invite decision requires due time plus fresh flags`() {
        assertTrue(
            appLockInviteDue(
                accumulatedMs = 60_000L,
                inviteShown = false,
                appLockConfigured = false,
                eligible = true,
            ),
        )
        assertFalse(
            appLockInviteDue(60_000L, inviteShown = true, appLockConfigured = false, eligible = true),
        )
        assertFalse(
            appLockInviteDue(60_000L, inviteShown = false, appLockConfigured = true, eligible = true),
        )
        assertFalse(
            appLockInviteDue(60_000L, inviteShown = false, appLockConfigured = false, eligible = false),
        )
        assertFalse(
            appLockInviteDue(59_999L, inviteShown = false, appLockConfigured = false, eligible = true),
        )
    }
}
