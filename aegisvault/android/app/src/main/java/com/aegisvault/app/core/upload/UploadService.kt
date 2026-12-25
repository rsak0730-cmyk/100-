package com.aegisvault.app.core.upload

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.aegisvault.app.AegisVaultApplication
import com.aegisvault.app.MainActivity
import com.aegisvault.app.R
import com.aegisvault.app.core.download.DownloadStage
import com.aegisvault.app.core.upload.UploadStage
import com.aegisvault.app.core.work.TransferNotifications
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Keeps the process alive while files are being uploaded.
 *
 * Uploads need the vault keys, and those live only in memory (they are never
 * written to disk). A background job that Android could kill and restart would
 * come back without them, so WorkManager is the wrong tool here. A foreground
 * service is the right one: while it runs the process is not reclaimed, the
 * upload coroutines in the app scope keep going with the screen off or the app
 * swiped away from recents, and the user sees an ongoing notification.
 *
 * The service owns no upload logic. It watches [UploadTracker], reflects its
 * progress in the notification, and stops itself shortly after the last upload
 * finishes. [com.aegisvault.app.di.AppContainer] starts it when the first upload
 * is registered.
 *
 * The notification text stays generic ("Securing 2 files") on purpose: it is
 * visible on the lock screen, and file names would defeat an encrypted vault.
 */
class UploadService : Service() {

    private var watcher: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val container = (application as AegisVaultApplication).container
        TransferNotifications.ensureChannel(this)

        // Must be promoted within seconds of startForegroundService(), so do it
        // before anything else. dataSync is the type Android 14+ requires for this
        // kind of work; older versions ignore the argument.
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                build(activeCount = 1, fraction = 0f),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } catch (t: Throwable) {
            // A crash here takes the whole process with it (the service is
            // created inside the app process). Some Android versions/OEMs reject
            // the typed start (e.g. the Android 15 data-sync quota); retry
            // untyped, and if even that fails, stop quietly — uploads continue
            // in-process, they just lose the keep-alive.
            Log.e(TAG, "typed startForeground failed; retrying untyped", t)
            try {
                startForeground(NOTIFICATION_ID, build(activeCount = 1, fraction = 0f))
            } catch (t2: Throwable) {
                Log.e(TAG, "could not start as foreground service; giving up", t2)
                stopSelf()
                return
            }
        }

        watcher = container.appScope.launch {
            // collectLatest: a new transfer arriving during the stop grace period
            // cancels the pending stop instead of racing it. Downloads share
            // this service (they run in the same app scope and die with the
            // process if reclaimed); the notification stays generic either way.
            combine(container.uploadTracker.entries, container.downloadTracker.entries) { uploads, downloads ->
                uploads.filter { it.isActive } to downloads.filter { it.isActive }
            }.collectLatest { (activeUploads, activeDownloads) ->
                val activeCount = activeUploads.size + activeDownloads.size
                if (activeCount == 0) {
                    delay(STOP_GRACE_MS)
                    Log.i(TAG, "transfers finished; stopping foreground service")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    val fractions = activeUploads.map { it.fraction } + activeDownloads.map { it.fraction }
                    val fraction = fractions.average().toFloat()
                    val paused = activeUploads.count { it.stage == UploadStage.PAUSED } +
                        activeDownloads.count { it.stage == DownloadStage.PAUSED }
                    notify(
                        build(
                            activeCount = activeCount,
                            fraction = fraction,
                            pausedCount = paused,
                            downloadingCount = activeDownloads.size,
                        ),
                    )
                }
            }
        }
    }

    // A killed process cannot resume an upload (the keys are gone), so there is
    // nothing to restart.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    override fun onDestroy() {
        watcher?.cancel()
        super.onDestroy()
    }

    private fun notify(notification: Notification) {
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification)
    }

    private fun build(
        activeCount: Int,
        fraction: Float,
        pausedCount: Int = 0,
        downloadingCount: Int = 0,
    ): Notification {
        val percent = (fraction.coerceIn(0f, 1f) * 100).roundToInt()
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val noun = if (activeCount == 1) "file" else "files"
        val text = when {
            pausedCount > 0 && pausedCount == activeCount -> "Paused · $activeCount $noun"
            pausedCount > 0 -> "$pausedCount paused · $activeCount $noun… $percent%"
            downloadingCount == activeCount && activeCount > 0 -> "Downloading $activeCount $noun… $percent%"
            downloadingCount > 0 -> "Transferring $activeCount $noun… $percent%"
            else -> "Securing $activeCount $noun… $percent%"
        }
        return NotificationCompat.Builder(this, TransferNotifications.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("AegisVault")
            .setContentText(text)
            .setProgress(100, percent, false)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .build()
    }

    private companion object {
        const val TAG = "UploadService"
        const val NOTIFICATION_ID = 4102
        const val STOP_GRACE_MS = 2_000L
    }
}
