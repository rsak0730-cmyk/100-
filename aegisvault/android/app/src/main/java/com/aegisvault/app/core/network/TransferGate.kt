package com.aegisvault.app.core.network

import java.io.IOException

/**
 * Blocking pause/cancel latch for one in-flight transfer.
 *
 * ## Why blocking
 *
 * Uploads stream through [EncryptingRequestBody.writeTo] on an OkHttp
 * dispatcher thread — plain blocking IO with no coroutine to suspend. A
 * non-blocking `suspend` gate therefore cannot be used here: pausing means
 * the writer thread waits, holding the connection, until resumed. That is
 * also what makes pause *resumable* rather than cancel-and-restart: the
 * request, the socket and the CTR keystream are exactly where they were.
 *
 * ## Honest limits
 *
 *  - The client sets no call timeout, but intermediaries (the bridge host,
 *    proxies) may drop an idle connection during a long pause. The write
 *    then fails, the upload reports FAILED, and Retry restarts the file.
 *    Short pauses (tab away, minutes) work; multi-hour pauses may not
 *    survive the network path. There is no server-side resumable-upload
 *    protocol to do better with today.
 *  - A paused transfer occupies an OkHttp dispatcher thread and a
 *    connection from the pool. Pausing everything can starve other
 *    transfers until resumed — acceptable, and visible in the UI.
 *
 * Cancel is distinct from pause: [cancel] wakes the writer with an
 * [IOException], which fails the call promptly instead of leaving a
 * parked thread behind.
 */
class TransferGate {

    private val lock = Object()
    private var paused = false
    private var cancelled = false

    val isPaused: Boolean
        get() = synchronized(lock) { paused && !cancelled }

    val isCancelled: Boolean
        get() = synchronized(lock) { cancelled }

    fun pause() {
        synchronized(lock) {
            if (!cancelled) paused = true
        }
    }

    fun resume() {
        synchronized(lock) {
            paused = false
            lock.notifyAll()
        }
    }

    fun cancel() {
        synchronized(lock) {
            cancelled = true
            lock.notifyAll()
        }
    }

    /**
     * Blocks while paused; returns immediately when open. Throws
     * [IOException] when cancelled (or the thread is interrupted), which
     * fails the in-flight request body write.
     */
    fun awaitOpen() {
        synchronized(lock) {
            while (!cancelled && paused) {
                try {
                    lock.wait()
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("Transfer interrupted", e)
                }
            }
            if (cancelled) throw IOException("Transfer cancelled")
        }
    }
}
