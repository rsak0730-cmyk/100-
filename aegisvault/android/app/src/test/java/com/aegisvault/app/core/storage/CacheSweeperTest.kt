package com.aegisvault.app.core.storage

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Phase 2 startup sweeper: process death is exactly when plaintext spools
 * get stranded (per-operation `finally` cleanup never runs), so one pass at
 * startup removes dead spool contents and re-enforces every cache budget —
 * while leaving directories owned by other lifecycles (the drive watcher's
 * pending ingests, Room-tracked media-cache ciphertext) untouched.
 */
class CacheSweeperTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val now = 1_700_000_000_000L
    private val dayMs = 24L * 60 * 60 * 1000
    private val minuteMs = 60_000L

    private fun entry(cacheDir: File, path: String, size: Int = 100, mtimeMs: Long): File {
        val f = File(cacheDir, path)
        f.parentFile?.mkdirs()
        f.writeBytes(ByteArray(size))
        assertTrue("setLastModified failed for $path", f.setLastModified(mtimeMs))
        return f
    }

    private fun sweeper(cacheDir: File) = CacheSweeper(
        cacheDir = cacheDir,
        clock = { now },
        artworkMaxBytes = 250,
        transientMaxAgeMs = dayMs,
        spoolGraceMs = minuteMs,
    )

    @Test
    fun startupSweepRemovesDeadSpoolsAndBoundsCaches() {
        val cacheDir = tmp.newFolder("cache")

        // Spool dirs: contents are dead at startup (grace = 1 minute here).
        val staleUpload = entry(cacheDir, "uploads/old.bin", mtimeMs = now - 10 * minuteMs)
        val freshUpload = entry(cacheDir, "uploads/fresh.bin", mtimeMs = now)
        val stalePdf = entry(cacheDir, "pdf_scratch/page-1.pdf", mtimeMs = now - 10 * minuteMs)

        // Artwork over the 250-byte test cap: oldest goes, newer two stay.
        val artA = entry(cacheDir, "artwork/a.jpg", mtimeMs = now - 3 * dayMs)
        val artB = entry(cacheDir, "artwork/b.jpg", mtimeMs = now - 2 * dayMs)
        val artC = entry(cacheDir, "artwork/c.jpg", mtimeMs = now - dayMs)

        // Media cache: only crashed-put `.part` temps are swept; the
        // Room-tracked ciphertext entries belong to LruMediaCache.
        val partTemp = entry(cacheDir, "vault_media_cache/track.enc.part", mtimeMs = now - 2 * dayMs)
        val encEntry = entry(cacheDir, "vault_media_cache/track.enc", mtimeMs = now - 2 * dayMs)

        // Drive ingests are user data owned by IncomingFileWatcher — the
        // sweeper must never touch them, however old.
        val incoming = entry(cacheDir, "incoming_drive/pending.bin", mtimeMs = now - 30 * dayMs)

        // Root strays: raw intruder capture + settings test originals.
        val intruder = entry(cacheDir, "intruder-42.jpg", mtimeMs = now - 2 * dayMs)
        val testFile = entry(cacheDir, "aegis-test-1.txt", mtimeMs = now - 2 * dayMs)
        val keeper = entry(cacheDir, "keep.txt", mtimeMs = now - 2 * dayMs)

        val report = runBlocking { sweeper(cacheDir).sweepStartup() }

        // Deleted: staleUpload, stalePdf, artA, partTemp, intruder, testFile.
        assertFalse(staleUpload.exists())
        assertFalse(stalePdf.exists())
        assertFalse(artA.exists())
        assertFalse(partTemp.exists())
        assertFalse(intruder.exists())
        assertFalse(testFile.exists())

        // Kept: everything still owned by a live lifecycle.
        assertTrue(freshUpload.exists())
        assertTrue(artB.exists())
        assertTrue(artC.exists())
        assertTrue(encEntry.exists())
        assertTrue(incoming.exists())
        assertTrue(keeper.exists())

        assertEquals(6, report.filesDeleted)
        assertEquals(600L, report.bytesDeleted)
        assertEquals(
            setOf(
                "uploads",
                "pdf_scratch",
                "artwork",
                "vault_media_cache/*.part",
                "intruder-*.jpg",
                "aegis-test-*.txt",
            ),
            report.byDir.keys,
        )
    }

    @Test
    fun sweepOnEmptyCacheDirIsANoOpAndCreatesNothing() {
        val cacheDir = tmp.newFolder("cache")

        val first = runBlocking { sweeper(cacheDir).sweepStartup() }
        val second = runBlocking { sweeper(cacheDir).sweepStartup() }

        assertEquals(0, first.filesDeleted)
        assertEquals(0, second.filesDeleted)
        assertTrue(cacheDir.listFiles().isNullOrEmpty())
    }
}
