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
class UploadTracker(private val clock: () -> Long = System::currentTimeMillis) {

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

    /** Called from the upload thread for every chunk. */
    fun progress(id: Long, name: String, stage: UploadStage, fraction: Float, detail: String? = null) {
        change(id) { entry ->
            val moved = entry.stage != stage
            entry.copy(
                name = name.ifBlank { entry.name },
                stage = stage,
                fraction = fraction.coerceIn(0f, 1f),
                detail = detail,
                steps = if (moved) entry.steps + UploadStep(stage.label, clock()) else entry.steps,
            )
        }
    }

    /** A note that is not a stage change, e.g. "Waking the server". */
    fun note(id: Long, text: String) {
        change(id) { entry -> entry.copy(steps = entry.steps + UploadStep(text, clock())) }
    }

    fun succeed(id: Long) {
        change(id) { entry ->
            val now = clock()
            entry.copy(
                stage = UploadStage.DONE,
                fraction = 1f,
                finishedAtMillis = now,
                steps = entry.steps + UploadStep("Encrypted and stored", now),
            )
        }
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
    }

    /** User paused the transfer (engine gate closed; resumable). */
    fun paused(id: Long) {
        change(id) { entry ->
            val now = clock()
            entry.copy(
                stage = UploadStage.PAUSED,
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
    }

    /** Resets a terminal entry for another attempt (engine retry). */
    fun retried(id: Long) {
        change(id) { entry ->
            val now = clock()
            entry.copy(
                stage = UploadStage.QUEUED,
                fraction = 0f,
                finishedAtMillis = null,
                error = null,
                detail = null,
                steps = entry.steps + UploadStep("Retrying", now),
            )
        }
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
    }
}
