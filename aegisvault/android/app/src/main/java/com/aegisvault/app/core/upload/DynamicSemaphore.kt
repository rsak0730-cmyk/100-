package com.aegisvault.app.core.upload

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A semaphore whose limit is read live from [limitProvider] on every
 * acquire, so a Settings change (transfer concurrency) applies to transfers
 * already queued/running — raising the limit admits waiters immediately,
 * lowering it simply lets in-flight work finish without replacements until
 * the count drops below the new limit.
 *
 * Waiters park on [signals]; every release posts one signal. The channel is
 * buffered so a release racing a waiter's check cannot be lost: the waiter
 * re-checks under the mutex before parking, and a buffered signal makes the
 * park return at once for another check.
 */
class DynamicSemaphore(
    private val limitProvider: () -> Int,
) {
    private val mutex = Mutex()
    private var inUse = 0
    private val signals = Channel<Unit>(Channel.BUFFERED)

    /** Current in-flight count (diagnostics/tests). */
    val inUseCount: Int get() = inUse

    suspend fun acquire() {
        while (true) {
            val acquired = mutex.withLock {
                if (inUse < limitProvider().coerceAtLeast(1)) {
                    inUse++
                    true
                } else {
                    false
                }
            }
            if (acquired) return
            signals.receive()
        }
    }

    suspend fun release() {
        mutex.withLock {
            if (inUse > 0) inUse--
        }
        signals.trySend(Unit)
    }

    suspend fun <T> withPermit(block: suspend () -> T): T {
        acquire()
        try {
            return block()
        } finally {
            release()
        }
    }
}
