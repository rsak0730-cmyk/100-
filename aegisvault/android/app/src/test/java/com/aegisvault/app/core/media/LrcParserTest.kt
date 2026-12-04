package com.aegisvault.app.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * LRC parsing and lookup tests.
 *
 * The interesting cases are the ones real `.lrc` files actually contain: multiple
 * timestamps on one line (used for repeated choruses), mixed centisecond and
 * millisecond precision, and the `[offset:]` tag that shifts everything. The
 * parser is also required never to throw, since a lyric sheet comes from the same
 * untrusted place as the audio.
 */
class LrcParserTest {

    @Test
    fun `parses simple timestamps`() {
        val lyrics = LrcParser.parse(
            """
            [00:12.00]First line
            [00:15.50]Second line
            """.trimIndent(),
        )
        assertEquals(2, lyrics.lines.size)
        assertEquals(12_000L, lyrics.lines[0].timeMs)
        assertEquals("First line", lyrics.lines[0].text)
        assertEquals(15_500L, lyrics.lines[1].timeMs)
    }

    @Test
    fun `centiseconds and milliseconds both scale correctly`() {
        val lyrics = LrcParser.parse(
            """
            [00:01.5]Half
            [00:01.05]Five hundredths
            [00:01.005]Five thousandths
            """.trimIndent(),
        )
        // One digit is tenths, two is hundredths, three is thousandths.
        // The result is sorted by time, so 1.005s comes first even though it is
        // last in the file.
        assertEquals(1_005L, lyrics.lines[0].timeMs)
        assertEquals(1_050L, lyrics.lines[1].timeMs)
        assertEquals(1_500L, lyrics.lines[2].timeMs)
    }

    @Test
    fun `a line with several timestamps becomes several entries`() {
        val lyrics = LrcParser.parse(
            """
            [00:10.00][01:30.00]Chorus
            """.trimIndent(),
        )
        assertEquals(2, lyrics.lines.size)
        assertEquals(10_000L, lyrics.lines[0].timeMs)
        assertEquals(90_000L, lyrics.lines[1].timeMs)
        assertEquals("Chorus", lyrics.lines[0].text)
        assertEquals("Chorus", lyrics.lines[1].text)
    }

    @Test
    fun `metadata tags are read and never parsed as lyrics`() {
        val lyrics = LrcParser.parse(
            """
            [ar:The Artist]
            [ti:The Title]
            [al:The Album]
            [00:01.00]A lyric
            """.trimIndent(),
        )
        assertEquals("The Artist", lyrics.artist)
        assertEquals("The Title", lyrics.title)
        assertEquals("The Album", lyrics.album)
        // The critical assertion: four input lines, exactly one lyric.
        assertEquals(1, lyrics.lines.size)
        assertEquals("A lyric", lyrics.lines[0].text)
    }

    @Test
    fun `offset shifts every timestamp`() {
        val lyrics = LrcParser.parse(
            """
            [offset:500]
            [00:01.00]Shifted
            """.trimIndent(),
        )
        assertEquals(500L, lyrics.offsetMs)
        assertEquals(1_500L, lyrics.lines[0].timeMs)
    }

    @Test
    fun `out of order lines are sorted`() {
        val lyrics = LrcParser.parse(
            """
            [00:30.00]Later
            [00:10.00]Earlier
            """.trimIndent(),
        )
        assertEquals("Earlier", lyrics.lines[0].text)
        assertEquals("Later", lyrics.lines[1].text)
    }

    @Test
    fun `untimed lines are dropped, not pinned to zero`() {
        val lyrics = LrcParser.parse(
            """
            Just some plain text
            [00:05.00]Timed
            """.trimIndent(),
        )
        assertEquals(1, lyrics.lines.size)
        assertEquals(5_000L, lyrics.lines[0].timeMs)
    }

    @Test
    fun `garbage input yields an empty sheet instead of throwing`() {
        val lyrics = LrcParser.parse("][][[[:::]nonsense\u0000\u0001")
        assertTrue(lyrics.isEmpty)
    }

    @Test
    fun `empty input is empty`() {
        assertTrue(LrcParser.parse("").isEmpty)
    }

    // ------------------------------------------------------------------
    // indexAt
    // ------------------------------------------------------------------

    @Test
    fun `indexAt returns minus one before the first line`() {
        val lyrics = LrcParser.parse("[00:05.00]First")
        assertEquals(-1, lyrics.indexAt(0))
        assertEquals(-1, lyrics.indexAt(4_999))
    }

    @Test
    fun `indexAt returns the line whose time has passed`() {
        val lyrics = LrcParser.parse(
            """
            [00:05.00]First
            [00:10.00]Second
            [00:15.00]Third
            """.trimIndent(),
        )
        assertEquals(0, lyrics.indexAt(5_000))
        assertEquals(0, lyrics.indexAt(9_999))
        assertEquals(1, lyrics.indexAt(10_000))
        assertEquals(1, lyrics.indexAt(14_999))
        assertEquals(2, lyrics.indexAt(15_000))
        // Past the end stays on the last line rather than going -1.
        assertEquals(2, lyrics.indexAt(999_999))
    }

    @Test
    fun `indexAt on an empty sheet is minus one`() {
        assertEquals(-1, LrcParser.parse("").indexAt(1_000))
    }

    // ------------------------------------------------------------------
    // findFor
    // ------------------------------------------------------------------

    @Test
    fun `findFor locates a sibling lrc file`() {
        val dir = java.nio.file.Files.createTempDirectory("lrc").toFile()
        try {
            val track = java.io.File(dir, "song.mp3").apply { writeText("x") }
            val lrc = java.io.File(dir, "song.lrc").apply { writeText("[00:01.00]Hi") }

            assertEquals(lrc, LrcParser.findFor(track))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `findFor returns null when there is no lrc`() {
        val dir = java.nio.file.Files.createTempDirectory("lrc").toFile()
        try {
            val track = java.io.File(dir, "song.mp3").apply { writeText("x") }
            assertNull(LrcParser.findFor(track))
        } finally {
            dir.deleteRecursively()
        }
    }
}
