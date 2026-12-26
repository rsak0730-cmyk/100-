package com.aegisvault.app.ui.screens.profile

import com.aegisvault.app.data.local.ItemAnalyticsRow
import com.aegisvault.app.data.local.TransferDirection
import com.aegisvault.app.data.local.TransferHistoryEntity
import com.aegisvault.app.data.local.TransferIntentEntity
import com.aegisvault.app.domain.model.VaultCategory
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Pure, measured-only analytics for the Profile dashboard.
 *
 * Storage numbers come from the vault_items projection (ciphertext sizes
 * plus per-segment plaintext sizes recorded at upload). Three distinct
 * quantities are kept separate throughout, never conflated:
 *  - **original bytes**: whole-file plaintext size (display/storage truth);
 *  - **encrypted bytes**: stored ciphertext size, i.e. what Telegram holds
 *    for the blob (thumbnails excluded — their size is not recorded per row);
 *  - split uploads are grouped into ONE logical file so parts never inflate
 *    file counts or duplicate the original size.
 *
 * Transfer numbers come from transfer_history rows recorded by the app's
 * own trackers. Speeds are derived only from finished transfers with a
 * positive duration and measured bytes; when history is empty every metric
 * reports "no data" (nulls) instead of inventing values.
 */
object ProfileAnalytics {

    // --- storage ---------------------------------------------------------

    data class CategoryStat(
        val category: VaultCategory,
        val fileCount: Int,
        val originalBytes: Long,
        val encryptedBytes: Long,
    )

    data class FolderStat(
        val folderId: String?,
        val folderName: String,
        val fileCount: Int,
        val originalBytes: Long,
        val encryptedBytes: Long,
    )

    data class FileStat(
        val displayName: String,
        val originalBytes: Long,
        val encryptedBytes: Long,
        val category: VaultCategory,
        val atMs: Long,
    )

    data class StorageSummary(
        val logicalFileCount: Int,
        val originalBytes: Long,
        val encryptedBytes: Long,
        val trashFileCount: Int,
        val trashOriginalBytes: Long,
        val trashEncryptedBytes: Long,
        val byCategory: List<CategoryStat>,
        val byFolder: List<FolderStat>,
        val largest: List<FileStat>,
        val recentUploaded: List<FileStat>,
        val recentModified: List<FileStat>,
    )

    /** One logical file after split parts are folded together. */
    private data class LogicalFile(
        val name: String,
        val category: VaultCategory,
        val folderId: String?,
        val originalBytes: Long,
        val encryptedBytes: Long,
        val trashed: Boolean,
        val createdAt: Long,
        val updatedAt: Long,
    )

    fun summarizeStorage(
        rows: List<ItemAnalyticsRow>,
        folderNames: Map<String, String>,
    ): StorageSummary {
        val logical = rows.groupBy { it.groupId ?: it.id }.values.map { parts ->
            val representative = parts.firstOrNull { it.partIndex == 0 } ?: parts.first()
            val segmentPlainSum = parts.sumOf { it.plainSizeBytes ?: it.sizeBytes }
            LogicalFile(
                name = parts.firstOrNull { it.displayName.isNotBlank() }?.displayName
                    ?: representative.displayName.takeIf { it.isNotBlank() }
                    ?: "Untitled",
                category = VaultCategory.fromWire(representative.category),
                folderId = representative.folderId,
                // Whole-file plaintext recorded at upload wins; otherwise sum
                // the segments (complete groups sum to the original size).
                originalBytes = representative.totalPlainSizeBytes ?: segmentPlainSum,
                encryptedBytes = parts.sumOf { it.sizeBytes },
                trashed = representative.isTrashed,
                createdAt = representative.createdAt,
                updatedAt = representative.updatedAt,
            )
        }

        val active = logical.filter { !it.trashed }
        val trash = logical.filter { it.trashed }

        val byCategory = active.groupBy { it.category }.entries
            .map { (category, files) ->
                CategoryStat(
                    category = category,
                    fileCount = files.size,
                    originalBytes = files.sumOf { it.originalBytes },
                    encryptedBytes = files.sumOf { it.encryptedBytes },
                )
            }
            .sortedByDescending { it.encryptedBytes }

        val byFolder = active.groupBy { it.folderId }.entries
            .map { (folderId, files) ->
                FolderStat(
                    folderId = folderId,
                    folderName = when {
                        folderId == null -> "Root"
                        else -> folderNames[folderId] ?: "Unknown folder"
                    },
                    fileCount = files.size,
                    originalBytes = files.sumOf { it.originalBytes },
                    encryptedBytes = files.sumOf { it.encryptedBytes },
                )
            }
            .sortedByDescending { it.encryptedBytes }

        return StorageSummary(
            logicalFileCount = active.size,
            originalBytes = active.sumOf { it.originalBytes },
            encryptedBytes = active.sumOf { it.encryptedBytes },
            trashFileCount = trash.size,
            trashOriginalBytes = trash.sumOf { it.originalBytes },
            trashEncryptedBytes = trash.sumOf { it.encryptedBytes },
            byCategory = byCategory,
            byFolder = byFolder,
            largest = active.sortedByDescending { it.originalBytes }.take(5)
                .map { FileStat(it.name, it.originalBytes, it.encryptedBytes, it.category, it.createdAt) },
            recentUploaded = active.sortedByDescending { it.createdAt }.take(5)
                .map { FileStat(it.name, it.originalBytes, it.encryptedBytes, it.category, it.createdAt) },
            recentModified = active.sortedByDescending { it.updatedAt }.take(5)
                .map { FileStat(it.name, it.originalBytes, it.encryptedBytes, it.category, it.updatedAt) },
        )
    }

    // --- transfers ---------------------------------------------------------

    data class TransferBucket(
        val label: String,
        val startMs: Long,
        val uploadedBytes: Long,
        val downloadedBytes: Long,
        val transfers: Int,
    )

    data class TransferCategoryStat(
        /** Null = transfers whose file is no longer in the vault (unknown). */
        val category: VaultCategory?,
        val uploads: Int,
        val downloads: Int,
        val uploadedBytes: Long,
        val downloadedBytes: Long,
    )

    data class TransferSummary(
        /** False when the selected range contains no measured transfers. */
        val hasData: Boolean,
        val uploadedBytes: Long,
        val downloadedBytes: Long,
        val succeeded: Int,
        val failed: Int,
        val duplicates: Int,
        val cancelled: Int,
        /** DONE / (DONE + FAILED); null when nothing finished either way. */
        val successRate: Float?,
        /** Mean speed of successful measured transfers, bytes/second. */
        val avgSpeedBps: Long?,
        /** Fastest successful measured transfer, bytes/second. */
        val peakSpeedBps: Long?,
        val buckets: List<TransferBucket>,
        val byCategory: List<TransferCategoryStat>,
        val queuedUploads: Int,
        val queuedDownloads: Int,
        val queuedWithResumeData: Int,
    )

    fun summarizeTransfers(
        history: List<TransferHistoryEntity>,
        intents: List<TransferIntentEntity>,
        categoryByItemId: Map<String, VaultCategory>,
        rangeStartMs: Long,
        rangeEndExclusiveMs: Long,
        zone: ZoneId,
    ): TransferSummary {
        val rows = history.filter { it.startedAt in rangeStartMs until rangeEndExclusiveMs }

        var uploaded = 0L
        var downloaded = 0L
        var succeeded = 0
        var failed = 0
        var duplicates = 0
        var cancelled = 0
        val speeds = mutableListOf<Long>()
        val categoryAcc = mutableMapOf<VaultCategory?, MutableList<TransferHistoryEntity>>()

        for (row in rows) {
            val isUpload = row.direction == TransferDirection.UPLOAD
            if (isUpload) uploaded += row.bytesWritten else downloaded += row.bytesWritten
            when (row.stage) {
                "DONE" -> {
                    succeeded += 1
                    val durationMs = row.finishedAt - row.startedAt
                    if (durationMs > 0 && row.bytesWritten > 0) {
                        speeds += row.bytesWritten * 1000L / durationMs
                    }
                }
                "FAILED" -> failed += 1
                "DUPLICATE" -> duplicates += 1
                "CANCELLED" -> cancelled += 1
            }
            val category = row.vaultItemId?.let { categoryByItemId[it] }
            categoryAcc.getOrPut(category) { mutableListOf() } += row
        }

        val finished = succeeded + failed
        return TransferSummary(
            hasData = rows.isNotEmpty(),
            uploadedBytes = uploaded,
            downloadedBytes = downloaded,
            succeeded = succeeded,
            failed = failed,
            duplicates = duplicates,
            cancelled = cancelled,
            successRate = if (finished == 0) null else succeeded.toFloat() / finished.toFloat(),
            avgSpeedBps = speeds.takeIf { it.isNotEmpty() }?.average()?.toLong(),
            peakSpeedBps = speeds.maxOrNull(),
            buckets = buildBuckets(rows, rangeStartMs, rangeEndExclusiveMs, zone),
            byCategory = categoryAcc.entries.map { (category, list) ->
                TransferCategoryStat(
                    category = category,
                    uploads = list.count { it.direction == TransferDirection.UPLOAD },
                    downloads = list.count { it.direction == TransferDirection.DOWNLOAD },
                    uploadedBytes = list.filter { it.direction == TransferDirection.UPLOAD }
                        .sumOf { it.bytesWritten },
                    downloadedBytes = list.filter { it.direction == TransferDirection.DOWNLOAD }
                        .sumOf { it.bytesWritten },
                )
            }.sortedByDescending { it.uploadedBytes + it.downloadedBytes },
            queuedUploads = intents.count { it.direction == TransferDirection.UPLOAD },
            queuedDownloads = intents.count { it.direction == TransferDirection.DOWNLOAD },
            queuedWithResumeData = intents.count { it.resumeData != null },
        )
    }

    private val dayLabel: DateTimeFormatter =
        DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val hourLabel: DateTimeFormatter =
        DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
    private val monthLabel: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MMM yy", Locale.ENGLISH)

    /**
     * Buckets sized to the range: hourly up to 2 days, daily to ~3 months,
     * weekly to a year, monthly beyond. Every bucket in the range is
     * emitted (zero-filled) so the chart axis is honest about gaps.
     */
    private fun buildBuckets(
        rows: List<TransferHistoryEntity>,
        startMs: Long,
        endExclusiveMs: Long,
        zone: ZoneId,
    ): List<TransferBucket> {
        if (endExclusiveMs <= startMs) return emptyList()
        val spanDays = (endExclusiveMs - startMs).toDouble() / 86_400_000.0
        val stepMs: Long
        val labelOf: (Long) -> String
        when {
            spanDays <= 2.0 -> {
                stepMs = 3_600_000L
                labelOf = { at -> hourLabel.format(Instant.ofEpochMilli(at).atZone(zone)) }
            }
            spanDays <= 92.0 -> {
                stepMs = 86_400_000L
                labelOf = { at -> dayLabel.format(Instant.ofEpochMilli(at).atZone(zone)) }
            }
            spanDays <= 366.0 -> {
                stepMs = 7L * 86_400_000L
                labelOf = { at -> dayLabel.format(Instant.ofEpochMilli(at).atZone(zone)) }
            }
            else -> {
                // Monthly buckets cannot use a fixed ms step; handled below.
                return monthlyBuckets(rows, startMs, endExclusiveMs, zone)
            }
        }
        val starts = generateSequence(startMs) { it + stepMs }
            .takeWhile { it < endExclusiveMs }.toList()
        return starts.map { bucketStart ->
            val inBucket = rows.filter { it.startedAt in bucketStart until bucketStart + stepMs }
            TransferBucket(
                label = labelOf(bucketStart),
                startMs = bucketStart,
                uploadedBytes = inBucket.filter { it.direction == TransferDirection.UPLOAD }
                    .sumOf { it.bytesWritten },
                downloadedBytes = inBucket.filter { it.direction == TransferDirection.DOWNLOAD }
                    .sumOf { it.bytesWritten },
                transfers = inBucket.size,
            )
        }
    }

    private fun monthlyBuckets(
        rows: List<TransferHistoryEntity>,
        startMs: Long,
        endExclusiveMs: Long,
        zone: ZoneId,
    ): List<TransferBucket> {
        val startDate = Instant.ofEpochMilli(startMs).atZone(zone).toLocalDate().withDayOfMonth(1)
        val endDate = Instant.ofEpochMilli(endExclusiveMs).atZone(zone).toLocalDate().withDayOfMonth(1)
        val starts = generateSequence(startDate) { it.plusMonths(1) }
            .takeWhile { !it.isAfter(endDate) }.toList()
        return starts.map { first ->
            val from = first.atStartOfDay(zone).toInstant().toEpochMilli()
            val until = first.plusMonths(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val inBucket = rows.filter { it.startedAt in from until until }
            TransferBucket(
                label = monthLabel.format(first),
                startMs = from,
                uploadedBytes = inBucket.filter { it.direction == TransferDirection.UPLOAD }
                    .sumOf { it.bytesWritten },
                downloadedBytes = inBucket.filter { it.direction == TransferDirection.DOWNLOAD }
                    .sumOf { it.bytesWritten },
                transfers = inBucket.size,
            )
        }
    }

    // --- ranges --------------------------------------------------------------

    enum class AnalyticsRange { DAY, WEEK, MONTH, YEAR, CUSTOM }

    /**
     * [startMs, endExclusiveMs) for a preset range ending "tomorrow at
     * midnight" in [zone] (so today is always fully included), or the custom
     * day range [customStartMs .. customEndMs] inclusive of both days.
     */
    fun rangeBounds(
        range: AnalyticsRange,
        nowMs: Long,
        zone: ZoneId,
        customStartMs: Long? = null,
        customEndMs: Long? = null,
    ): Pair<Long, Long> {
        val today: LocalDate = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        fun dayStart(date: LocalDate): Long =
            date.atStartOfDay(zone).toInstant().toEpochMilli()
        val endExclusive = dayStart(today.plusDays(1))
        return when (range) {
            AnalyticsRange.DAY -> dayStart(today) to endExclusive
            AnalyticsRange.WEEK -> dayStart(today.minusDays(6)) to endExclusive
            AnalyticsRange.MONTH -> dayStart(today.minusDays(29)) to endExclusive
            AnalyticsRange.YEAR -> dayStart(today.minusDays(364)) to endExclusive
            AnalyticsRange.CUSTOM -> {
                val startDate = customStartMs?.let {
                    Instant.ofEpochMilli(it).atZone(zone).toLocalDate()
                } ?: today
                val endDate = customEndMs?.let {
                    Instant.ofEpochMilli(it).atZone(zone).toLocalDate()
                } ?: today
                val lo = minOf(startDate, endDate)
                val hi = maxOf(startDate, endDate)
                dayStart(lo) to dayStart(hi.plusDays(1))
            }
        }
    }

    fun rangeFromName(name: String?): AnalyticsRange =
        AnalyticsRange.entries.firstOrNull { it.name == name } ?: AnalyticsRange.WEEK
}
