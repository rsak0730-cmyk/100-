package com.aegisvault.app.core.network

/**
 * Per-transfer bandwidth ceiling (the Settings "speed limit").
 *
 * Reservation-based: every chunk *reserves* its slice of the timeline when it
 * is handed over, then sleeps only for the wait that reservation implies.
 * Reserving under a lock (instead of sleeping under it) means concurrent
 * callers queue in reservation order without blocking pause/cancel handling
 * on the gate that owns this limiter.
 *
 * The rate is a provider, not a value: reading it per chunk is what lets a
 * Settings change apply to transfers already running, instead of only to the
 * next process. A rate of 0 (or less) means unlimited and never sleeps.
 *
 * Clock and sleeper are injectable so the arithmetic is JVM-testable without
 * real time passing.
 */
class RateLimiter(
    private val rateProvider: () -> Long,
    private val clockNanos: () -> Long = System::nanoTime,
    private val sleeper: (millis: Long) -> Unit = { millis -> Thread.sleep(millis) },
) {
    private var nextFreeNanos: Long = 0L

    /**
     * Reserves [bytes] and returns how many milliseconds the caller should
     * sleep before sending them; advances the reservation. Callers normally
     * use [acquire], which sleeps for them — this stays public so tests can
     * assert the arithmetic without real sleeps.
     */
    @Synchronized
    fun scheduledDelayMs(bytes: Long): Long {
        val rate = rateProvider()
        if (rate <= 0L || bytes <= 0L) return 0L
        val now = clockNanos()
        val earliest = maxOf(now, nextFreeNanos)
        val durationNanos = (bytes * 1_000_000_000L) / rate
        nextFreeNanos = earliest + durationNanos
        return ((earliest - now) / 1_000_000L).coerceAtLeast(0L)
    }

    /** Reserves [bytes] and sleeps until their slot arrives. Never blocks when unlimited. */
    fun acquire(bytes: Long) {
        val delayMs = scheduledDelayMs(bytes)
        if (delayMs <= 0L) return
        try {
            sleeper(delayMs)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}
