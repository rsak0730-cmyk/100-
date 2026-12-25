package com.aegisvault.app.core.download

import com.aegisvault.app.core.network.TransferGate
import com.aegisvault.app.domain.model.VaultItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.aegisvault.app.core.upload.DynamicSemaphore
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Engine-facing progress: the subset of `VaultDownloader.Progress` the
 * scheduler needs. Bytes, fraction, smoothed speed and ETA ride along so
 * the tracker (and every screen reading it) can show all four without the
 * engine knowing anything about MediaStore.
 */
data class EngineDownloadProgress(
    val displayName: String,
    val bytesWritten: Long,
    val totalBytes: Long,
    val fraction: Float,
    val bytesPerSecond: Long,
    val etaSeconds: Long,
)

/** How one enqueued download ended. */
enum class DownloadOutcomeKind { COMPLETED, DUPLICATE, FAILED, CANCELLED }

/** Rollup handed to the batch submitter when its last file finishes. */
data class DownloadBatchSummary(
    val completedEntryIds: List<Long>,
    val duplicateEntryIds: List<Long>,
    val failedCount: Int,
    val cancelledCount: Int,
    val lastError: String?,
)

/** One executor attempt's outcome, as the engine sees it. */
sealed interface DownloadAttempt<out R> {
    data class Success<R>(val result: R) : DownloadAttempt<R>
    data class Failure(
        val message: String,
        val status: Int? = null,
        val cause: Throwable? = null,
    ) : DownloadAttempt<Nothing>
}

/**
 * True only when the failure happened before any byte could have been
 * accepted: no route to the host, or the platform proxy answered
 * 502/503/504 while the instance was still starting. Mirrors the upload
 * engine's wake-and-retry rule.
 */
internal fun downloadNeverReachedServer(failure: DownloadAttempt.Failure): Boolean {
    val cause = failure.cause
    return cause is java.net.ConnectException ||
        cause is java.net.UnknownHostException ||
        failure.status == 502 || failure.status == 503 || failure.status == 504
}

/**
 * Production download payload: the vault item, a per-attempt copy of the
 * payload key (lock() zeroes the session arrays in place — a payload
 * holding the live array would decrypt with a zeroed key after a mid-
 * download lock), and the resolved MIME type for the MediaStore row.
 */
data class DownloadJob(
    val item: VaultItem,
    val aesKey: ByteArray,
    val mimeType: String,
)

/**
 * App-scope download scheduler: the download-side mirror of `UploadEngine`.
 *
 * Bounded concurrency (default [DEFAULT_MAX_CONCURRENT], hard ceiling
 * [MAX_CONCURRENT_CAP] = 10, queue beyond the cap), in-flight
 * de-duplication by vault item id, and pause/resume/cancel/retry through
 * the same [TransferGate] the uploads use — pause holds the decrypt pump
 * between chunks with the connection open, cancel fails the pump and the
 * pending MediaStore entry is deleted by the downloader, and the entry
 * ends CANCELLED (never FAILED) with its payload kept for retry.
 *
 * Downloads stream straight into MediaStore with constant memory, so —
 * unlike uploads — there is no large-file serialization here; the permit
 * count alone bounds parallel decrypt+write work.
 *
 * No process-death resume mid-file: the AES key exists only in memory, so
 * a killed process cannot decrypt. What survives is *intent* (persisted
 * by the container) — on the next unlock the item is queued again from
 * byte zero, each attempt writing a fresh MediaStore entry. No silent
 * loss, no half-visible files.
 *
 * @param I job payload (in production [DownloadJob]).
 * @param R executor result (in production `VaultDownloader.Result`).
 * @param keyOf stable identity per payload for de-duplication (item id).
 * @param resultUriOf extracts the saved file's URI string from a result,
 *   recorded on the tracker entry so "open file" works after navigation.
 */
class DownloadEngine<I, R>(
    private val scope: CoroutineScope,
    private val tracker: DownloadTracker,
    private val executor: suspend (payload: I, gate: TransferGate, emit: (EngineDownloadProgress) -> Unit) -> DownloadAttempt<R>,
    private val keyOf: (I) -> String,
    private val maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    /** Live override for [maxConcurrent] (Settings), read per acquire. */
    private val maxConcurrentProvider: (() -> Int)? = null,
    private val wakeServer: suspend () -> Unit = {},
    private val wakeDelayMs: Long = 4_000L,
    private val gateFactory: () -> TransferGate = { TransferGate() },
    private val resultUriOf: (R) -> String? = { null },
    private val onTerminal: (payload: I, entryId: Long, outcome: DownloadOutcomeKind) -> Unit = { _, _, _ -> },
    private val onError: (message: String, error: Throwable) -> Unit = { _, _ -> },
) {

    /** One file to download: its tracker entry plus the executor payload. */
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
        val onProgress: (entryId: Long, progress: EngineDownloadProgress) -> Unit,
        val onFileOutcome: (entryId: Long, outcome: DownloadOutcomeKind, errorMessage: String?) -> Unit,
        val onComplete: (DownloadBatchSummary) -> Unit,
        remaining: Int,
    ) {
        val lock = Object()
        var remaining: Int = remaining
        val completedEntryIds = mutableListOf<Long>()
        val duplicateEntryIds = mutableListOf<Long>()
        var failedCount: Int = 0
        var cancelledCount: Int = 0
        var lastError: String? = null
    }

    private val permits = DynamicSemaphore {
        (maxConcurrentProvider?.invoke() ?: maxConcurrent).coerceIn(1, MAX_CONCURRENT_CAP)
    }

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
        onProgress: (entryId: Long, progress: EngineDownloadProgress) -> Unit = { _, _ -> },
        onFileOutcome: (entryId: Long, outcome: DownloadOutcomeKind, errorMessage: String?) -> Unit = { _, _, _ -> },
        onComplete: (DownloadBatchSummary) -> Unit = {},
    ) {
        if (items.isEmpty()) {
            onComplete(DownloadBatchSummary(emptyList(), emptyList(), 0, 0, null))
            return
        }
        val batch = Batch(onProgress, onFileOutcome, onComplete, remaining = items.size)
        for (item in items) {
            val key = keyOf(item.payload)
            if (!activeKeys.add(key)) {
                // Same item already in flight: downloading it twice would
                // write two copies to Downloads for no reason.
                tracker.duplicate(item.entryId)
                finishItem(batch, item, DownloadOutcomeKind.DUPLICATE, null)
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

    /** Cancels every in-flight download (batch cancel, vault lock). */
    fun cancelAll() {
        running.values.forEach { state ->
            state.cancelRequested = true
            state.gate.cancel()
            state.job?.cancel()
        }
    }

    /**
     * Re-runs the retained payload of a FAILED/CANCELLED entry under the
     * same tracker entry. Returns false when the entry is running, already
     * saved, or has no retained payload (e.g. after process restart —
     * queue it again from the vault).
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
            var outcome: DownloadOutcomeKind = DownloadOutcomeKind.FAILED
            var failMessage: String? = null
            var propagate: CancellationException? = null
            try {
                // Paused while still queued: wait BEFORE taking a permit so a
                // paused file does not squat on a concurrency slot.
                while (gate.isPaused && !state.cancelRequested) delay(100)
                if (state.cancelRequested) throw CancellationException("cancelled while queued")

                permits.withPermit {
                    val (kind, message) = executeTracked(batch, item, state)
                    outcome = kind
                    failMessage = message
                }
            } catch (ce: CancellationException) {
                outcome = DownloadOutcomeKind.CANCELLED
                // Our own cancel(): terminal handling below IS the handling,
                // so swallow. An external cancellation (scope dying with the
                // process) propagates after accounting.
                if (!state.cancelRequested) propagate = ce
            } catch (t: Throwable) {
                onError("download ${item.entryId} threw unexpectedly", t)
                outcome = DownloadOutcomeKind.FAILED
                failMessage = describeDownloadFailure(t)
                val stillActive = tracker.entries.value
                    .firstOrNull { it.id == item.entryId }?.isActive == true
                if (stillActive && !state.cancelRequested) {
                    tracker.fail(item.entryId, failMessage ?: "Download failed")
                }
            } finally {
                running.remove(item.entryId)
                activeKeys.remove(key)
                if (outcome == DownloadOutcomeKind.CANCELLED && state.cancelRequested) {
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
    ): Pair<DownloadOutcomeKind, String?> {
        val emit: (EngineDownloadProgress) -> Unit = { progress ->
            if (!state.cancelRequested) {
                tracker.progress(
                    id = item.entryId,
                    name = progress.displayName,
                    bytesWritten = progress.bytesWritten,
                    totalBytes = progress.totalBytes,
                    fraction = progress.fraction,
                    bytesPerSecond = progress.bytesPerSecond,
                    etaSeconds = progress.etaSeconds,
                )
                batch.onProgress(item.entryId, progress)
            }
        }

        var result = runExecutor(item, state, emit)

        // A sleeping free-tier server refuses the first connection. When the
        // request provably never reached the bridge, wake it and try once
        // more instead of failing the file.
        if (result is DownloadAttempt.Failure && !state.cancelRequested &&
            downloadNeverReachedServer(result)
        ) {
            tracker.note(item.entryId, "Server was asleep; waking it and retrying")
            runCatching { wakeServer() }
                .onFailure { onError("wake-up ping failed before retry", it) }
            delay(wakeDelayMs)
            result = runExecutor(item, state, emit)
        }

        if (state.cancelRequested) {
            // Tracker recording happens once, in launch()'s finally.
            return DownloadOutcomeKind.CANCELLED to null
        }

        return when (result) {
            is DownloadAttempt.Success -> {
                tracker.succeed(item.entryId, resultUriOf(result.result))
                payloadsByEntry.remove(item.entryId)
                DownloadOutcomeKind.COMPLETED to null
            }
            is DownloadAttempt.Failure -> {
                tracker.fail(item.entryId, result.message)
                // Payload retained for retry().
                DownloadOutcomeKind.FAILED to result.message
            }
        }
    }

    /** Runs the executor, converting throws to [DownloadAttempt.Failure]. */
    private suspend fun runExecutor(
        item: Item<I>,
        state: Running<I>,
        emit: (EngineDownloadProgress) -> Unit,
    ): DownloadAttempt<R> =
        try {
            executor(item.payload, state.gate, emit)
        } catch (ce: CancellationException) {
            if (state.cancelRequested) {
                DownloadAttempt.Failure(message = "Cancelled", cause = ce)
            } else {
                throw ce
            }
        } catch (t: Throwable) {
            DownloadAttempt.Failure(
                message = describeDownloadFailure(t),
                cause = t,
            )
        }

    private fun finishItem(
        batch: Batch,
        item: Item<I>,
        outcome: DownloadOutcomeKind,
        failMessage: String?,
    ) {
        val completed = synchronized(batch.lock) {
            when (outcome) {
                DownloadOutcomeKind.COMPLETED -> batch.completedEntryIds += item.entryId
                DownloadOutcomeKind.DUPLICATE -> batch.duplicateEntryIds += item.entryId
                DownloadOutcomeKind.FAILED -> {
                    batch.failedCount++
                    batch.lastError = failMessage ?: batch.lastError
                }
                DownloadOutcomeKind.CANCELLED -> batch.cancelledCount++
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
                DownloadBatchSummary(
                    completedEntryIds = batch.completedEntryIds.toList(),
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

        /** Default simultaneous downloads; downloads stream, so this mainly bounds CPU/IO contention. */
        const val DEFAULT_MAX_CONCURRENT = 3

        /** Plain-language download failure text for unexpected throws. */
        internal fun describeDownloadFailure(t: Throwable): String = when (t) {
            is IOException -> t.message ?: "Download failed"
            else -> t.message ?: "Download failed"
        }
    }
}
