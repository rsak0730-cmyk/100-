package com.aegisvault.app.ui.screens.applock

/**
 * Accumulates *eligible foreground* time toward the one-time App Lock
 * invitation (60 seconds by default).
 *
 * "Eligible" is decided by the caller (authenticated, vault unlocked, on
 * Home, foreground, not playing media): this class only measures. Segments
 * are bracketed with [beginSegment]/[endSegment] using a monotonic clock
 * (SystemClock.elapsedRealtime in production); time spent ineligible or
 * backgrounded never counts, and banked time survives pauses within the
 * process. Process death resets the accumulator — the persisted
 * invite-shown flag in SecureSettings is what guarantees the invitation
 * truly shows only once.
 */
class AppLockInviteAccumulator(private val requiredMs: Long = REQUIRED_MS) {

    private var bankedMs: Long = 0L
    private var segmentStartMs: Long? = null

    /** Starts an eligible segment; duplicate starts are ignored. */
    fun beginSegment(nowMs: Long) {
        if (segmentStartMs == null) segmentStartMs = nowMs
    }

    /** Banks the open segment, if any. */
    fun endSegment(nowMs: Long) {
        val start = segmentStartMs ?: return
        bankedMs += (nowMs - start).coerceAtLeast(0L)
        segmentStartMs = null
    }

    /** Total eligible time, including the currently open segment. */
    fun accumulatedMs(nowMs: Long): Long {
        val start = segmentStartMs ?: return bankedMs
        return bankedMs + (nowMs - start).coerceAtLeast(0L)
    }

    fun isDue(nowMs: Long): Boolean = accumulatedMs(nowMs) >= requiredMs

    fun reset() {
        bankedMs = 0L
        segmentStartMs = null
    }

    companion object {
        const val REQUIRED_MS = 60_000L
    }
}

/**
 * Pure display decision for the one-time invitation, mirroring the NavHost
 * gate exactly: enough eligible foreground time has accumulated, the
 * invitation has never been shown (persisted), App Lock is not already
 * configured, and the user is currently in an eligible spot (Home,
 * foreground, nothing playing, no dialog already up).
 */
fun appLockInviteDue(
    accumulatedMs: Long,
    inviteShown: Boolean,
    appLockConfigured: Boolean,
    eligible: Boolean,
): Boolean =
    eligible &&
        !inviteShown &&
        !appLockConfigured &&
        accumulatedMs >= AppLockInviteAccumulator.REQUIRED_MS
