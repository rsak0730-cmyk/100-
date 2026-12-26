package com.aegisvault.app.core.upload

import com.aegisvault.app.core.network.ApiResult
import com.aegisvault.app.core.network.TransferGate
import com.aegisvault.app.domain.model.UploadReceipt
import com.aegisvault.app.domain.usecase.UploadFileUseCase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Phase 3 engine: bounded adaptive concurrency, pause/resume through the
 * real [TransferGate], cancel-as-CANCELLED, in-flight de-duplication, the
 * wake-a-sleeping-server retry, and batch accounting. The executor is fake;
 * everything around it (permits, mutex, tracker mapping, summaries) is the
 * production code path.
 */
class UploadEngineTest {

    private data class FakeJob(val key: String, val size: Long?)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var tracker: UploadTracker

    @Before
    fun setUp() {
        tracker = UploadTracker(clock = { 1_000L })
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun engine(
        maxConcurrent: Int = 3,
        wakeServer: suspend () -> Unit = {},
        executor: suspend (FakeJob, TransferGate, (EngineProgress) -> Unit) -> ApiResult<UploadReceipt>,
    ): UploadEngine<FakeJob> = UploadEngine(
        scope = scope,
        tracker = tracker,
        executor = executor,
        keyOf = { it.key },
        sizeOf = { it.size },
        maxConcurrent = maxConcurrent,
        wakeDelayMs = 0,
        wakeServer = wakeServer,
    )

    private fun entry(name: String): Long = tracker.begin(name)

    private fun stageOf(id: Long): UploadStage? =
        tracker.entries.value.firstOrNull { it.id == id }?.stage

    private fun dump(id: Long): String =
        tracker.entries.value.firstOrNull { it.id == id }
            ?.let { "stage=${it.stage} fraction=${it.fraction} error=${it.error} steps=${it.steps.map { s -> s.label }}" }
            ?: "entry missing" 

    private fun awaitDone(deferred: CompletableDeferred<BatchSummary>): BatchSummary =
        try {
            runBlocking { withTimeout(10_000) { deferred.await() } }
        } catch (e: Exception) {
            throw AssertionError("batch never completed; entries=${tracker.entries.value}")
            throw e
        }

    private fun awaitCondition(timeoutMs: Long = 10_000, cond: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > deadline) {
                fail("condition not met within ${timeoutMs}ms")
            }
            Thread.sleep(10)
        }
    }

    private fun success(job: FakeJob) =
        ApiResult.Success(UploadReceipt(id = "id-${job.key}", tgMessageId = 1, displayName = job.key))

    @Test
    fun concurrencyCapNeverExceeded() {
        val started = AtomicInteger(0)
        val concurrent = AtomicInteger(0)
        val maxSeen = AtomicInteger(0)
        val release = CompletableDeferred<Unit>()
        val engine = engine(maxConcurrent = 2) { job, _, _ ->
            started.incrementAndGet()
            val now = concurrent.incrementAndGet()
            maxSeen.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            release.await()
            concurrent.decrementAndGet()
            success(job)
        }
        val done = CompletableDeferred<BatchSummary>()
        val items = (1..5).map { UploadEngine.Item(entry("f$it"), FakeJob("k$it", 100L)) }

        engine.enqueueBatch(items, onComplete = { done.complete(it) })

        awaitCondition { started.get() == 2 }
        Thread.sleep(250)
        assertEquals("third file must wait for a permit", 2, started.get())

        release.complete(Unit)
        val summary = awaitDone(done)
        assertEquals(5, summary.storedEntryIds.size)
        assertEquals(2, maxSeen.get())
    }

    @Test
    fun largeFilesNeverOverlapEachOther() {
        val largeConcurrent = AtomicInteger(0)
        val largeMax = AtomicInteger(0)
        val release = CompletableDeferred<Unit>()
        val engine = engine(maxConcurrent = 3) { job, _, _ ->
            if ((job.size ?: 0) >= UploadEngine.LARGE_FILE_THRESHOLD_BYTES) {
                val n = largeConcurrent.incrementAndGet()
                largeMax.accumulateAndGet(n) { a, b -> maxOf(a, b) }
                release.await()
                largeConcurrent.decrementAndGet()
            }
            success(job)
        }
        val done = CompletableDeferred<BatchSummary>()
        val big = UploadEngine.LARGE_FILE_THRESHOLD_BYTES
        val items = (1..3).map { UploadEngine.Item(entry("big$it"), FakeJob("b$it", big)) }

        engine.enqueueBatch(items, onComplete = { done.complete(it) })

        awaitCondition { largeConcurrent.get() == 1 }
        Thread.sleep(250)
        assertEquals("second large file must wait for the exclusive slot", 1, largeConcurrent.get())

        release.complete(Unit)
        val summary = awaitDone(done)
        assertEquals(3, summary.storedEntryIds.size)
        assertEquals(1, largeMax.get())
    }

    @Test
    fun pauseBlocksThenResumeCompletes() {
        // The executor signals BEFORE the gate, then waits for the test to
        // apply the pause — so the executor cannot sail through an open
        // gate before the test thread acts (the flake this replaces).
        val atGate = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val engine = engine { job, gate, emit ->
            atGate.complete(Unit)
            proceed.await()
            gate.awaitOpen()
            emit(EngineProgress(job.key, 1f, UploadFileUseCase.Progress.Stage.ENCRYPTING_UPLOADING))
            success(job)
        }
        val done = CompletableDeferred<BatchSummary>()
        val id = entry("pausable")

        engine.enqueueBatch(
            listOf(UploadEngine.Item(id, FakeJob("k", 100L))),
            onComplete = { done.complete(it) },
        )
        runBlocking { withTimeout(10_000) { atGate.await() } }

        assertTrue(engine.pause(id))
        assertEquals(UploadStage.PAUSED, stageOf(id))

        proceed.complete(Unit)
        Thread.sleep(250)
        assertFalse("batch must not complete while paused", done.isCompleted)

        assertTrue(engine.resume(id))
        val summary = awaitDone(done)
        assertEquals(listOf(id), summary.storedEntryIds)
        assertEquals(UploadStage.DONE, stageOf(id))
    }

    @Test
    fun cancelEndsCancelledAndStaysRetryable() {
        // Same deterministic handshake as the pause test: cancel lands
        // BEFORE the executor reaches the gate, via the proceed latch.
        // The RETRY attempt is gated too: without a latch it sails through
        // the fresh open gate to DONE before the QUEUED assertion below
        // can run (the flake CI caught), so attempt 2 blocks on
        // retryProceed until the assertion has passed.
        val atGate = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val attempts = AtomicInteger(0)
        val retryAtGate = CompletableDeferred<Unit>()
        val retryProceed = CompletableDeferred<Unit>()
        val engine = engine { job, gate, _ ->
            if (attempts.incrementAndGet() == 1) {
                atGate.complete(Unit)
                proceed.await()
                gate.awaitOpen()
            } else {
                retryAtGate.complete(Unit)
                retryProceed.await()
            }
            success(job)
        }
        val done = CompletableDeferred<BatchSummary>()
        val id = entry("victim")

        engine.enqueueBatch(
            listOf(UploadEngine.Item(id, FakeJob("k", 100L))),
            onComplete = { done.complete(it) },
        )
        runBlocking { withTimeout(10_000) { atGate.await() } }

        assertTrue("cancel must find the running entry (${dump(id)})", engine.cancel(id))
        proceed.complete(Unit)
        val summary = awaitDone(done)
        assertEquals("summary=${summary} entry: ${dump(id)}", 1, summary.cancelledCount)
        assertEquals("summary=${summary} entry: ${dump(id)}", 0, summary.failedCount)
        assertEquals("entry: ${dump(id)}", UploadStage.CANCELLED, stageOf(id))

        // Payload retained: retry re-runs under a fresh, open gate. The
        // second attempt is parked on retryProceed, so QUEUED is stable
        // while we assert it (no emit() moves the stage, no finish runs).
        assertTrue("retry must accept a cancelled entry (${dump(id)})", engine.retry(id))
        runBlocking { withTimeout(10_000) { retryAtGate.await() } }
        assertEquals("entry after retry(): ${dump(id)}", UploadStage.QUEUED, stageOf(id))
        retryProceed.complete(Unit)
        awaitCondition { stageOf(id) == UploadStage.DONE }
        assertEquals("entry: ${dump(id)}", UploadStage.DONE, stageOf(id))
    }

    @Test
    fun sameKeyAlreadyInFlightIsDuplicateWithoutUpload() {
        val calls = AtomicInteger(0)
        val release = CompletableDeferred<Unit>()
        val engine = engine { job, _, _ ->
            calls.incrementAndGet()
            release.await()
            success(job)
        }
        val done = CompletableDeferred<BatchSummary>()
        val first = entry("first")
        val second = entry("second")
        val job = FakeJob("same-key", 100L)

        engine.enqueueBatch(
            listOf(UploadEngine.Item(first, job), UploadEngine.Item(second, job)),
            onComplete = { done.complete(it) },
        )

        awaitCondition { calls.get() == 1 }
        release.complete(Unit)
        val summary = awaitDone(done)

        assertEquals("executor must run once for both entries", 1, calls.get())
        assertEquals(listOf(first), summary.storedEntryIds)
        assertEquals(listOf(second), summary.duplicateEntryIds)
        assertEquals(UploadStage.DUPLICATE, stageOf(second))
    }

    @Test
    fun neverReachedServerFailureWakesAndRetriesOnce() {
        val attempts = AtomicInteger(0)
        val wakes = AtomicInteger(0)
        val engine = engine(wakeServer = { wakes.incrementAndGet() }) { job, _, _ ->
            if (attempts.incrementAndGet() == 1) {
                ApiResult.Failure(message = "boom", cause = java.net.ConnectException("refused"))
            } else {
                success(job)
            }
        }
        val done = CompletableDeferred<BatchSummary>()
        val id = entry("sleepy")

        engine.enqueueBatch(
            listOf(UploadEngine.Item(id, FakeJob("k", 100L))),
            onComplete = { done.complete(it) },
        )

        val summary = awaitDone(done)
        assertEquals(2, attempts.get())
        assertEquals(1, wakes.get())
        assertEquals(listOf(id), summary.storedEntryIds)
    }

    @Test
    fun batchSummaryCountsOutcomesAndRetryRulesApply() {
        val retryGate = CompletableDeferred<Unit>()
        val badAttempts = AtomicInteger(0)
        val engine = engine { job, _, _ ->
            when (job.key) {
                "ok" -> success(job)
                "dup" -> ApiResult.Failure(message = "already here", status = 409)
                else -> {
                    // Hold the retry attempt open so the QUEUED/in-flight
                    // assertions below cannot race the worker flipping the
                    // entry straight back to FAILED (CI flake).
                    if (badAttempts.incrementAndGet() > 1) retryGate.await()
                    ApiResult.Failure(message = "terminal exploded", status = 500)
                }
            }
        }
        val done = CompletableDeferred<BatchSummary>()
        val okId = entry("ok")
        val dupId = entry("dup")
        val badId = entry("bad")

        engine.enqueueBatch(
            listOf(
                UploadEngine.Item(okId, FakeJob("ok", 10L)),
                UploadEngine.Item(dupId, FakeJob("dup", 10L)),
                UploadEngine.Item(badId, FakeJob("bad", 10L)),
            ),
            onComplete = { done.complete(it) },
        )

        val summary = awaitDone(done)
        assertEquals(listOf(okId), summary.storedEntryIds)
        assertEquals(listOf(dupId), summary.duplicateEntryIds)
        assertEquals(1, summary.failedCount)
        assertEquals(0, summary.cancelledCount)
        assertEquals("terminal exploded", summary.lastError)
        assertEquals(UploadStage.DONE, stageOf(okId))
        assertEquals(UploadStage.DUPLICATE, stageOf(dupId))
        assertEquals(UploadStage.FAILED, stageOf(badId))

        // Stored entries release their payload; failed ones keep it for retry.
        assertFalse(engine.retry(okId))
        assertTrue(engine.retry(badId))
        // Re-queued and running again (stage may already have advanced to
        // PREPARING/UPLOADING); it cannot be FAILED while the gate is shut.
        assertTrue(
            "stage=${stageOf(badId)}",
            stageOf(badId) in setOf(
                UploadStage.QUEUED, UploadStage.PREPARING, UploadStage.UPLOADING,
            ),
        )
        retryGate.complete(Unit)
        awaitCondition { stageOf(badId) == UploadStage.FAILED }
    }
}
