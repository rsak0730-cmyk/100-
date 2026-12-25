package com.aegisvault.app.core.upload

import com.aegisvault.app.core.network.ApiResult
import com.aegisvault.app.core.network.TransferGate
import com.aegisvault.app.domain.model.UploadReceipt
import com.aegisvault.app.domain.usecase.UploadFileUseCase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Engine-facing progress: the subset of `UploadFileUseCase.Progress` the
 * scheduler needs, without dragging Android `Uri`s into the engine (which
 * keeps the whole scheduling policy JVM-unit-testable with a fake executor).
 */
data class EngineProgress(
    val displayName: String,
    val fraction: Float,
    val stage: UploadFileUseCase.Progress.Stage,
    val detail: String? = null,
    /** Plaintext bytes sent so far; feeds the tracker's speed/ETA readout. */
    val bytesWritten: Long = 0,
    /** Plaintext size being sent; 0 while unknown. */
    val totalBytes: Long = 0,
)

/** How one enqueued file ended. */
enum class OutcomeKind { STORED, DUPLICATE, FAILED, CANCELLED }

/** Rollup handed to the batch submitter when its last file finishes. */
data class BatchSummary(
    val storedEntryIds: List<Long>,
    val duplicateEntryIds: List<Long>,
    val failedCount: Int,
    val cancelledCount: Int,
    val lastError: String?,
)

/**
 * True only when the failure happened before any byte could have been
 * accepted: no route to the host, or the platform proxy answered 502/503/504
 * while the instance was still starting. Retrying anything else could store
 * the same file twice.
 */
internal fun neverReachedServer(failure: ApiResult.Failure): Boolean {
    val cause = failure.cause
    return cause is java.net.ConnectException ||
        cause is java.net.UnknownHostException ||
        failure.status == 502 || failure.status == 503 || failure.status == 504
}

/**
 * App-scope upload scheduler: bounded adaptive concurrency, pause/resume,
 * cancel and retry around the existing single-file executor.
 *
 * ## Why it exists
 *
 * Uploads used to run strictly one-at-a-time inside the Vault ViewModel
 * (batches joined behind each other), with no pause or cancel at all. This
 * engine owns execution instead: the ViewModel registers tracker entries and
 * builds requests; the engine decides when each file runs, owns its
 * [TransferGate], and reports outcomes back. Screens can be recreated
 * freely — the engine lives on the container's app scope, next to the keys
 * and the foreground service that keeps the process alive.
 *
 * ## Adaptive concurrency, honestly
 *
 * At most [maxConcurrent] transfers run at once (hard ceiling
 * [MAX_CONCURRENT_CAP] = 10). Files at or above [largeFileThresholdBytes] —
 * and files whose size cannot be determined — additionally take an
 * exclusive mutex: each such upload spools a full plaintext copy in
 * cacheDir and encrypts CPU-bound, so running several giants in parallel
 * is how a phone runs out of disk mid-batch. Small files parallelise
 * freely. The default of 3 is a starting point, not a measurement; nobody
 * has device numbers yet (Phase 10).
 *
 * ## Pause/cancel semantics
 *
 * Pause closes the job's [TransferGate]: the encrypting writer blocks
 * between chunks with the connection held (see TransferGate for the
 * intermediary-idle-drop caveat — a failed-after-long-pause upload lands in
 * FAILED and Retry restarts it). Cancel closes the gate AND cancels the
 * job; the entry ends CANCELLED, never FAILED, and any already-stored
 * split parts are rolled back by the executor.
 *
 * ## What the engine deliberately does not do
 *
 * No process-death resume: vault keys exist only in memory, so a killed
 * process cannot encrypt anything (the foreground service exists precisely
 * to prevent the kill). A split upload killed mid-flight can leave stored
 * parts server-side; they resolve as an incomplete group and are refused
 * on download rather than silently truncated. Queued-but-unsent files are
 * simply gone with the process; the tracker is in-memory by design.
 *
 * @param I job payload (in production `UploadFileUseCase.Request`).
 * @param keyOf stable identity per payload for in-flight de-duplication
 *   (in production the source `Uri` string).
 * @param sizeOf best-effort plaintext size, or null when unknown (treated
 *   as large — see above).
 */
class UploadEngine<I>(
    private val scope: CoroutineScope,
    private val tracker: UploadTracker,
    private val executor: suspend (payload: I, gate: TransferGate, emit: (EngineProgress) -> Unit) -> ApiResult<UploadReceipt>,
    private val keyOf: (I) -> String,
    private val sizeOf: (I) -> Long?,
    private val maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    /** Live override for [maxConcurrent] (Settings), read per acquire. */
    private val maxConcurrentProvider: (() -> Int)? = null,
    private val largeFileThresholdBytes: Long = LARGE_FILE_THRESHOLD_BYTES,
    private val wakeServer: suspend () -> Unit = {},
    private val wakeDelayMs: Long = 4_000L,
    /** Builds each attempt's gate (Settings Wi-Fi/charging holds + speed cap live here). */
    private val gateFactory: () -> TransferGate = { TransferGate() },
    /** Fired once per terminal outcome (restart-intent retirement lives here). */
    private val onTerminal: (payload: I, entryId: Long, outcome: OutcomeKind) -> Unit = { _, _, _ -> },
    private val afterStored: suspend (payload: I, receipt: UploadReceipt) -> Unit = { _, _ -> },
    private val onError: (message: String, error: Throwable) -> Unit = { _, _ -> },
) {

    /** One file to upload: its tracker entry plus the executor payload. */
    data class Item<I>(val entryId: Long, val payload: I)

    private class Running<I>(
        val entryId: Long,
        val payload: I,
        val gate: TransferGate,
    ) {
        var job: Job? = null

        @Volatile
        var cancelRequested: Boolean = false
    }

    private class Batch(
        val onProgress: (entryId: Long, progress: EngineProgress) -> Unit,
        val onFileOutcome: (entryId: Long, outcome: OutcomeKind, errorMessage: String?) -> Unit,
        val onComplete: (BatchSummary) -> Unit,
        remaining: Int,
    ) {
        val lock = Object()
        var remaining: Int = remaining
        val storedEntryIds = mutableListOf<Long>()
        val duplicateEntryIds = mutableListOf<Long>()
        var failedCount: Int = 0
        var cancelledCount: Int = 0
        var lastError: String? = null
    }

    private val permits = DynamicSemaphore {
        (maxConcurrentProvider?.invoke() ?: maxConcurrent).coerceIn(1, MAX_CONCURRENT_CAP)
    }
    private val largeMutex = Mutex()
    private val afterStoredMutex = Mutex()

    /** entryId -> live attempt (pause/cancel handle). */
    private val running = ConcurrentHashMap<Long, Running<I>>()

    /** keyOf(payload) for every in-flight attempt (de-duplication). */
    private val activeKeys = ConcurrentHashMap.newKeySet<String>()

    /** Last payload per entry, kept for FAILED/CANCELLED so retry can re-run it. */
    private val payloadsByEntry = ConcurrentHashMap<Long, I>()

    /**
     * Enqueues a batch. Files start as permits allow; [onComplete] fires
     * exactly once when the last file of this batch reaches a terminal
     * outcome (including when every file is cancelled or de-duplicated).
     */
    fun enqueueBatch(
        items: List<Item<I>>,
        onProgress: (entryId: Long, progress: EngineProgress) -> Unit = { _, _ -> },
        onFileOutcome: (entryId: Long, outcome: OutcomeKind, errorMessage: String?) -> Unit = { _, _, _ -> },
        onComplete: (BatchSummary) -> Unit = {},
    ) {
        if (items.isEmpty()) {
            onComplete(BatchSummary(emptyList(), emptyList(), 0, 0, null))
            return
        }
        val batch = Batch(onProgress, onFileOutcome, onComplete, remaining = items.size)
        for (item in items) {
            val key = keyOf(item.payload)
            if (!activeKeys.add(key)) {
                // The same file is already in flight (double-pick/share of
                // the same document). Uploading it again would only
                // re-encrypt gigabytes before hitting duplicate detection.
                tracker.duplicate(item.entryId)
                payloadsByEntry.remove(item.entryId)
                finishItem(batch, item, OutcomeKind.DUPLICATE, null)
                continue
            }
            launch(batch, item)
        }
    }

    /** Pauses [entryId]'s transfer in place. False when not running. */
    fun pause(entryId: Long): Boolean {
        val state = running[entryId] ?: return false
        if (state.cancelRequested) return false
        state.gate.pause()
        tracker.paused(entryId)
        return true
    }

    /** Resumes a paused transfer. False when not running. */
    fun resume(entryId: Long): Boolean {
        val state = running[entryId] ?: return false
        state.gate.resume()
        tracker.resumed(entryId)
        return true
    }

    /**
     * Cancels [entryId]'s transfer. The entry ends CANCELLED (not FAILED)
     * and its payload is kept so [retry] can restart it. False when not
     * running.
     */
    fun cancel(entryId: Long): Boolean {
        val state = running[entryId] ?: return false
        state.cancelRequested = true
        state.gate.cancel()
        state.job?.cancel()
        return true
    }

    /**
     * Re-runs the retained payload of a FAILED/CANCELLED entry under the
     * same tracker entry. Returns false when the entry is running, already
     * stored, or has no retained payload (e.g. after process restart —
     * pick the file again).
     */
    fun retry(entryId: Long): Boolean {
        if (running.containsKey(entryId)) return false
        val payload = payloadsByEntry[entryId] ?: return false
        if (!activeKeys.add(keyOf(payload))) return false
        tracker.retried(entryId)
        val batch = Batch({ _, _ -> }, { _, _, _ -> }, {}, remaining = 1)
        launch(batch, Item(entryId, payload))
        return true
    }

    fun isRunning(entryId: Long): Boolean = running.containsKey(entryId)

    /** True while an attempt for this payload key is in flight (restore guard). */
    fun isInFlight(key: String): Boolean = activeKeys.contains(key)

    // ------------------------------------------------------------------

    private fun launch(batch: Batch, item: Item<I>) {
        val gate = gateFactory()
        val state = Running(item.entryId, item.payload, gate)
        running[item.entryId] = state
        payloadsByEntry[item.entryId] = item.payload
        val key = keyOf(item.payload)

        state.job = scope.launch {
            var outcome: OutcomeKind = OutcomeKind.FAILED
            var failMessage: String? = null
            var propagate: CancellationException? = null
            try {
                // Paused while still queued: wait BEFORE taking a permit so a
                // paused file does not squat on a concurrency slot.
                while (gate.isPaused && !state.cancelRequested) delay(100)
                if (state.cancelRequested) throw CancellationException("cancelled while queued")

                permits.withPermit {
                    val size = sizeOf(item.payload)
                    val large = size == null || size >= largeFileThresholdBytes
                    val (kind, message) = if (large) {
                        largeMutex.withLock { executeTracked(batch, item, state) }
                    } else {
                        executeTracked(batch, item, state)
                    }
                    outcome = kind
                    failMessage = message
                }
            } catch (ce: CancellationException) {
                outcome = OutcomeKind.CANCELLED
                // Our own cancel(): terminal state handling below IS the
                // handling, so swallow. An external cancellation (scope
                // dying with the process) propagates after accounting.
                if (!state.cancelRequested) propagate = ce
            } catch (t: Throwable) {
                onError("upload ${item.entryId} threw unexpectedly", t)
                outcome = OutcomeKind.FAILED
                failMessage = UploadFileUseCase.describeUploadFailure(t)
                // Throws outside executeTracked (size probe, tracker) never
                // reached its fail() — record it here, once, if still active.
                val stillActive = tracker.entries.value
                    .firstOrNull { it.id == item.entryId }?.isActive == true
                if (stillActive && !state.cancelRequested) {
                    tracker.fail(item.entryId, failMessage ?: "Upload failed")
                }
            } finally {
                running.remove(item.entryId)
                activeKeys.remove(key)
                if (outcome == OutcomeKind.CANCELLED && state.cancelRequested) {
                    tracker.cancelled(item.entryId)
                }
                finishItem(batch, item, outcome, failMessage)
            }
            propagate?.let { throw it }
        }
    }

    /**
     * One attempt (plus the wake-and-retry-once rule) with tracker mapping.
     * Returns the outcome; terminal tracker transitions happen here except
     * CANCELLED, which the caller records when it observes the cancel.
     */
    private suspend fun executeTracked(
        batch: Batch,
        item: Item<I>,
        state: Running<I>,
    ): Pair<OutcomeKind, String?> {
        val emit: (EngineProgress) -> Unit = { progress ->
            if (!state.cancelRequested) {
                tracker.progress(
                    id = item.entryId,
                    name = progress.displayName,
                    stage = when (progress.stage) {
                        UploadFileUseCase.Progress.Stage.PREPARING -> UploadStage.PREPARING
                        UploadFileUseCase.Progress.Stage.FINALISING -> UploadStage.FINALISING
                        else -> UploadStage.UPLOADING
                    },
                    fraction = progress.fraction,
                    detail = progress.detail,
                    bytesWritten = progress.bytesWritten,
                    totalBytes = progress.totalBytes,
                )
                batch.onProgress(item.entryId, progress)
            }
        }

        var result = runExecutor(item, state, emit)

        // A sleeping free-tier server refuses the first connection. When the
        // request provably never reached the bridge, wake it and try once
        // more instead of failing the file.
        if (result is ApiResult.Failure && !state.cancelRequested && neverReachedServer(result)) {
            tracker.note(item.entryId, "Server was asleep; waking it and retrying")
            runCatching { wakeServer() }
                .onFailure { onError("wake-up ping failed before retry", it) }
            delay(wakeDelayMs)
            result = runExecutor(item, state, emit)
        }

        if (state.cancelRequested) {
            // Tracker recording happens once, in launch()'s finally.
            return OutcomeKind.CANCELLED to null
        }

        return when (result) {
            is ApiResult.Success -> {
                tracker.succeed(item.entryId, vaultItemId = result.value.id)
                // Serialized: a concurrent batch finishing together must not
                // fan out into N simultaneous full syncs.
                runCatching {
                    afterStoredMutex.withLock { afterStored(item.payload, result.value) }
                }.onFailure { onError("post-upload hook failed for ${item.entryId}", it) }
                payloadsByEntry.remove(item.entryId)
                OutcomeKind.STORED to null
            }
            is ApiResult.Failure -> {
                if (result.status == 409) {
                    // The executor's "already in your vault" signal, not a
                    // transport failure: nothing went wrong.
                    tracker.duplicate(item.entryId)
                    payloadsByEntry.remove(item.entryId)
                    OutcomeKind.DUPLICATE to null
                } else {
                    tracker.fail(item.entryId, result.message)
                    // Payload retained for retry().
                    OutcomeKind.FAILED to result.message
                }
            }
        }
    }

    /** Runs the executor, converting throws to [ApiResult.Failure] like callers always did. */
    private suspend fun runExecutor(
        item: Item<I>,
        state: Running<I>,
        emit: (EngineProgress) -> Unit,
    ): ApiResult<UploadReceipt> =
        try {
            executor(item.payload, state.gate, emit)
        } catch (ce: CancellationException) {
            if (state.cancelRequested) {
                ApiResult.Failure(message = "Cancelled", cause = ce)
            } else {
                throw ce
            }
        } catch (t: Throwable) {
            ApiResult.Failure(
                message = UploadFileUseCase.describeUploadFailure(t),
                cause = t,
            )
        }

    private fun finishItem(
        batch: Batch,
        item: Item<I>,
        outcome: OutcomeKind,
        failMessage: String?,
    ) {
        val completed = synchronized(batch.lock) {
            when (outcome) {
                OutcomeKind.STORED -> batch.storedEntryIds += item.entryId
                OutcomeKind.DUPLICATE -> batch.duplicateEntryIds += item.entryId
                OutcomeKind.FAILED -> {
                    batch.failedCount++
                    batch.lastError = failMessage ?: batch.lastError
                }
                OutcomeKind.CANCELLED -> batch.cancelledCount++
            }
            --batch.remaining == 0
        }
        // Intent bookkeeping (container): a terminal outcome retires the
        // persisted restart intent for this payload.
        runCatching { onTerminal(item.payload, item.entryId, outcome) }
            .onFailure { onError("terminal hook failed for ${item.entryId}", it) }
        batch.onFileOutcome(item.entryId, outcome, failMessage)
        if (completed) {
            val summary = synchronized(batch.lock) {
                BatchSummary(
                    storedEntryIds = batch.storedEntryIds.toList(),
                    duplicateEntryIds = batch.duplicateEntryIds.toList(),
                    failedCount = batch.failedCount,
                    cancelledCount = batch.cancelledCount,
                    lastError = batch.lastError,
                )
            }
            batch.onComplete(summary)
        }
    }

    companion object {
        /** Hard ceiling on simultaneous transfers, whatever the tuning. */
        const val MAX_CONCURRENT_CAP = 10

        /**
         * Default simultaneous transfers. Each streams a full plaintext spool
         * copy plus CPU-bound encryption, so 10-wide from cold is a disk and
         * thermal gamble on a phone; 3 small-file parallelism is the sane
         * starting point until Phase 10 measures devices.
         */
        const val DEFAULT_MAX_CONCURRENT = 3

        /** At/above this size (or unknown), uploads serialize against each other. */
        const val LARGE_FILE_THRESHOLD_BYTES: Long = 512L * 1024 * 1024
    }
}
