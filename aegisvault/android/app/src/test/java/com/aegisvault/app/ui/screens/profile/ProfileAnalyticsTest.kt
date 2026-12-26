package com.aegisvault.app.ui.screens.profile

import com.aegisvault.app.data.local.ItemAnalyticsRow
import com.aegisvault.app.data.local.TransferDirection
import com.aegisvault.app.data.local.TransferHistoryEntity
import com.aegisvault.app.data.local.TransferIntentEntity
import com.aegisvault.app.domain.model.VaultCategory
import com.aegisvault.app.ui.screens.profile.ProfileAnalytics.AnalyticsRange
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the measured-only contract of the profile analytics: split files
 * count once, original vs encrypted bytes never merge, trash is reported
 * separately, and empty history yields nulls (shown as "No data available"),
 * never fabricated zeroes-as-data.
 */
class ProfileAnalyticsTest {

    private val zone: ZoneId = ZoneId.of("UTC")

    private fun item(
        id: String,
        category: String = "PHOTOS",
        sizeBytes: Long,
        plainSizeBytes: Long? = null,
        totalPlainSizeBytes: Long? = null,
        folderId: String? = null,
        createdAt: Long = 1_000L,
        updatedAt: Long = 1_000L,
        isTrashed: Boolean = false,
        groupId: String? = null,
        partIndex: Int? = null,
        name: String = "file-$id",
        mime: String = "image/jpeg",
    ) = ItemAnalyticsRow(
        id = id,
        displayName = name,
        category = category,
        mimeType = mime,
        sizeBytes = sizeBytes,
        plainSizeBytes = plainSizeBytes,
        totalPlainSizeBytes = totalPlainSizeBytes,
        folderId = folderId,
        createdAt = createdAt,
        updatedAt = updatedAt,
        isTrashed = isTrashed,
        groupId = groupId,
        partIndex = partIndex,
    )

    @Test
    fun `whole files sum original and encrypted separately`() {
        val summary = ProfileAnalytics.summarizeStorage(
            rows = listOf(
                item("a", sizeBytes = 110, plainSizeBytes = 100),
                item("b", category = "VIDEOS", sizeBytes = 200, mime = "video/mp4"),
            ),
            folderNames = emptyMap(),
        )
        assertEquals(2, summary.logicalFileCount)
        assertEquals(300L, summary.originalBytes)
        assertEquals(310L, summary.encryptedBytes)
        val photos = summary.byCategory.single { it.category == VaultCategory.PHOTOS }
        assertEquals(1, photos.fileCount)
        assertEquals(100L, photos.originalBytes)
        assertEquals(110L, photos.encryptedBytes)
    }

    @Test
    fun `split parts fold into one logical file with the true original size`() {
        val summary = ProfileAnalytics.summarizeStorage(
            rows = listOf(
                item("p0", sizeBytes = 60, plainSizeBytes = 50, totalPlainSizeBytes = 120,
                    groupId = "g1", partIndex = 0),
                item("p1", sizeBytes = 60, plainSizeBytes = 50, totalPlainSizeBytes = 120,
                    groupId = "g1", partIndex = 1),
                item("p2", sizeBytes = 30, plainSizeBytes = 20, totalPlainSizeBytes = 120,
                    groupId = "g1", partIndex = 2, name = ""),
            ),
            folderNames = emptyMap(),
        )
        assertEquals(1, summary.logicalFileCount)
        assertEquals(120L, summary.originalBytes)
        assertEquals(150L, summary.encryptedBytes)
        assertEquals("file-p0", summary.largest.single().displayName)
    }

    @Test
    fun `split parts without a recorded whole size sum their segments`() {
        val summary = ProfileAnalytics.summarizeStorage(
            rows = listOf(
                item("p0", sizeBytes = 55, plainSizeBytes = 50, groupId = "g", partIndex = 0),
                item("p1", sizeBytes = 55, plainSizeBytes = 50, groupId = "g", partIndex = 1),
            ),
            folderNames = emptyMap(),
        )
        assertEquals(100L, summary.originalBytes)
    }

    @Test
    fun `trash is counted apart from active storage`() {
        val summary = ProfileAnalytics.summarizeStorage(
            rows = listOf(
                item("keep", sizeBytes = 10, plainSizeBytes = 10),
                item("gone", sizeBytes = 999, plainSizeBytes = 900, isTrashed = true),
            ),
            folderNames = emptyMap(),
        )
        assertEquals(1, summary.logicalFileCount)
        assertEquals(10L, summary.originalBytes)
        assertEquals(1, summary.trashFileCount)
        assertEquals(900L, summary.trashOriginalBytes)
        assertEquals(999L, summary.trashEncryptedBytes)
        assertTrue(summary.byCategory.none { it.originalBytes == 900L })
    }

    @Test
    fun `folders roll up with root and unknown handling`() {
        val summary = ProfileAnalytics.summarizeStorage(
            rows = listOf(
                item("a", sizeBytes = 10, plainSizeBytes = 10, folderId = "f1"),
                item("b", sizeBytes = 20, plainSizeBytes = 20),
                item("c", sizeBytes = 30, plainSizeBytes = 30, folderId = "missing"),
            ),
            folderNames = mapOf("f1" to "Family"),
        )
        val byId = summary.byFolder.associateBy { it.folderId }
        assertEquals("Family", byId.getValue("f1").folderName)
        assertEquals("Root", byId.getValue(null).folderName)
        assertEquals("Unknown folder", byId.getValue("missing").folderName)
        assertEquals(3, summary.byFolder.size)
    }

    @Test
    fun `largest and recent lists order by the right keys`() {
        val summary = ProfileAnalytics.summarizeStorage(
            rows = listOf(
                item("old-big", sizeBytes = 500, plainSizeBytes = 500, createdAt = 100, updatedAt = 900),
                item("new-small", sizeBytes = 10, plainSizeBytes = 10, createdAt = 900, updatedAt = 100),
            ),
            folderNames = emptyMap(),
        )
        assertEquals("file-old-big", summary.largest.first().displayName)
        assertEquals("file-new-small", summary.recentUploaded.first().displayName)
        assertEquals(900L, summary.recentUploaded.first().atMs)
        assertEquals("file-old-big", summary.recentModified.first().displayName)
        assertEquals(900L, summary.recentModified.first().atMs)
    }

    @Test
    fun `empty vault summarizes to honest zeroes`() {
        val summary = ProfileAnalytics.summarizeStorage(emptyList(), emptyMap())
        assertEquals(0, summary.logicalFileCount)
        assertEquals(0L, summary.originalBytes)
        assertTrue(summary.byCategory.isEmpty())
        assertTrue(summary.largest.isEmpty())
    }

    // --- transfers -----------------------------------------------------------

    private fun transfer(
        direction: String,
        stage: String,
        bytesWritten: Long,
        startedAt: Long,
        finishedAt: Long = startedAt,
        vaultItemId: String? = null,
    ) = TransferHistoryEntity(
        direction = direction,
        stage = stage,
        displayName = "f",
        vaultItemId = vaultItemId,
        sizeBytes = bytesWritten,
        bytesWritten = bytesWritten,
        startedAt = startedAt,
        finishedAt = finishedAt,
    )

    private fun dayStart(iso: String): Long =
        LocalDate.parse(iso).atStartOfDay(zone).toInstant().toEpochMilli()

    @Test
    fun `transfer summary counts stages, bytes and measured speeds only`() {
        val t0 = dayStart("2026-12-20") + 3_600_000L
        val summary = ProfileAnalytics.summarizeTransfers(
            history = listOf(
                // 10 MB in 10 s = 1_000_000 B/s (successful upload)
                transfer(TransferDirection.UPLOAD, "DONE", 10_000_000L, t0, t0 + 10_000L, "up1"),
                // 5 MB in 2 s = 2_500_000 B/s (successful download, the peak)
                transfer(TransferDirection.DOWNLOAD, "DONE", 5_000_000L, t0 + 20_000L, t0 + 22_000L, "dl1"),
                transfer(TransferDirection.UPLOAD, "FAILED", 123L, t0 + 30_000L),
                transfer(TransferDirection.UPLOAD, "DUPLICATE", 0L, t0 + 40_000L),
                transfer(TransferDirection.DOWNLOAD, "CANCELLED", 500L, t0 + 50_000L),
                // Outside the window: must not leak into any metric.
                transfer(TransferDirection.UPLOAD, "DONE", 777L, t0 - 86_400_000L),
            ),
            intents = listOf(
                TransferIntentEntity("UP:u1", TransferDirection.UPLOAD, uriString = "u1",
                    displayName = "q", sizeBytes = 1, enqueuedAt = t0),
                TransferIntentEntity("DL:d1", TransferDirection.DOWNLOAD, vaultItemId = "d1",
                    displayName = "q", sizeBytes = 1, resumeData = "r", enqueuedAt = t0),
            ),
            categoryByItemId = mapOf(
                "up1" to VaultCategory.PHOTOS,
                "dl1" to VaultCategory.VIDEOS,
            ),
            rangeStartMs = dayStart("2026-12-20"),
            rangeEndExclusiveMs = dayStart("2026-12-27"),
            zone = zone,
        )
        assertTrue(summary.hasData)
        assertEquals(10_000_123L, summary.uploadedBytes)
        assertEquals(5_000_500L, summary.downloadedBytes)
        assertEquals(2, summary.succeeded)
        assertEquals(1, summary.failed)
        assertEquals(1, summary.duplicates)
        assertEquals(1, summary.cancelled)
        assertEquals(2f / 3f, summary.successRate!!, 0.0001f)
        assertEquals(1_750_000L, summary.avgSpeedBps)
        assertEquals(2_500_000L, summary.peakSpeedBps)
        assertEquals(1, summary.queuedUploads)
        assertEquals(1, summary.queuedDownloads)
        assertEquals(1, summary.queuedWithResumeData)
        // Daily buckets across the 7-day window, zero-filled.
        assertEquals(7, summary.buckets.size)
        // Partial bytes from the FAILED/CANCELLED rows are measured transfers too.
        assertEquals(10_000_123L, summary.buckets.first().uploadedBytes)
        assertEquals(5_000_500L, summary.buckets.first().downloadedBytes)
        assertEquals(5, summary.buckets.first().transfers)
        assertEquals(0, summary.buckets.last().transfers)
        // Category join: known ids resolve, the rest land in Unknown (null).
        val photos = summary.byCategory.single { it.category == VaultCategory.PHOTOS }
        assertEquals(1, photos.uploads)
        assertEquals(10_000_000L, photos.uploadedBytes)
        val unknown = summary.byCategory.single { it.category == null }
        assertEquals(2, unknown.uploads) // FAILED + DUPLICATE uploads have no item id
    }

    @Test
    fun `empty transfer history reports no data, not zeroes-as-data`() {
        val summary = ProfileAnalytics.summarizeTransfers(
            history = emptyList(),
            intents = emptyList(),
            categoryByItemId = emptyMap(),
            rangeStartMs = dayStart("2026-12-20"),
            rangeEndExclusiveMs = dayStart("2026-12-27"),
            zone = zone,
        )
        assertTrue(!summary.hasData)
        assertNull(summary.successRate)
        assertNull(summary.avgSpeedBps)
        assertNull(summary.peakSpeedBps)
        assertEquals(0L, summary.uploadedBytes)
        assertEquals(7, summary.buckets.size)
        assertEquals(0, summary.buckets.sumOf { it.transfers })
    }

    @Test
    fun `range bounds cover whole local days`() {
        val now = dayStart("2026-12-26") + 12 * 3_600_000L
        val (weekStart, weekEnd) = ProfileAnalytics.rangeBounds(AnalyticsRange.WEEK, now, zone)
        assertEquals(dayStart("2026-12-20"), weekStart)
        assertEquals(dayStart("2026-12-27"), weekEnd)

        val (dayStartMs, dayEnd) = ProfileAnalytics.rangeBounds(AnalyticsRange.DAY, now, zone)
        assertEquals(dayStart("2026-12-26"), dayStartMs)
        assertEquals(dayStart("2026-12-27"), dayEnd)

        val (customStart, customEnd) = ProfileAnalytics.rangeBounds(
            AnalyticsRange.CUSTOM, now, zone,
            customStartMs = dayStart("2026-12-01"),
            customEndMs = dayStart("2026-12-03"),
        )
        assertEquals(dayStart("2026-12-01"), customStart)
        assertEquals(dayStart("2026-12-04"), customEnd)

        assertEquals(AnalyticsRange.WEEK, ProfileAnalytics.rangeFromName("bogus"))
        assertEquals(AnalyticsRange.YEAR, ProfileAnalytics.rangeFromName("YEAR"))
    }
}
