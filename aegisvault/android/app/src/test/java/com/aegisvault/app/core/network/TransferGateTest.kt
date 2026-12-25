package com.aegisvault.app.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * The upload pause gate: writers block on it between chunks (OkHttp threads
 * cannot suspend), resume releases them in place, and cancel fails the write
 * instead of leaving a parked thread. These pin the blocking contract the
 * encrypting request body relies on.
 */
class TransferGateTest {

    @Test
    fun openGateReturnsImmediately() {
        TransferGate().awaitOpen()
    }

    @Test
    fun pausedGateBlocksUntilResumed() {
        val gate = TransferGate()
        gate.pause()
        val returned = CountDownLatch(1)
        val waiter = thread {
            gate.awaitOpen()
            returned.countDown()
        }

        assertFalse("waiter must stay parked while paused", returned.await(200, TimeUnit.MILLISECONDS))
        gate.resume()
        assertTrue(returned.await(5, TimeUnit.SECONDS))
        waiter.join(5000)
        assertFalse(waiter.isAlive)
    }

    @Test
    fun cancelReleasesWaiterWithIOException() {
        val gate = TransferGate()
        gate.pause()
        val failure = AtomicReference<Throwable?>()
        val waiter = thread {
            try {
                gate.awaitOpen()
            } catch (e: Throwable) {
                failure.set(e)
            }
        }
        // Even if the waiter has not parked yet, cancel() sets the flag it
        // will observe — the outcome is the same either way.
        Thread.sleep(150)
        gate.cancel()
        waiter.join(5000)

        assertFalse(waiter.isAlive)
        assertTrue(failure.get() is IOException)
    }

    @Test
    fun awaitOpenAfterCancelThrowsEvenIfResumed() {
        val gate = TransferGate()
        gate.cancel()
        gate.resume()
        assertThrows(IOException::class.java) { gate.awaitOpen() }
    }

    @Test
    fun pauseAfterCancelDoesNotRepause() {
        val gate = TransferGate()
        gate.cancel()
        gate.pause()
        assertFalse(gate.isPaused)
        assertTrue(gate.isCancelled)
    }

    @Test
    fun policyBlockHoldsWriterUntilAllowed() {
        // Wi-Fi-only / charging-only settings ride on this same latch: while
        // the provider says no, awaitOpen waits even though nobody paused.
        val allowed = java.util.concurrent.atomic.AtomicBoolean(false)
        val gate = TransferGate(allowed = { allowed.get() })
        val entered = CountDownLatch(1)
        val error = AtomicReference<Throwable?>(null)
        val writer = thread {
            entered.countDown()
            runCatching { gate.awaitOpen() }.exceptionOrNull()?.let { error.set(it) }
        }
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        Thread.sleep(150)
        assertTrue("writer must stay held while policy blocks", writer.isAlive)

        allowed.set(true)
        writer.join(2_000)
        assertFalse(writer.isAlive)
        assertTrue(error.get() == null)
    }

    @Test
    fun cancelReleasesPolicyBlockedWriter() {
        val gate = TransferGate(allowed = { false })
        val error = AtomicReference<Throwable?>(null)
        val writer = thread {
            runCatching { gate.awaitOpen() }.exceptionOrNull()?.let { error.set(it) }
        }
        Thread.sleep(150)
        gate.cancel()
        writer.join(2_000)
        assertFalse(writer.isAlive)
        assertTrue(error.get() is IOException)
    }

    @Test
    fun bandwidthAcquireDelegatesToLimiter() {
        val sleeps = mutableListOf<Long>()
        var now = 0L
        val limiter = RateLimiter(
            rateProvider = { 1_000L },
            clockNanos = { now },
            sleeper = { sleeps += it },
        )
        val gate = TransferGate(rateLimiter = limiter)
        gate.acquireBandwidth(1_000) // first second is free
        assertTrue(sleeps.isEmpty())
        gate.acquireBandwidth(1_000) // second second must wait 1000 ms at the same instant
        assertEquals(listOf(1_000L), sleeps)
        now = 2_000_000_000L
        gate.acquireBandwidth(1_000) // reservation drained: free again
        assertEquals(listOf(1_000L), sleeps)
    }
}
