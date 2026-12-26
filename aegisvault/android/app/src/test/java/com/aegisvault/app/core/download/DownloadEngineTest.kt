package com.aegisvault.app.core.download

import com.aegisvault.app.core.network.TransferGate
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
 * DownloadEngine: bounded concurrency, in-flight de-duplication by item id,
 * pause/resume/cancel/retry through the real [TransferGate], the
 * wake-a-sleeping-server retry, and batch accounting. The executor is fake;
 * permits, tracker mapping and summaries are the production code path.
 */
class DownloadEngineTest {

    private data class FakeJob(val key: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var tracker: DownloadTracker

    @Before
    fun setUp() {
        tracker = DownloadTracker(clock = { 1_000L })
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun engine(
        maxConcurrent: Int = 3,
        wakeServer: suspend () -> Unit = {},
        executor: suspend (FakeJob, TransferGate, (EngineDownloadProgress) -> Unit) -> DownloadAttempt<String>,
    ): DownloadEngine<FakeJob, String> = DownloadEngine(
        scope = scope,
        tracker = tracker,
        executor = executor,
        keyOf = { it.key },
        maxConcurrent = maxConcurrent,
        wakeDelayMs = 0,
        wakeServer = wakeServer,
        resultUriOf = { "content://media/$it" },
    )

    private fun entry(key: String): Long = tracker.begin(key, "file-$key")

    private fun stageOf(id: Long): DownloadStage? =
        tracker.entries.value.firstOrNull { it.id == id }?.stage

    private fun awaitDone(deferred: CompletableDeferred<DownloadBatchSummary>): DownloadBatchSummary =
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
            DownloadAttempt.Success(job.key)
        }
        val done = CompletableDeferred<DownloadBatchSummary>()
        val items = (1..5).map { DownloadEngine.Item(entry("k$it"), FakeJob("k$it")) }

        engine.enqueueBatch(items, onComplete = { done.complete(it) })

        awaitCondition { started.get() == 2 }
        Thread.sleep(250)
        assertEquals("third file must wait for a permit", 2, started.get())

        release.complete(Unit)
        val summary = awaitDone(done)
        assertEquals(5, summary.completedEntryIds.size)
        assertEquals(2, maxSeen.get())
    }

    @Test
    fun pauseBlocksThenResumeCompletes() {
        val atGate = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val engine = engine { job, gate, emit ->
            atGate.complete(Unit)
            proceed.await()
            gate.awaitOpen()
            emit(
                EngineDownloadProgress(
                    displayName = "file-${job.key}",
                    bytesWritten = 100,
                    totalBytes = 100,
                    fraction = 0.5f,
                    bytesPerSecond = 50,
                    etaSeconds = 1,
                ),
            )
            DownloadAttempt.Success(job.key)
        }
        val done = CompletableDeferred<DownloadBatchSummary>()
        val id = entry("pausable")

        engine.enqueueBatch(
            listOf(DownloadEngine.Item(id, FakeJob("pausable"))),
            onComplete = { done.complete(it) },
        )
        runBlocking { withTimeout(10_000) { atGate.await() } }

        assertTrue(engine.pause(id))
        assertEquals(DownloadStage.PAUSED, stageOf(id))

        proceed.complete(Unit)
        Thread.sleep(250)
        assertFalse("batch must not complete while paused", done.isCompleted)

        assertTrue(engine.resume(id))
        val summary = awaitDone(done)
        assertEquals(listOf(id), summary.completedEntryIds)
        val saved = tracker.entries.value.first { it.id == id }
        assertEquals(DownloadStage.DONE, saved.stage)
        assertEquals("content://media/pausable", saved.resultUri)
    }

    @Test
    fun cancelEndsCancelledAndStaysRetryable() {
        // The RETRY attempt is gated like the first: ungated, it sails
        // through the fresh open gate to DONE before the QUEUED assertion
        // below can run (the same flake as UploadEngineTest), so attempt 2
        // blocks on retryProceed until the assertion has passed.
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
            DownloadAttempt.Success(job.key)
        }
        val done = CompletableDeferred<DownloadBatchSummary>()
        val id = entry("victim")

        engine.enqueueBatch(
            listOf(DownloadEngine.Item(id, FakeJob("victim"))),
            onComplete = { done.complete(it) },
        )
        runBlocking { withTimeout(10_000) { atGate.await() } }

        assertTrue(engine.cancel(id))
        proceed.complete(Unit)
        val summary = awaitDone(done)
        assertEquals(1, summary.cancelledCount)
        assertEquals(0, summary.failedCount)
        assertEquals(DownloadStage.CANCELLED, stageOf(id))

        assertTrue(engine.retry(id))
        runBlocking { withTimeout(10_000) { retryAtGate.await() } }
        assertEquals(DownloadStage.QUEUED, stageOf(id))
        retryProceed.complete(Unit)
        awaitCondition { stageOf(id) == DownloadStage.DONE }
    }

    @Test
    fun sameItemAlreadyInFlightIsDuplicateWithoutDownload() {
        val calls = AtomicInteger(0)
        val release = CompletableDeferred<Unit>()
        val engine = engine { job, _, _ ->
            calls.incrementAndGet()
            release.await()
            DownloadAttempt.Success(job.key)
        }
        val done = CompletableDeferred<DownloadBatchSummary>()
        val first = entry("same")
        val second = entry("same")
        val job = FakeJob("same")

        engine.enqueueBatch(
            listOf(DownloadEngine.Item(first, job), DownloadEngine.Item(second, job)),
            onComplete = { done.complete(it) },
        )

        awaitCondition { calls.get() == 1 }
        release.complete(Unit)
        val summary = awaitDone(done)

        assertEquals("executor must run once for both entries", 1, calls.get())
        assertEquals(listOf(first), summary.completedEntryIds)
        assertEquals(listOf(second), summary.duplicateEntryIds)
        assertEquals(DownloadStage.DUPLICATE, stageOf(second))
    }

    @Test
    fun neverReachedServerFailureWakesAndRetriesOnce() {
        val attempts = AtomicInteger(0)
        val wakes = AtomicInteger(0)
        val engine = engine(wakeServer = { wakes.incrementAndGet() }) { job, _, _ ->
            if (attempts.incrementAndGet() == 1) {
                DownloadAttempt.Failure("boom", cause = java.net.ConnectException("refused"))
            } else {
                DownloadAttempt.Success(job.key)
            }
        }
        val done = CompletableDeferred<DownloadBatchSummary>()
        val id = entry("sleepy")

        engine.enqueueBatch(
            listOf(DownloadEngine.Item(id, FakeJob("sleepy"))),
            onComplete = { done.complete(it) },
        )

        val summary = awaitDone(done)
        assertEquals(2, attempts.get())
        assertEquals(1, wakes.get())
        assertEquals(listOf(id), summary.completedEntryIds)
    }

    @Test
    fun batchSummaryCountsOutcomesAndRetryRulesApply() {
        val retryGate = CompletableDeferred<Unit>()
        val badAttempts = AtomicInteger(0)
        val engine = engine { job, _, _ ->
            when (job.key) {
                "ok" -> DownloadAttempt.Success(job.key)
                else -> {
                    // Hold the retry attempt open so the re-queued assertions
                    // below cannot race the worker flipping the entry
                    // straight back to FAILED (CI flake).
                    if (badAttempts.incrementAndGet() > 1) retryGate.await()
                    DownloadAttempt.Failure("terminal exploded", status = 500)
                }
            }
        }
        val done = CompletableDeferred<DownloadBatchSummary>()
        val okId = entry("ok")
        val badId = entry("bad")

        engine.enqueueBatch(
            listOf(
                DownloadEngine.Item(okId, FakeJob("ok")),
                DownloadEngine.Item(badId, FakeJob("bad")),
            ),
            onComplete = { done.complete(it) },
        )

        val summary = awaitDone(done)
        assertEquals(listOf(okId), summary.completedEntryIds)
        assertEquals(1, summary.failedCount)
        assertEquals(0, summary.cancelledCount)
        assertEquals("terminal exploded", summary.lastError)
        assertEquals(DownloadStage.DONE, stageOf(okId))
        assertEquals(DownloadStage.FAILED, stageOf(badId))

        assertFalse(engine.retry(okId))
        assertTrue(engine.retry(badId))
        // Re-queued and running again (stage may already have advanced to
        // DOWNLOADING); it cannot be FAILED while the gate is shut.
        assertTrue(
            "stage=${stageOf(badId)}",
            stageOf(badId) in setOf(DownloadStage.QUEUED, DownloadStage.DOWNLOADING),
        )
        retryGate.complete(Unit)
        awaitCondition { stageOf(badId) == DownloadStage.FAILED }
    }

    @Test
    fun cancelAllEndsEverythingCancelled() {
        val release = CompletableDeferred<Unit>()
        val engine = engine { job, gate, _ ->
            release.await()
            gate.awaitOpen()
            DownloadAttempt.Success(job.key)
        }
        val done = CompletableDeferred<DownloadBatchSummary>()
        val a = entry("a")
        val b = entry("b")

        engine.enqueueBatch(
            listOf(DownloadEngine.Item(a, FakeJob("a")), DownloadEngine.Item(b, FakeJob("b"))),
            onComplete = { done.complete(it) },
        )
        Thread.sleep(200)
        engine.cancelAll()
        release.complete(Unit)

        val summary = awaitDone(done)
        assertEquals(2, summary.cancelledCount)
        assertEquals(DownloadStage.CANCELLED, stageOf(a))
        assertEquals(DownloadStage.CANCELLED, stageOf(b))
    }
}
