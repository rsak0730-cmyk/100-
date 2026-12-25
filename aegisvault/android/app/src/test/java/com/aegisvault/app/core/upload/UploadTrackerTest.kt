package com.aegisvault.app.core.upload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Speed/ETA sampling in [UploadTracker] (250 ms windows, EMA smoothing),
 * pause zeroing, history-sink delivery, and the display formatters.
 * A controllable clock keeps every sample deterministic.
 */
class UploadTrackerTest {

    private fun entry(tracker: UploadTracker, id: Long): UploadEntry =
        tracker.entries.value.first { it.id == id }

    @Test
    fun speedAndEtaComeFromByteSamples() {
        var now = 0L
        val tracker = UploadTracker(clock = { now })
        val id = tracker.begin("movie.mkv")

        tracker.progress(id, "movie.mkv", UploadStage.UPLOADING, 0f, bytesWritten = 0, totalBytes = 1_000_000)
        assertEquals(0L, entry(tracker, id).bytesPerSecond)

        now = 1_000L
        tracker.progress(id, "movie.mkv", UploadStage.UPLOADING, 0.1f, bytesWritten = 100_000, totalBytes = 1_000_000)
        var e = entry(tracker, id)
        assertEquals(100_000L, e.bytesWritten)
        assertEquals(1_000_000L, e.totalBytes)
        assertEquals("100 KB in 1 s is 100000 B/s", 100_000L, e.bytesPerSecond)
        assertEquals("900000 bytes left at 100000 B/s", 9L, e.etaSeconds)

        now = 2_000L
        tracker.progress(id, "movie.mkv", UploadStage.UPLOADING, 0.3f, bytesWritten = 300_000, totalBytes = 1_000_000)
        e = entry(tracker, id)
        // Instant 200000 B/s smoothed 2:1 -> (100000*2 + 200000)/3 = 133333.
        assertEquals(133_333L, e.bytesPerSecond)
        assertEquals(700_000L / 133_333L, e.etaSeconds)
    }

    @Test
    fun subWindowProgressDoesNotResample() {
        var now = 0L
        val tracker = UploadTracker(clock = { now })
        val id = tracker.begin("f")
        tracker.progress(id, "f", UploadStage.UPLOADING, 0f, bytesWritten = 0, totalBytes = 10_000)
        now = 1_000L
        tracker.progress(id, "f", UploadStage.UPLOADING, 0.5f, bytesWritten = 5_000, totalBytes = 10_000)
        val before = entry(tracker, id).bytesPerSecond
        now = 1_100L // only 100 ms since the last sample: window too small
        tracker.progress(id, "f", UploadStage.UPLOADING, 0.6f, bytesWritten = 6_000, totalBytes = 10_000)
        assertEquals(before, entry(tracker, id).bytesPerSecond)
    }

    @Test
    fun pauseZeroesRateAndRetryResetsSamples() {
        var now = 0L
        val tracker = UploadTracker(clock = { now })
        val id = tracker.begin("f")
        tracker.progress(id, "f", UploadStage.UPLOADING, 0f, bytesWritten = 0, totalBytes = 100_000)
        now = 1_000L
        tracker.progress(id, "f", UploadStage.UPLOADING, 0.5f, bytesWritten = 50_000, totalBytes = 100_000)
        assertTrue(entry(tracker, id).bytesPerSecond > 0)

        tracker.paused(id)
        var e = entry(tracker, id)
        assertEquals(0L, e.bytesPerSecond)
        assertEquals(0L, e.etaSeconds)

        tracker.cancelled(id)
        tracker.retried(id)
        e = entry(tracker, id)
        assertEquals(UploadStage.QUEUED, e.stage)
        assertEquals(0L, e.bytesWritten)
        assertEquals(0L, e.bytesPerSecond)
    }

    @Test
    fun terminalTransitionsReachHistorySinkOnce() {
        var now = 0L
        val sunk = mutableListOf<UploadEntry>()
        val tracker = UploadTracker(clock = { now }, historySink = { sunk += it })
        val ok = tracker.begin("ok.bin")
        val bad = tracker.begin("bad.bin")

        now = 5_000L
        tracker.succeed(ok, vaultItemId = "server-42")
        now = 6_000L
        tracker.fail(bad, "network down")

        assertEquals(2, sunk.size)
        assertEquals(UploadStage.DONE, sunk[0].stage)
        assertEquals("server-42", sunk[0].vaultItemId)
        assertEquals(UploadStage.FAILED, sunk[1].stage)
        assertEquals("network down", sunk[1].error)

        // A late cancel on a DONE entry must not double-record history.
        tracker.cancelled(ok)
        assertEquals(2, sunk.size)
        assertEquals(UploadStage.DONE, entry(tracker, ok).stage)
    }

    @Test
    fun restoreHistoryAdvancesIdCounter() {
        val tracker = UploadTracker(clock = { 0L })
        val restored = UploadEntry(
            id = 41,
            name = "old.iso",
            stage = UploadStage.DONE,
            fraction = 1f,
            startedAtMillis = 10,
            finishedAtMillis = 20,
        )
        tracker.restoreHistory(listOf(restored))
        assertEquals(41L, entry(tracker, 41).id)
        assertEquals("fresh entries must not collide with restored ids", 42L, tracker.begin("new.bin"))
    }

    @Test
    fun rateAndEtaFormatting() {
        assertEquals("", formatTransferRate(0))
        assertEquals("512 B/s", formatTransferRate(512))
        assertEquals("1.5 KB/s", formatTransferRate(1536))
        assertEquals("2.0 MB/s", formatTransferRate(2L * 1024 * 1024))

        assertEquals("", formatEta(0))
        assertEquals("", formatEta(-1))
        assertEquals("~45s left", formatEta(45))
        assertEquals("~3 min left", formatEta(180))
        assertEquals("~1 h 5 min left", formatEta(3900))
    }
}
