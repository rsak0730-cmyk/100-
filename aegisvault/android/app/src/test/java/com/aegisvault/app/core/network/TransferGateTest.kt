package com.aegisvault.app.core.network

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
}
