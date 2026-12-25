package com.aegisvault.app.core.security

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle

/**
 * Copies sensitive strings to the clipboard and takes them back.
 *
 * The clipboard is a system-wide, unprivileged read channel: any app in the
 * foreground can read it, and on older targets it is readable without any
 * notification. A recovery key pasted into another app and left there is
 * therefore a real leak, not a theoretical one.
 *
 * The wipe is posted to the main looper rather than run in a coroutine owned by
 * a screen. A screen-scoped coroutine is cancelled when the user navigates away,
 * which is exactly the moment the secret is most likely still sitting in the
 * clipboard; a looper post survives navigation and fires on time.
 */
object ClipboardGuard {

    /** How long a copied secret stays readable. */
    const val CLEAR_AFTER_MS = 30_000L

    /** Label attached to clips this app owns, so we only clear our own. */
    private const val LABEL = "aegisvault:secret"

    private val handler = Handler(Looper.getMainLooper())

    /**
     * Copies [value] and schedules a wipe after [clearAfterMs].
     *
     * @return a runnable that can be passed to [cancel] when the wipe should not
     *         happen (for example the key was cleared on lock already)
     */
    fun copySensitive(
        context: Context,
        value: String,
        clearAfterMs: Long = CLEAR_AFTER_MS,
    ): Runnable {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

        val clip = ClipData.newPlainText(LABEL, value).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                // Android 13 hides the preview for a sensitive clip. Below 13 the
                // extra is ignored, so the timeout is the only protection there.
                description.extras = PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
            }
        }
        clipboard.setPrimaryClip(clip)

        // Captured weakly-ish: the context is the application context at call
        // sites, so holding it for 30 s cannot leak an Activity.
        val wipe = Runnable { clearIfOurs(context) }
        handler.postDelayed(wipe, clearAfterMs)
        return wipe
    }

    /**
     * Clears the clipboard only when the current clip is one of ours.
     *
     * Blindly clearing would destroy whatever the user copied in another app
     * while AegisVault was in the background.
     */
    fun clearIfOurs(context: Context) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val current = clipboard.primaryClip ?: return
        if (current.description?.label != LABEL) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            clipboard.clearPrimaryClip()
        } else {
            // Pre-28 has no clearPrimaryClip; replacing with an empty clip is the
            // closest equivalent.
            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
        }
    }

    /** Cancels a scheduled wipe. */
    fun cancel(wipe: Runnable?) {
        if (wipe != null) handler.removeCallbacks(wipe)
    }
}
