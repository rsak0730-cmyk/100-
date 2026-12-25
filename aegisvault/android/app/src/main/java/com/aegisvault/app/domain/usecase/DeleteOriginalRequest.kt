package com.aegisvault.app.domain.usecase

import android.content.IntentSender
import android.net.Uri

/**
 * A pending "delete the originals" decision, handed from the ViewModel to the
 * Activity.
 *
 * The ViewModel cannot launch an `IntentSender` (it has no Activity), and the
 * consent dialog must run on the main thread. So the use case's [DeleteOriginalUseCase.Plan]
 * is reduced here to the one thing the UI needs: either a sender to launch, or a
 * list to delete directly on API < 30.
 *
 * The upload flow used to stop at "uploaded" and never touched the original at
 * all, which is why the setting existed and did nothing.
 */
sealed interface DeleteOriginalRequest {
    /** API 30+: the user must confirm in a system dialog. */
    data class Consent(val sender: IntentSender, val uris: List<Uri>) : DeleteOriginalRequest

    /** API 26-29: `MediaStore` will delete these without a prompt. */
    data class Direct(val uris: List<Uri>) : DeleteOriginalRequest
}
