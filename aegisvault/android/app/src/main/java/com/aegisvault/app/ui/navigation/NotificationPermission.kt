package com.aegisvault.app.ui.navigation

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/**
 * Runtime grant for `POST_NOTIFICATIONS`.
 *
 * The permission has been in the manifest since the music service was added, but
 * a manifest entry is only half of it from Android 13: the media notification is
 * posted by `MediaSessionService` on the caller's behalf, and without the
 * runtime grant the platform silently drops it. Playback keeps working, which is
 * what made this hard to notice — the notification and the lock-screen
 * transport simply never appeared.
 *
 * Requesting straight after unlock (rather than at launch) means the dialog
 * arrives when the user has already committed to using the vault, and it cannot
 * cover the PIN pad.
 */
@Composable
internal fun rememberNotificationPermissionState(): NotificationPermissionState {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* Result is not actionable: the OS will not re-prompt after a denial. */ }
    return remember(context, launcher) {
        NotificationPermissionState(context) { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
    }
}

/** The launch handle plus the "should we even ask" rule. */
internal class NotificationPermissionState(
    private val context: Context,
    private val launchRequest: () -> Unit,
) {
    fun requestIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) return
        launchRequest()
    }
}
