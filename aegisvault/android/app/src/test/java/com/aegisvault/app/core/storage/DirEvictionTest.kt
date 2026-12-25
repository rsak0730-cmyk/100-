package com.aegisvault.app.core.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Phase 2 budgets: every `cacheDir` directory the app owns is byte/age
 * capped. These pin the shared policy — age evicts regardless of size, size
 * evicts oldest-first, and the single newest file is never size-evicted
 * (deleting what was just written would thrash the path that produced it).
 */
class DirEvictionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val now = 1_700_000_000_000L
    private val dayMs = 24L * 60 * 60 * 1000

    private fun file(dir: File, name: String, size: Int, mtimeMs: Long): File {
        val f = File(dir, name)
        f.writeBytes(ByteArray(size))
        assertTrue("setLastModified failed for $name", f.setLastModified(mtimeMs))
        return f
    }

    @Test
    fun freshAndUnderCapKeepsEverything() {
        val dir = tmp.newFolder()
        file(dir, "a.jpg", 100, now - dayMs)
        file(dir, "b.jpg", 100, now)

        val evict = DirEviction.filesToEvict(dir, maxBytes = 1_000, maxAgeMs = 7 * dayMs, nowMs = now)

        assertTrue(evict.isEmpty())
    }

    @Test
    fun ageEvictsEvenTinyFiles() {
        val dir = tmp.newFolder()
        val old = file(dir, "old.jpg", 1, now - 8 * dayMs)
        file(dir, "fresh.jpg", 1, now)

        val evict = DirEviction.filesToEvict(dir, maxBytes = 1_000, maxAgeMs = 7 * dayMs, nowMs = now)

        assertEquals(listOf(old), evict)
    }

    @Test
    fun sizeEvictsOldestFirstUntilUnderCap() {
        val dir = tmp.newFolder()
        val a = file(dir, "a.jpg", 100, now - 3 * dayMs)
        val b = file(dir, "b.jpg", 100, now - 2 * dayMs)
        val c = file(dir, "c.jpg", 100, now - dayMs)

        val evict = DirEviction.filesToEvict(dir, maxBytes = 150, maxAgeMs = 7 * dayMs, nowMs = now)

        // 300 > 150: evict a (200 left, still over), evict b (100 left, fits).
        assertEquals(setOf(a, b), evict.toSet())
        assertTrue(c !in evict)
    }

    @Test
    fun newestFileSurvivesEvenWhenAloneOverCap() {
        val dir = tmp.newFolder()
        file(dir, "huge.jpg", 1_000, now)

        val evict = DirEviction.filesToEvict(dir, maxBytes = 10, maxAgeMs = 7 * dayMs, nowMs = now)

        assertTrue(evict.isEmpty())
    }

    @Test
    fun missingDirectoryReturnsEmpty() {
        val missing = File(tmp.root, "does-not-exist")
        assertTrue(DirEviction.filesToEvict(missing, 10, dayMs, now).isEmpty())
        assertTrue(DirEviction.staleFiles(missing, dayMs, now).isEmpty())
    }

    @Test
    fun subdirectoriesAreNotCountedOrTouched() {
        val dir = tmp.newFolder()
        file(dir, "top.jpg", 100, now)
        val sub = File(dir, "nested").apply { mkdir() }
        val nested = file(sub, "nested.jpg", 10_000, now - 30 * dayMs)

        val evict = DirEviction.filesToEvict(dir, maxBytes = 10_000, maxAgeMs = 7 * dayMs, nowMs = now)

        assertTrue(evict.isEmpty())
        assertTrue(nested.exists())
    }

    @Test
    fun staleFilesHonoursNameFilter() {
        val dir = tmp.newFolder()
        val part = file(dir, "track.enc.part", 50, now - 2 * dayMs)
        file(dir, "track.enc", 50, now - 2 * dayMs)

        val stale = DirEviction.staleFiles(dir, maxAgeMs = dayMs, nowMs = now) {
            it.endsWith(".part")
        }

        assertEquals(listOf(part), stale)
    }
}
