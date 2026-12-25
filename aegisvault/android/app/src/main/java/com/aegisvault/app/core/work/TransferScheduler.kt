package com.aegisvault.app.core.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/**
 * Queues downloads that must survive the app being backgrounded.
 *
 * Downloads are unique by item id, so re-requesting one replaces the pending
 * work instead of queuing a duplicate. That matters because the UI's "download"
 * button is easy to double-tap and the user's mental model is one file, not two.
 *
 * Uploads are not scheduled here. An upload reads from a content URI that may
 * only be readable while the picker's grant is alive, and re-encoding the whole
 * file into a worker would double the disk cost for the largest files. Uploads
 * stay in the Activity's scope, where the URI grant is guaranteed valid.
 */
object TransferScheduler {

    private fun uniqueName(itemId: String) = "vault-download-$itemId"

    /**
     * Enqueues (or replaces) a download for [itemId].
     *
     * @param requiresWifi true when the user restricted large downloads to
     *        unmetered networks; WorkManager then waits rather than failing.
     * @param requiresCharging true when the user restricted transfers to
     *        mains power; WorkManager waits for a charger instead of failing.
     */
    fun enqueueDownload(
        context: Context,
        itemId: String,
        requiresWifi: Boolean = false,
        requiresCharging: Boolean = false,
    ) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(
                if (requiresWifi) NetworkType.UNMETERED else NetworkType.CONNECTED,
            )
            .setRequiresBatteryNotLow(true)
            .setRequiresCharging(requiresCharging)
            .build()

        val request = OneTimeWorkRequestBuilder<TransferWorker>()
            .setInputData(workDataOf(TransferWorker.KEY_ITEM_ID to itemId))
            .setConstraints(constraints)
            // Exponential backoff so a flaky connection is not hammered: 30 s,
            // then 1 min, 2 min, 4 min across the five allowed attempts.
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                TransferWorker.BACKOFF_SECONDS,
                TimeUnit.SECONDS,
            )
            .addTag(TAG_DOWNLOAD)
            .addTag(uniqueName(itemId))
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            uniqueName(itemId),
            // REPLACE: a re-requested download should restart cleanly rather
            // than leave the old attempt racing the new one for the same row.
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    /** Cancels a pending or running download. */
    fun cancelDownload(context: Context, itemId: String) {
        WorkManager.getInstance(context).cancelUniqueWork(uniqueName(itemId))
    }

    /** Cancels everything, used when the vault locks. */
    fun cancelAll(context: Context) {
        WorkManager.getInstance(context).cancelAllWorkByTag(TAG_DOWNLOAD)
    }

    const val TAG_DOWNLOAD = "vault-download"
}
