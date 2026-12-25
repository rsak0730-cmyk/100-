package com.aegisvault.app.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The per-transfer bandwidth ceiling: reservation arithmetic (first chunk
 * free, later chunks wait for their slice), live rate changes, and the
 * unlimited fast path. Fake clock + recording sleeper — no real time passes.
 */
class RateLimiterTest {

    private class Harness(rate: () -> Long) {
        var nowNanos = 0L
        val sleeps = mutableListOf<Long>()
        val limiter = RateLimiter(
            rateProvider = rate,
            clockNanos = { nowNanos },
            sleeper = { sleeps += it },
        )
    }

    @Test
    fun unlimitedNeverSleeps() {
        val h = Harness { 0L }
        repeat(100) { h.limiter.acquire(64 * 1024) }
        assertTrue(h.sleeps.isEmpty())
    }

    @Test
    fun negativeRateIsUnlimited() {
        val h = Harness { -1L }
        h.limiter.acquire(1_000_000)
        assertTrue(h.sleeps.isEmpty())
    }

    @Test
    fun firstChunkFreeSubsequentChunksWaitForTheirSlice() {
        val h = Harness { 1_000L } // 1000 bytes/second
        h.limiter.acquire(1_000)
        assertTrue("first chunk at t=0 has no wait", h.sleeps.isEmpty())
        h.limiter.acquire(1_000)
        assertEquals(listOf(1_000L), h.sleeps)
        h.limiter.acquire(500)
        // Two seconds are already reserved; this chunk queues behind them.
        assertEquals(listOf(1_000L, 2_000L), h.sleeps)
    }

    @Test
    fun advancingClockReleasesReservations() {
        val h = Harness { 1_000L }
        h.limiter.acquire(1_000)
        h.limiter.acquire(1_000) // reserves until t=2s
        h.nowNanos = 2_000_000_000L
        h.limiter.acquire(1_000) // drained: free
        assertEquals(listOf(1_000L), h.sleeps)
    }

    @Test
    fun partialAdvanceWaitsOnlyTheRemainder() {
        val h = Harness { 1_000L }
        h.limiter.acquire(1_000)
        h.limiter.acquire(1_000) // sleeps 1000ms from t=0
        h.nowNanos = 1_500_000_000L // 1.5s in: 0.5s of reservation remains
        h.limiter.acquire(1_000)
        assertEquals(listOf(1_000L, 500L), h.sleeps)
    }

    @Test
    fun rateChangeAppliesToNextChunk() {
        var rate = 0L
        val h = Harness { rate }
        h.limiter.acquire(1_000)
        assertTrue(h.sleeps.isEmpty())
        rate = 1_000L // user tightens the cap mid-transfer
        h.limiter.acquire(1_000)
        assertTrue(h.sleeps.isEmpty()) // first reserved second is still free
        h.limiter.acquire(1_000)
        assertEquals(listOf(1_000L), h.sleeps)
    }

    @Test
    fun zeroByteChunkNeverSleeps() {
        val h = Harness { 1_000L }
        h.limiter.acquire(0)
        h.limiter.acquire(1_000)
        assertTrue(h.sleeps.isEmpty())
    }
}
