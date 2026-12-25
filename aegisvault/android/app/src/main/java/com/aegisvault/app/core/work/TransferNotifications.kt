package com.aegisvault.app.core.work

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.aegisvault.app.MainActivity
import com.aegisvault.app.R
import kotlin.math.roundToInt

/**
 * The ongoing notification for a foreground transfer.
 *
 * The notification body is deliberately generic. It is visible on the lock
 * screen to anyone holding the phone, and "Downloading holiday-video.mp4" would
 * defeat the point of an encrypted vault. Progress is the only detail shown.
 */
object TransferNotifications {

    const val CHANNEL_ID = "aegisvault_transfers"
    const val NOTIFICATION_ID = 4101

    /** Creates the channel once; safe to call repeatedly. */
    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            "Transfers",
            // LOW: an ongoing progress bar should never buzz or peek. The user
            // asked for this download; a heads-up alert on every one is noise.
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Encrypted uploads and downloads in progress"
            setShowBadge(false)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
    }

    /**
     * Builds the progress notification.
     *
     * @param progress 0..1
     */
    fun progress(context: Context, progress: Float): Notification {
        ensureChannel(context)
        val percent = (progress.coerceIn(0f, 1f) * 100).roundToInt()

        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("AegisVault")
            .setContentText("Securing your files… $percent%")
            .setProgress(100, percent, false)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            // Keeping the notification out of the shade's expanded preview
            // avoids exposing anything beyond the generic string above.
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()
    }
}
