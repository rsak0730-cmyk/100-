package com.aegisvault.app.core.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Split planning for payloads above Telegram's 2 GB per-file ceiling.
 *
 * A mistake here is expensive rather than merely annoying: the parts are uploaded
 * separately, so an off-by-one in the offsets produces a file that decrypts
 * cleanly but is silently corrupt, and the user only finds out when the video
 * will not play. These tests pin the two invariants that prevent it:
 *
 *   1. the parts are contiguous and cover exactly `[0, sizeBytes)`
 *   2. the plan is stable, so a resumed upload produces the same boundaries
 */
class ChunkPlannerTest {

    private val gb = 1_000_000_000L

    @Test
    fun `a small file is a single part`() {
        val parts = ChunkPlanner.plan(1024)
        assertEquals(1, parts.size)
        assertEquals(0L, parts[0].offset)
        assertEquals(1024L, parts[0].length)
        assertFalse(ChunkPlanner.requiresSplit(1024))
    }

    @Test
    fun `a file exactly at the cap is not split`() {
        // The boundary is inclusive: 1.9 GB still fits in one upload.
        val size = ChunkPlanner.MAX_SINGLE_PART_BYTES
        val parts = ChunkPlanner.plan(size)
        assertEquals(1, parts.size)
        assertFalse(ChunkPlanner.requiresSplit(size))
    }

    @Test
    fun `one byte over the cap is split in two`() {
        val size = ChunkPlanner.MAX_SINGLE_PART_BYTES + 1
        val parts = ChunkPlanner.plan(size)
        assertEquals(2, parts.size)
        assertTrue(ChunkPlanner.requiresSplit(size))
        // Evenly divided, so neither part is a 1-byte runt. The bound is >=, not
        // >: an odd cap splits into ceil/floor halves and the floor half is
        // exactly cap/2.
        val half = ChunkPlanner.MAX_SINGLE_PART_BYTES / 2
        assertTrue("first part must be substantial", parts[0].length >= half)
        assertTrue("second part must be substantial", parts[1].length >= half)
    }

    @Test
    fun `parts are contiguous and cover the whole file`() {
        val size = 5 * gb
        val parts = ChunkPlanner.plan(size)

        var expectedOffset = 0L
        parts.forEachIndexed { index, part ->
            assertEquals("part $index index", index, part.index)
            assertEquals("part $index offset", expectedOffset, part.offset)
            assertTrue("part $index must be non-empty", part.length > 0)
            assertTrue(
                "part $index must fit Telegram's ceiling",
                part.length <= ChunkPlanner.MAX_SINGLE_PART_BYTES,
            )
            expectedOffset += part.length
        }
        assertEquals("parts must cover exactly the file", size, expectedOffset)
    }

    @Test
    fun `existing offsets plus lengths never overlap`() {
        val parts = ChunkPlanner.plan(7 * gb + 12345)
        parts.zipWithNext { a, b ->
            assertEquals("parts must abut", a.offset + a.length, b.offset)
        }
    }

    @Test
    fun `a 2 GB file needs exactly two parts`() {
        // 1.9 GB is the cap, so 2 GB is the smallest realistic split; the
        // boundary itself is covered by the test above.
        val parts = ChunkPlanner.plan(2 * gb)
        assertEquals(2, parts.size)
    }

    @Test
    fun `an exact multiple of the cap does not create a trailing empty part`() {
        // Ceiling division is easy to get wrong: size/max + 1 would yield a
        // third, zero-length part here.
        val parts = ChunkPlanner.plan(ChunkPlanner.MAX_SINGLE_PART_BYTES * 2)
        assertEquals(2, parts.size)
        parts.forEach { assertTrue("no empty parts", it.length > 0) }
    }

    @Test
    fun `planning is deterministic`() {
        // A resumed upload must reproduce the same boundaries, or the parts
        // already on Telegram would no longer reassemble.
        val first = ChunkPlanner.plan(4 * gb + 7)
        val second = ChunkPlanner.plan(4 * gb + 7)
        assertEquals(first, second)
    }

    @Test
    fun `only the first part reports isFirst`() {
        val parts = ChunkPlanner.plan(3 * gb)
        assertTrue(parts.first().isFirst)
        parts.drop(1).forEach { assertFalse(it.isFirst) }
    }

    @Test
    fun `an empty file is one empty part`() {
        val parts = ChunkPlanner.plan(0)
        assertEquals(1, parts.size)
        assertEquals(0L, parts[0].length)
    }

    @Test
    fun `labels are one-based for humans`() {
        // 4.2e9 needs ceil(4.2/1.9) = 3 parts, so the last index is really the
        // third one.
        val parts = ChunkPlanner.plan(4_200_000_000L)
        assertEquals(3, parts.size)
        assertEquals("part 1/3", ChunkPlanner.label(parts[0], parts.size))
        assertEquals("part 3/3", ChunkPlanner.label(parts[2], parts.size))
    }

    @Test
    fun `a custom cap is honoured, which is how the tests stay fast`() {
        val parts = ChunkPlanner.plan(100, maxPartBytes = 30)
        assertEquals(4, parts.size) // 25 bytes each
        assertEquals(100L, parts.sumOf { it.length })
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a negative size is rejected`() {
        ChunkPlanner.plan(-1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a non-positive cap is rejected`() {
        ChunkPlanner.plan(100, maxPartBytes = 0)
    }
}
