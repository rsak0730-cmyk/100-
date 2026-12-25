package com.aegisvault.app.core.download

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Where a file is on its way out of the vault. */
enum class DownloadStage(val label: String) {
    QUEUED("Waiting"),
    DOWNLOADING("Downloading"),
    /** User-paused: transfer held open, resumable in place (engine gate). */
    PAUSED("Paused"),
    DONE("Saved"),
    /** The same item was already downloading; this entry never ran. */
    DUPLICATE("Already downloading"),
    FAILED("Failed"),
    /** User-cancelled before completion; nothing was kept. Retryable. */
    CANCELLED("Cancelled"),
}

/** One line on a download's timeline: what happened, and when. */
data class DownloadStep(
    val label: String,
    val atMillis: Long,
    val isError: Boolean = false,
)

data class DownloadEntry(
    val id: Long,
    /** Vault item id being downloaded (stable across restarts; names are not). */
    val itemId: String,
    val name: String,
    val stage: DownloadStage,
    /** 0..1 while [stage] is [DownloadStage.DOWNLOADING]. */
    val fraction: Float,
    val bytesWritten: Long = 0,
    val totalBytes: Long = 0,
    /** Smoothed throughput in bytes/second; 0 while paused or warming up. */
    val bytesPerSecond: Long = 0,
    /** Seconds remaining at the current speed; -1 when unknown. */
    val etaSeconds: Long = -1,
    val startedAtMillis: Long,
    val finishedAtMillis: Long? = null,
    val error: String? = null,
    /** MediaStore URI of the saved file, once [stage] is DONE. */
    val resultUri: String? = null,
    val steps: List<DownloadStep> = emptyList(),
) {
    /**
     * Still in flight — including PAUSED (the transfer exists and can resume).
     * Terminal: DONE, DUPLICATE, FAILED, CANCELLED.
     */
    val isActive: Boolean
        get() = stage == DownloadStage.QUEUED || stage == DownloadStage.DOWNLOADING ||
            stage == DownloadStage.PAUSED
}

/**
 * The single place every download reports to — the download-side mirror of
 * `UploadTracker`, living on the container so downloads outlive the screen
 * that started them (they run in the app-scope [DownloadEngine] now, not a
 * ViewModel scope).
 *
 * Terminal transitions (DONE/DUPLICATE/FAILED/CANCELLED) are handed to
 * [historySink] exactly once each, which is how completed/failed history
 * survives process death: the sink persists the entry, [restoreHistory]
 * rehydrates it on the next unlock. Like vault titles, persisted names are
 * plaintext only until lock purges them (see VaultDao.purgeDecryptedTitles).
 */
class DownloadTracker(
    private val clock: () -> Long = System::currentTimeMillis,
    private val historySink: (DownloadEntry) -> Unit = {},
) {

    private val _entries = MutableStateFlow<List<DownloadEntry>>(emptyList())

    /** Newest first. */
    val entries: StateFlow<List<DownloadEntry>> = _entries.asStateFlow()

    private var nextId = 1L

    /** Registers a download the moment it is accepted, before any work starts. */
    @Synchronized
    fun begin(itemId: String, name: String): Long {
        val id = nextId++
        val now = clock()
        val entry = DownloadEntry(
            id = id,
            itemId = itemId,
            name = name,
            stage = DownloadStage.QUEUED,
            fraction = 0f,
            startedAtMillis = now,
            steps = listOf(DownloadStep("Added to the queue", now)),
        )
        _entries.update { current -> (listOf(entry) + current).take(MAX_ENTRIES) }
        return id
    }

    /** Called from the download thread for every progress window. */
    fun progress(
        id: Long,
        name: String,
        bytesWritten: Long,
        totalBytes: Long,
        fraction: Float,
        bytesPerSecond: Long,
        etaSeconds: Long,
    ) {
        change(id) { entry ->
            val moved = entry.stage != DownloadStage.DOWNLOADING
            entry.copy(
                name = name.ifBlank { entry.name },
                stage = DownloadStage.DOWNLOADING,
                fraction = fraction.coerceIn(0f, 1f),
                bytesWritten = bytesWritten,
                totalBytes = totalBytes,
                bytesPerSecond = bytesPerSecond,
                etaSeconds = etaSeconds,
                steps = if (moved) entry.steps + DownloadStep(DownloadStage.DOWNLOADING.label, clock()) else entry.steps,
            )
        }
    }

    /** A note that is not a stage change, e.g. "Waking the server". */
    fun note(id: Long, text: String) {
        change(id) { entry -> entry.copy(steps = entry.steps + DownloadStep(text, clock())) }
    }

    /** User paused the transfer (engine gate closed; resumable). */
    fun paused(id: Long) {
        change(id) { entry ->
            val now = clock()
            entry.copy(
                stage = DownloadStage.PAUSED,
                bytesPerSecond = 0,
                etaSeconds = -1,
                steps = entry.steps + DownloadStep("Paused", now),
            )
        }
    }

    /** Pause released. Stage returns to DOWNLOADING; the next progress confirms it. */
    fun resumed(id: Long) {
        change(id) { entry ->
            if (entry.stage != DownloadStage.PAUSED) {
                entry
            } else {
                val now = clock()
                entry.copy(
                    stage = DownloadStage.DOWNLOADING,
                    steps = entry.steps + DownloadStep("Resumed", now),
                )
            }
        }
    }

    fun succeed(id: Long, resultUri: String?) {
        change(id) { entry ->
            val now = clock()
            entry.copy(
                stage = DownloadStage.DONE,
                fraction = 1f,
                bytesPerSecond = 0,
                etaSeconds = -1,
                finishedAtMillis = now,
                resultUri = resultUri,
                steps = entry.steps + DownloadStep("Saved to Downloads/AegisVault", now),
            )
        }
        sinkTerminal(id)
    }

    /** The same item was already in flight, so this entry never ran. */
    fun duplicate(id: Long) {
        change(id) { entry ->
            val now = clock()
            entry.copy(
                stage = DownloadStage.DUPLICATE,
                finishedAtMillis = now,
                steps = entry.steps + DownloadStep("Skipped: already downloading", now),
            )
        }
        sinkTerminal(id)
    }

    fun fail(id: Long, message: String) {
        change(id) { entry ->
            val now = clock()
            entry.copy(
                stage = DownloadStage.FAILED,
                finishedAtMillis = now,
                error = message,
                steps = entry.steps + DownloadStep(message, now, isError = true),
            )
        }
        sinkTerminal(id)
    }

    fun cancelled(id: Long) {
        change(id) { entry ->
            if (entry.stage == DownloadStage.DONE) {
                entry
            } else {
                val now = clock()
                entry.copy(
                    stage = DownloadStage.CANCELLED,
                    finishedAtMillis = now,
                    bytesPerSecond = 0,
                    etaSeconds = -1,
                    steps = entry.steps + DownloadStep("Cancelled", now),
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
                stage = DownloadStage.QUEUED,
                fraction = 0f,
                bytesWritten = 0,
                bytesPerSecond = 0,
                etaSeconds = -1,
                finishedAtMillis = null,
                error = null,
                resultUri = null,
                steps = entry.steps + DownloadStep("Retrying", now),
            )
        }
    }

    /** Removes everything that is no longer running. */
    fun clearFinished() {
        _entries.update { current -> current.filter { it.isActive } }
    }

    /** The newest entry for a vault item, or null when it was never queued this process. */
    fun forItem(itemId: String): DownloadEntry? =
        _entries.value.firstOrNull { it.itemId == itemId }

    /**
     * Rehydrates persisted terminal entries after a restart (called on
     * unlock, before the user can queue anything new). Ids are kept, and the
     * id counter is advanced past them so fresh entries never collide.
     */
    @Synchronized
    fun restoreHistory(restored: List<DownloadEntry>) {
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

    private fun change(id: Long, transform: (DownloadEntry) -> DownloadEntry) {
        _entries.update { current ->
            current.map { entry -> if (entry.id == id) transform(entry) else entry }
        }
    }

    private companion object {
        const val MAX_ENTRIES = 100
    }
}
