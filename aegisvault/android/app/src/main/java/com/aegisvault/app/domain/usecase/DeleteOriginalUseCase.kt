package com.aegisvault.app.domain.usecase

import android.app.Activity
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.util.concurrent.atomic.AtomicReference

/**
 * Deletes the *original* local file after a successful upload.
 *
 * On API 30+ deleting media that this app did not create requires a user
 * consent dialog, so [prepare] returns the `IntentSender` the Activity must
 * launch. On API 26-29 `MediaStore` deletion works with the legacy storage
 * permission; when it does not, the user is asked instead of failing silently.
 */
class DeleteOriginalUseCase(private val context: Context) {

    data class Plan(
        val mode: Mode,
        val uris: List<Uri>,
        val consent: IntentSender? = null,
    ) {
        enum class Mode { DIRECT, CONSENT, UNSUPPORTED }
    }

    /** Call on a background thread; MediaStore access can be slow. */
    fun prepare(uris: List<Uri>): Plan {
        if (uris.isEmpty()) return Plan(Plan.Mode.UNSUPPORTED, emptyList())
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Plan(Plan.Mode.DIRECT, uris)
        }
        return try {
            val request = MediaStore.createDeleteRequest(context.contentResolver, uris)
            Plan(Plan.Mode.CONSENT, uris, request.intentSender)
        } catch (security: SecurityException) {
            Plan(Plan.Mode.UNSUPPORTED, uris)
        } catch (unsupported: UnsupportedOperationException) {
            Plan(Plan.Mode.UNSUPPORTED, uris)
        }
    }

    /** API < 30 path: delete each URI directly. */
    fun deleteDirect(uris: List<Uri>): Int {
        var deleted = 0
        for (uri in uris) {
            val removed = runCatching { context.contentResolver.delete(uri, null, null) }.getOrNull()
            if (removed != null && removed > 0) deleted += 1
        }
        return deleted
    }

    companion object {
        const val DELETE_REQUEST_CODE = 4711

        /** Keeps the URIs that a consent result should clean up. */
        val pendingDeletion = AtomicReference<List<Uri>>(emptyList())

        fun launchConsent(activity: Activity, plan: Plan): Boolean {
            val sender = plan.consent ?: return false
            pendingDeletion.set(plan.uris)
            activity.startIntentSenderForResult(sender, DELETE_REQUEST_CODE, null, 0, 0, 0)
            return true
        }

        /**
         * Reduces a [Plan] to the request the UI can actually act on.
         *
         * `UNSUPPORTED` maps to null: a plan with no sender and no delete path is
         * nothing to show the user, and pretending otherwise would produce a
         * consent dialog that cannot appear.
         */
        fun toRequest(plan: Plan): DeleteOriginalRequest? = when (plan.mode) {
            Plan.Mode.CONSENT -> plan.consent?.let { DeleteOriginalRequest.Consent(it, plan.uris) }
            Plan.Mode.DIRECT -> DeleteOriginalRequest.Direct(plan.uris)
            Plan.Mode.UNSUPPORTED -> null
        }
    }
}
