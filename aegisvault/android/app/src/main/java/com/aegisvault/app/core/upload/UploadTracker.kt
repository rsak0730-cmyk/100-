package com.aegisvault.app.core.upload

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Where a file is on its way into the vault. */
enum class UploadStage(val label: String) {
    QUEUED("Waiting"),
    PREPARING("Reading file"),
    UPLOADING("Encrypting and sending"),
    FINALISING("Saving to your vault"),
    DONE("Stored"),
    DUPLICATE("Already in your vault"),
    FAILED("Failed"),
    /** User-paused: transfer held open, resumable in place (engine gate). */
    PAUSED("Paused"),
    /** User-cancelled before completion; nothing was stored. Retryable. */
    CANCELLED("Cancelled"),
}

/** One line on a file's timeline: what happened, and when. */
data class UploadStep(
    val label: String,
    val atMillis: Long,
    val isError: Boolean = false,
)

data class UploadEntry(
    val id: Long,
    val name: String,
    val stage: UploadStage,
    /** 0..1 while [stage] is [UploadStage.UPLOADING]. */
    val fraction: Float,
    /** Plaintext bytes handed to the wire so far (0 until progress reports them). */
    val bytesWritten: Long = 0,
    /** Plaintext size being uploaded; 0 while unknown. */
    val totalBytes: Long = 0,
    /** Smoothed throughput in bytes/second; 0 while paused or warming up. */
    val bytesPerSecond: Long = 0,
    /** Seconds remaining at the current speed; 0 while unknown. */
    val etaSeconds: Long = 0,
    /** Vault item id once stored; lets history resolve the file after a restart. */
    val vaultItemId: String? = null,
    val startedAtMillis: Long,
    val finishedAtMillis: Long? = null,
    val error: String? = null,
    /** Extra detail such as "part 2 of 3" for a split file. */
    val detail: String? = null,
    val steps: List<UploadStep> = emptyList(),
) {
    /**
     * Still in flight — including PAUSED (the transfer exists and can resume).
     * Terminal: DONE, FAILED, DUPLICATE, CANCELLED.
     */
    val isActive: Boolean
        get() = stage != UploadStage.DONE && stage != UploadStage.FAILED &&
            stage != UploadStage.DUPLICATE && stage != UploadStage.CANCELLED
}

/**
 * The single place every upload reports to.
 *
 * It lives on the container rather than a ViewModel for two reasons. Uploads
 * now outlive the screen that started them (a navigation change used to cancel a
 * running upload and leave no trace), so their progress has to outlive it too.
 * And the Uploads tab and the Vault screen must agree about what is happening,
 * which they can only do by reading the same source.
 *
 * All mutation goes through [MutableStateFlow.update], so concurrent progress
 * callbacks from the upload thread and the main thread cannot lose each other's
 * writes.
 */
class UploadTracker(
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * Receives each entry once it reaches a terminal stage (DONE / DUPLICATE /
     * FAILED / CANCELLED) — how completed/failed history survives process
     * death. The container persists it; [restoreHistory] rehydrates it.
     */
    private val historySink: (UploadEntry) -> Unit = {},
) {

    private val _entries = MutableStateFlow<List<UploadEntry>>(emptyList())

    /** Newest first. */
    val entries: StateFlow<List<UploadEntry>> = _entries.asStateFlow()

    private var nextId = 1L

    /** Registers a file the moment it is accepted, before any work starts. */
    @Synchronized
    fun begin(name: String): Long {
        val id = nextId++
        val now = clock()
        val entry = UploadEntry(
            id = id,
            name = name,
            stage = UploadStage.QUEUED,
            fraction = 0f,
            startedAtMillis = now,
            steps = listOf(UploadStep("Added to the queue", now)),
        )
        _entries.update { current -> (listOf(entry) + current).take(MAX_ENTRIES) }
        return id
    }

    /**
     * Speed samples per entry: last byte count, sample time, smoothed rate.
     * Rates are computed OUTSIDE the state transform on purpose — transforms
     * may run more than once under CAS contention, and sampling inside one
     * would corrupt the window.
     */
    private val samples = mutableMapOf<Long, LongArray>()

    /** Called from the upload thread for every chunk. */
    fun progress(
        id: Long,
        name: String,
        stage: UploadStage,
        fraction: Float,
        detail: String? = null,
        bytesWritten: Long = -1,
        totalBytes: Long = -1,
    ) {
        val current = _entries.value.firstOrNull { it.id == id } ?: return
        val written = if (bytesWritten >= 0) bytesWritten else current.bytesWritten
        val total = if (totalBytes >= 0) totalBytes else current.totalBytes
        var bps = current.bytesPerSecond
        if (bytesWritten >= 0) {
            val now = clock()
            synchronized(samples) {
                val sample = samples[id]
                if (sample == null) {
                    samples[id] = longArrayOf(bytesWritten, now, bps)
                } else {
                    val dt = now - sample[1]
                    if (dt >= SPEED_SAMPLE_MS) {
                        val instant = (((bytesWritten - sample[0]) * 1000L) / dt).coerceAtLeast(0L)
                        bps = if (sample[2] == 0L) instant else (sample[2] * 2 + instant) / 3
                        sample[0] = bytesWritten
                        sample[1] = now
                        sample[2] = bps
                    }
                }
            }
        }
        val eta = if (bps > 0 && total > written) (total - written) / bps else 0L
        change(id) { entry ->
            val moved = entry.stage != stage
            entry.copy(
                name = name.ifBlank { entry.name },
                stage = stage,
                fraction = fraction.coerceIn(0f, 1f),
                detail = detail,
                bytesWritten = written,
                totalBytes = total,
                bytesPerSecond = bps,
                etaSeconds = eta,
                steps = if (moved) entry.steps + UploadStep(stage.label, clock()) else entry.steps,
            )
        }
    }

    /** A note that is not a stage change, e.g. "Waking the server". */
    fun note(id: Long, text: String) {
        change(id) { entry -> entry.copy(steps = entry.steps + UploadStep(text, clock())) }
    }

    fun succeed(id: Long, vaultItemId: String? = null) {
        change(id) { entry ->
            val now = clock()
            entry.copy(
                stage = UploadStage.DONE,
                fraction = 1f,
                bytesPerSecond = 0,
                etaSeconds = 0,
                vaultItemId = vaultItemId ?: entry.vaultItemId,
                finishedAtMillis = now,
                steps = entry.steps + UploadStep("Encrypted and stored", now),
            )
        }
        sinkTerminal(id)
    }

    /** The bytes were already in the vault, so nothing was sent. */
    fun duplicate(id: Long) {
        change(id) { entry ->
            val now = clock()
            entry.copy(
                stage = UploadStage.DUPLICATE,
                finishedAtMillis = now,
                steps = entry.steps + UploadStep("Skipped: identical file already stored", now),
            )
        }
        sinkTerminal(id)
    }

    fun fail(id: Long, message: String) {
        change(id) { entry ->
            val now = clock()
            entry.copy(
                stage = UploadStage.FAILED,
                finishedAtMillis = now,
                error = message,
                steps = entry.steps + UploadStep(message, now, isError = true),
            )
        }
        sinkTerminal(id)
    }

    /** User paused the transfer (engine gate closed; resumable). */
    fun paused(id: Long) {
        change(id) { entry ->
            val now = clock()
            entry.copy(
                stage = UploadStage.PAUSED,
                bytesPerSecond = 0,
                etaSeconds = 0,
                steps = entry.steps + UploadStep("Paused", now),
            )
        }
    }

    /** Pause released. Stage returns to UPLOADING; the next progress event confirms it. */
    fun resumed(id: Long) {
        change(id) { entry ->
            if (entry.stage != UploadStage.PAUSED) {
                entry
            } else {
                val now = clock()
                entry.copy(
                    stage = UploadStage.UPLOADING,
                    steps = entry.steps + UploadStep("Resumed", now),
                )
            }
        }
    }

    fun cancelled(id: Long) {
        // A DONE entry keeps its outcome (and its single history record).
        if (_entries.value.firstOrNull { it.id == id }?.stage == UploadStage.DONE) return
        change(id) { entry ->
            if (entry.stage == UploadStage.DONE) {
                entry
            } else {
                val now = clock()
                entry.copy(
                    stage = UploadStage.CANCELLED,
                    finishedAtMillis = now,
                    steps = entry.steps + UploadStep("Cancelled", now),
                )
            }
        }
        sinkTerminal(id)
    }

    /** Resets a terminal entry for another attempt (engine retry). */
    fun retried(id: Long) {
        change(id) { entry ->
            val now = clock()
            entry.copy(
                stage = UploadStage.QUEUED,
                fraction = 0f,
                bytesWritten = 0,
                bytesPerSecond = 0,
                etaSeconds = 0,
                finishedAtMillis = null,
                error = null,
                detail = null,
                steps = entry.steps + UploadStep("Retrying", now),
            )
        }
        synchronized(samples) { samples.remove(id) }
    }

    /**
     * Rehydrates persisted terminal entries after a restart (called on
     * unlock, before the user can queue anything new). Ids are kept, and
     * the id counter is advanced past them so fresh entries never collide.
     */
    @Synchronized
    fun restoreHistory(restored: List<UploadEntry>) {
        if (restored.isEmpty()) return
        _entries.update { current ->
            (restored + current).distinctBy { it.id }.take(MAX_ENTRIES)
        }
        val maxId = _entries.value.maxOfOrNull { it.id } ?: 0L
        if (maxId >= nextId) nextId = maxId + 1
    }

    private fun sinkTerminal(id: Long) {
        _entries.value.firstOrNull { it.id == id }?.let(historySink)
    }

    /** Removes everything that is no longer running. */
    fun clearFinished() {
        _entries.update { current -> current.filter { it.isActive } }
    }

    private fun change(id: Long, transform: (UploadEntry) -> UploadEntry) {
        _entries.update { current ->
            current.map { entry -> if (entry.id == id) transform(entry) else entry }
        }
    }

    private companion object {
        const val MAX_ENTRIES = 100
        /** Minimum window between speed samples (progress fires per 64 KB chunk). */
        const val SPEED_SAMPLE_MS = 250L
    }
}

/** "12.4 MB/s" / "850 KB/s" / "512 B/s"; empty while no rate is measurable. */
fun formatTransferRate(bytesPerSecond: Long): String = when {
    bytesPerSecond <= 0L -> ""
    bytesPerSecond < 1024L -> "$bytesPerSecond B/s"
    bytesPerSecond < 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f KB/s", bytesPerSecond / 1024.0)
    else -> String.format(java.util.Locale.US, "%.1f MB/s", bytesPerSecond / (1024.0 * 1024.0))
}

/** "~3 min left" / "45s left" / "1 h 5 min left"; empty while unknown. */
fun formatEta(etaSeconds: Long): String = when {
    etaSeconds <= 0L -> ""
    etaSeconds < 60L -> "~${etaSeconds}s left"
    etaSeconds < 3600L -> "~${etaSeconds / 60} min left"
    else -> "~${etaSeconds / 3600} h ${(etaSeconds % 3600) / 60} min left"
}
