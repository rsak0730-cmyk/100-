package com.aegisvault.app.core.upload

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * The live-limit semaphore behind both transfer engines: the limit is a
 * provider read per acquire, so raising it admits a parked waiter and
 * lowering it blocks new admissions until in-flight work drains.
 */
class DynamicSemaphoreTest {

    @Test
    fun limitIsEnforced() = runBlocking {
        val semaphore = DynamicSemaphore { 2 }
        val inside = AtomicInteger(0)
        val maxInside = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()

        val jobs = (1..5).map {
            async {
                semaphore.withPermit {
                    val now = inside.incrementAndGet()
                    maxInside.updateAndGet { current -> maxOf(current, now) }
                    gate.await()
                    inside.decrementAndGet()
                }
            }
        }
        // Let the first two in and the rest park.
        withTimeout(2_000) {
            while (inside.get() < 2) {
                kotlinx.coroutines.delay(10)
            }
        }
        assertEquals(2, semaphore.inUseCount)
        gate.complete(Unit)
        jobs.forEach { it.await() }
        assertEquals(2, maxInside.get())
        assertEquals(0, semaphore.inUseCount)
    }

    @Test
    fun raisingLimitAdmitsWaiter() = runBlocking {
        var limit = 1
        val semaphore = DynamicSemaphore { limit }
        semaphore.acquire()

        var admitted = false
        val waiter = async {
            semaphore.acquire()
            admitted = true
        }
        kotlinx.coroutines.delay(150)
        assertFalse(admitted)

        limit = 2
        semaphore.release()
        withTimeout(2_000) { waiter.await() }
        assertTrue(admitted)
        semaphore.release()
        assertEquals(0, semaphore.inUseCount)
    }

    @Test
    fun loweringLimitBlocksUntilDrained() = runBlocking {
        var limit = 2
        val semaphore = DynamicSemaphore { limit }
        semaphore.acquire()
        semaphore.acquire()

        limit = 1
        var admitted = false
        val waiter = async {
            semaphore.acquire()
            admitted = true
        }
        semaphore.release()
        kotlinx.coroutines.delay(150)
        // One still in flight at the new limit of 1: no admission yet.
        assertFalse(admitted)

        semaphore.release()
        withTimeout(2_000) { waiter.await() }
        assertTrue(admitted)
        semaphore.release()
    }
}
