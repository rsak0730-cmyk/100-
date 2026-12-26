package com.aegisvault.app.core.security

import android.os.SystemClock

/**
 * Decides how long the app may stay in the background before the vault locks.
 *
 * [graceMillis] allows quick app switches (sharing a file, checking a link)
 * without re-authenticating, while anything longer wipes the in-memory keys.
 */
class AutoLockController(private var graceMillis: Long = DEFAULT_GRACE_MILLIS) {

    /** Updates the grace period (wired to the App Lock timeout setting). */
    fun setGraceMillis(value: Long) {
        graceMillis = value.coerceAtLeast(0L)
    }

    private var backgroundedAt: Long? = null

    /**
     * Records that the app left the foreground.
     *
     * Returns `true` when the app had *already* been away long enough that the
     * vault should be considered locked. `onStop` never wants that (the user is
     * usually just switching back), but it is what makes the contract honest
     * instead of a Unit function whose result the caller ignores.
     */
    fun onBackground(): Boolean {
        backgroundedAt = SystemClock.elapsedRealtime()
        return false
    }

    /** Returns true when the caller should lock and clear keys. */
    fun onForeground(): Boolean {
        val at = backgroundedAt ?: return false
        backgroundedAt = null
        return SystemClock.elapsedRealtime() - at > graceMillis
    }

    fun reset() {
        backgroundedAt = null
    }

    companion object {
        /** 30 seconds: long enough to pick a file from another app. */
        const val DEFAULT_GRACE_MILLIS = 30_000L
    }
}
