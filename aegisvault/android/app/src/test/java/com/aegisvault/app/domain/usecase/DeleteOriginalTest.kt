package com.aegisvault.app.domain.usecase

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The delete-original hand-off.
 *
 * The setting existed and did nothing for several releases because the use case
 * was constructed and never called, so the mapping from its [DeleteOriginalUseCase.Plan]
 * to something the UI can act on is worth pinning: getting `UNSUPPORTED` wrong
 * would mean showing a consent dialog that can never be launched.
 *
 * `Uri` is a stubbed JVM class under `unitTests.isReturnDefaultValues`, so the
 * tests use `Uri.EMPTY` as an opaque token and assert on counts, not contents.
 */
class DeleteOriginalTest {

    @Test
    fun `a direct plan maps to a direct request`() {
        val plan = DeleteOriginalUseCase.Plan(
            mode = DeleteOriginalUseCase.Plan.Mode.DIRECT,
            uris = listOf(Uri.EMPTY),
        )
        val request = DeleteOriginalUseCase.toRequest(plan) as DeleteOriginalRequest.Direct
        assertEquals(1, request.uris.size)
    }

    @Test
    fun `unsupported maps to nothing`() {
        val plan = DeleteOriginalUseCase.Plan(DeleteOriginalUseCase.Plan.Mode.UNSUPPORTED, emptyList())
        assertNull(DeleteOriginalUseCase.toRequest(plan))
    }

    @Test
    fun `a consent plan without a sender maps to nothing`() {
        // Defensive: this state is not reachable through `prepare`, but a null
        // sender must not become a Consent request that throws on launch.
        val plan = DeleteOriginalUseCase.Plan(
            mode = DeleteOriginalUseCase.Plan.Mode.CONSENT,
            uris = listOf(Uri.EMPTY),
            consent = null,
        )
        assertNull(DeleteOriginalUseCase.toRequest(plan))
    }

    @Test
    fun `a direct plan keeps every uri`() {
        // The upload flow passes only files that reached the vault, so the count
        // here is what the user is asked to destroy. Dropping one silently would
        // leave a half-deleted batch.
        val plan = DeleteOriginalUseCase.Plan(
            mode = DeleteOriginalUseCase.Plan.Mode.DIRECT,
            uris = listOf(Uri.EMPTY, Uri.EMPTY, Uri.EMPTY),
        )
        val request = DeleteOriginalUseCase.toRequest(plan) as DeleteOriginalRequest.Direct
        assertEquals(3, request.uris.size)
    }
}
