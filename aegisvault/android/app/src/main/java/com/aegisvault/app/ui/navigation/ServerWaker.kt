package com.aegisvault.app.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * Keeps a sleeping Render instance awake while the user is working.
 *
 * The free tier spins down after ~15 minutes idle, and `GET /ping` is the only
 * endpoint that answers before the database and Telegram are connected. Two
 * moments matter:
 *
 *  1. **The lock screen.** The user types a PIN or raises a finger for biometrics
 *     — a few seconds during which a cold start can happen for free. Pinging on
 *     lock screen entry means the vault is usually warm by the time the PIN is
 *     accepted, and the first `GET /items` does not pay 30 s of cold start.
 *
 *  2. **An active session.** A long upload, download or listening session can
 *     outlive the idle timer. A four-minute ping during activity keeps the
 *     instance up without the user noticing the backend at all.
 *
 * The interval is deliberately under half of Render's idle timeout, so a single
 * missed ping cannot let the service sleep mid-transfer.
 */
object ServerWaker {
    /** Render's free tier sleeps after ~15 min idle; 4 min leaves margin. */
    const val HEARTBEAT_INTERVAL_MS = 4 * 60 * 1000L

    /** A lock-screen wake is a one-shot, not a poll. */
    const val LOCK_WAKE_DELAY_MS = 0L
}

/**
 * Pings once when the lock screen appears.
 *
 * Unauthenticated and fire-and-forget: `/ping` needs no token, and a failure
 * must never surface as an error on the lock screen — the user cannot do
 * anything about an unreachable server before unlocking anyway.
 *
 * @param ping suspending ping; failures are swallowed by the caller
 * @param enabled false once the vault is open, so this fires only while locked
 */
@Composable
internal fun WakeOnLockScreen(
    enabled: Boolean,
    ping: suspend () -> Unit,
) {
    LaunchedEffect(enabled) {
        if (!enabled) return@LaunchedEffect
        delay(ServerWaker.LOCK_WAKE_DELAY_MS)
        runCatching { ping() }
    }
}

/**
 * Pings every [intervalMs] while `active` is true.
 *
 * `active` is driven by whether anything is actually in flight — an upload, a
 * download, or playback — rather than by the app being in the foreground. An
 * idle vault on screen does not need the backend, and pinging anyway would keep
 * a free instance awake all day for nothing.
 *
 * Implemented as a loop inside one `LaunchedEffect` keyed on `active`: flipping
 * the flag cancels the previous loop and starts a fresh one, so the first ping
 * after activity begins is immediate rather than up to four minutes late.
 */
@Composable
internal fun KeepServerAwake(
    active: Boolean,
    intervalMs: Long = ServerWaker.HEARTBEAT_INTERVAL_MS,
    ping: suspend () -> Unit,
) {
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        while (isActive) {
            runCatching { ping() }
            delay(intervalMs)
        }
    }
}
