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
 *    survive the network path. The resumable-upload protocol now covers
 *    restarts that go through a fresh attempt (see UploadFileUseCase).
 *  - A paused transfer occupies an OkHttp dispatcher thread and a
 *    connection from the pool. Pausing everything can starve other
 *    transfers until resumed — acceptable, and visible in the UI.
 *
 * Cancel is distinct from pause: [cancel] wakes the writer with an
 * [IOException], which fails the call promptly instead of leaving a
 * parked thread behind.
 *
 * ## Policy holds (Wi-Fi only / charging only)
 *
 * [allowed] is consulted in [awaitOpen] alongside the pause flag: while it
 * returns false the writer waits in place exactly as if paused. A cheap
 * live provider (Settings booleans + connectivity/battery) is polled every
 * [POLICY_POLL_MS] so a preference flip or a network change takes effect
 * without anyone calling [resume].
 *
 * ## Bandwidth
 *
 * [acquireBandwidth] hands each written chunk to the optional [RateLimiter]
 * (the per-transfer speed cap). It is separate from [awaitOpen] because the
 * sleep happens *outside* the gate lock — a throttled writer must still
 * respond to pause/cancel immediately, not after its slice arrives.
 *
 * @param allowed live policy check; true means bytes may flow.
 * @param rateLimiter optional per-transfer bandwidth ceiling.
 */
class TransferGate(
    private val allowed: () -> Boolean = { true },
    private val rateLimiter: RateLimiter? = null,
) {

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
     * Blocks while paused or policy-blocked; returns immediately when open.
     * Throws [IOException] when cancelled (or the thread is interrupted),
     * which fails the in-flight request body write.
     */
    fun awaitOpen() {
        synchronized(lock) {
            while (!cancelled && (paused || !allowed())) {
                try {
                    lock.wait(POLICY_POLL_MS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("Transfer interrupted", e)
                }
            }
            if (cancelled) throw IOException("Transfer cancelled")
        }
    }

    /** Applies the bandwidth ceiling to [bytes] just written. No-op when unlimited. */
    fun acquireBandwidth(bytes: Long) {
        rateLimiter?.acquire(bytes)
    }

    companion object {
        /** How often a policy-blocked (or paused) writer re-checks [allowed]. */
        const val POLICY_POLL_MS = 200L
    }
}
