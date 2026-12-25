package com.aegisvault.app.ui.screens.downloads

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aegisvault.app.core.download.DownloadEngine
import com.aegisvault.app.core.download.DownloadJob
import com.aegisvault.app.core.download.DownloadEntry
import com.aegisvault.app.core.download.DownloadStage
import com.aegisvault.app.core.download.VaultDownloader
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.domain.model.VaultItem
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

/**
 * Download state for the vault grid, viewer and now-playing screens.
 *
 * Execution lives in the container's app-scope [DownloadEngine] now:
 * downloads survive navigation and ViewModel recreation, run with bounded
 * concurrency (3 permits, 10 hard cap) instead of strictly sequentially,
 * and support pause/resume/cancel/retry through the shared transfer gate.
 *
 * This ViewModel keeps only the screen-facing projections: per-item
 * [Status] (derived live from the download tracker) and the batch banner
 * rollup. Keys are copied per job — `VaultSession.lock()` zeroes the
 * session arrays in place, and a job holding the live array would decrypt
 * with a zeroed key after a mid-download lock.
 */
class DownloadViewModel(private val container: AppContainer) : ViewModel() {

    /** Per-item download state, keyed by vault item id. */
    sealed interface Status {
        data object Idle : Status
        data class Running(val progress: VaultDownloader.Progress) : Status
        /** Held in place by the user (or a transfer constraint); resumable. */
        data class Paused(val progress: VaultDownloader.Progress) : Status
        data class Done(val fileName: String, val uri: String) : Status
        data class Failed(val message: String) : Status
    }

    /** Batch-level rollup shown by the vault banner. */
    data class BatchState(
        val active: Boolean = false,
        val completed: Int = 0,
        val total: Int = 0,
        val currentName: String = "",
        val fraction: Float = 0f,
        val megabytesPerSecond: Double = 0.0,
        val pausedCount: Int = 0,
        /** Seconds left for the whole batch at the summed speed; -1 when unknown. */
        val etaSeconds: Long = -1,
    )

    private val _statuses = MutableStateFlow<Map<String, Status>>(emptyMap())
    val statuses: StateFlow<Map<String, Status>> = _statuses.asStateFlow()

    private val _batch = MutableStateFlow(BatchState())
    val batch: StateFlow<BatchState> = _batch.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    /** Item ids of the current multi-file batch (drives the banner rollup). */
    @Volatile
    private var batchItemIds: List<String> = emptyList()

    init {
        // One derivation for every screen: tracker entries -> statuses/batch.
        // The tracker is the container's, so this stays correct across
        // navigation, recreation, and even process restart (restored
        // history/intents reappear here after unlock).
        viewModelScope.launch {
            container.downloadTracker.entries.collect { entries ->
                deriveStatuses(entries)
                deriveBatch(entries)
            }
        }
    }

    /** Starts one download. Re-downloading a finished item re-runs it. */
    fun download(item: VaultItem) {
        val keys = container.session.keysOrNull()
        if (keys == null) {
            _messages.trySend("Unlock the vault first")
            return
        }
        if (container.downloadTracker.forItem(item.id)?.isActive == true) return
        batchItemIds = emptyList()

        val entryId = container.downloadTracker.begin(item.id, item.displayName)
        container.persistDownloadIntent(item.id, item.displayName)
        val job = DownloadJob(
            item = item,
            aesKey = keys.aesKey.copyOf(),
            mimeType = container.downloader.mimeFor(item.displayName, item.mimeType),
        )
        container.downloadEngine.enqueueBatch(
            items = listOf(DownloadEngine.Item(entryId, job)),
            onComplete = { summary ->
                when {
                    entryId in summary.completedEntryIds ->
                        _messages.trySend("Saved ${item.displayName} to Downloads/AegisVault")
                    summary.failedCount > 0 ->
                        _messages.trySend("${item.displayName}: ${summary.lastError ?: "download failed"}")
                }
            },
        )
    }

    /**
     * Downloads several items through the engine (bounded concurrency,
     * queue beyond the cap). Items already in flight are skipped rather
     * than duplicated; a locked vault refuses up front instead of stopping
     * halfway through the batch.
     */
    fun downloadAll(items: List<VaultItem>) {
        if (items.isEmpty()) return
        if (items.size == 1) {
            download(items.first())
            return
        }
        val keys = container.session.keysOrNull()
        if (keys == null) {
            _messages.trySend("Unlock the vault first")
            return
        }
        val pending = items.filter {
            container.downloadTracker.forItem(it.id)?.isActive != true
        }
        if (pending.isEmpty()) {
            _messages.trySend("Those downloads are already running")
            return
        }
        batchItemIds = pending.map { it.id }
        val engineItems = pending.map { item ->
            val entryId = container.downloadTracker.begin(item.id, item.displayName)
            container.persistDownloadIntent(item.id, item.displayName)
            DownloadEngine.Item(
                entryId,
                DownloadJob(
                    item = item,
                    aesKey = keys.aesKey.copyOf(),
                    mimeType = container.downloader.mimeFor(item.displayName, item.mimeType),
                ),
            )
        }
        container.downloadEngine.enqueueBatch(
            items = engineItems,
            onComplete = { summary ->
                val doneCount = summary.completedEntryIds.size
                val note = when {
                    summary.failedCount > 0 -> " (${summary.failedCount} failed)"
                    summary.cancelledCount > 0 -> " (${summary.cancelledCount} cancelled)"
                    else -> ""
                }
                _messages.trySend("Downloaded $doneCount of ${pending.size} files$note")
            },
        )
    }

    /** Pauses one download in place (gate holds the pump between chunks). */
    fun pause(itemId: String) {
        val entryId = container.downloadTracker.forItem(itemId)?.id ?: return
        container.downloadEngine.pause(entryId)
    }

    /** Resumes a paused download. */
    fun resume(itemId: String) {
        val entryId = container.downloadTracker.forItem(itemId)?.id ?: return
        container.downloadEngine.resume(entryId)
    }

    /** Restarts a failed/cancelled download under a fresh gate. */
    fun retry(itemId: String) {
        val entry = container.downloadTracker.forItem(itemId) ?: return
        if (container.downloadEngine.retry(entry.id)) {
            // The terminal outcome retired the intent; a retry is a new one.
            container.persistDownloadIntent(entry.itemId, entry.name)
        }
    }

    fun cancel(itemId: String) {
        val entryId = container.downloadTracker.forItem(itemId)?.id ?: return
        container.downloadEngine.cancel(entryId)
    }

    fun cancelAll() {
        container.downloadEngine.cancelAll()
        batchItemIds = emptyList()
    }

    fun clearFinished() {
        container.downloadTracker.clearFinished()
    }

    fun statusOf(itemId: String): Status = _statuses.value[itemId] ?: Status.Idle

    // ------------------------------------------------------------------
    // Tracker -> UI derivation
    // ------------------------------------------------------------------

    private fun deriveStatuses(entries: List<DownloadEntry>) {
        val map = LinkedHashMap<String, Status>()
        for (entry in entries) {
            if (entry.itemId in map) continue // newest entry per item wins
            map[entry.itemId] = when (entry.stage) {
                DownloadStage.QUEUED, DownloadStage.DOWNLOADING ->
                    Status.Running(progressOf(entry))
                DownloadStage.PAUSED -> Status.Paused(progressOf(entry))
                DownloadStage.DONE -> Status.Done(entry.name, entry.resultUri.orEmpty())
                DownloadStage.FAILED -> Status.Failed(entry.error ?: "Download failed")
                DownloadStage.DUPLICATE, DownloadStage.CANCELLED -> Status.Idle
            }
        }
        _statuses.value = map
    }

    private fun deriveBatch(entries: List<DownloadEntry>) {
        val ids = batchItemIds
        if (ids.isEmpty()) {
            _batch.value = BatchState()
            return
        }
        val batchEntries = ids.mapNotNull { id -> entries.firstOrNull { it.itemId == id } }
        val completed = batchEntries.count { it.stage == DownloadStage.DONE }
        val activeEntries = batchEntries.filter { it.isActive }
        val fraction = if (batchEntries.isEmpty()) {
            0f
        } else {
            batchEntries.sumOf { entry ->
                if (entry.stage == DownloadStage.DONE) 1.0 else entry.fraction.toDouble()
            }.toFloat() / batchEntries.size
        }
        val summedBps = activeEntries.sumOf { it.bytesPerSecond }
        val remaining = activeEntries
            .filter { it.totalBytes > it.bytesWritten }
            .sumOf { it.totalBytes - it.bytesWritten }
        _batch.value = BatchState(
            active = activeEntries.isNotEmpty(),
            completed = completed,
            total = ids.size,
            currentName = activeEntries.firstOrNull()?.name
                ?: batchEntries.firstOrNull()?.name.orEmpty(),
            fraction = fraction.coerceIn(0f, 1f),
            megabytesPerSecond = summedBps / (1024.0 * 1024.0),
            pausedCount = activeEntries.count { it.stage == DownloadStage.PAUSED },
            etaSeconds = if (summedBps > 0 && remaining > 0) remaining / summedBps else -1,
        )
    }

    private fun progressOf(entry: DownloadEntry) =
        VaultDownloader.Progress(
            bytesWritten = entry.bytesWritten,
            totalBytes = entry.totalBytes,
            fraction = entry.fraction,
            bytesPerSecond = entry.bytesPerSecond,
            fileName = entry.name,
            etaSeconds = entry.etaSeconds,
        )

}
