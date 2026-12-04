package com.aegisvault.app.core.media

import java.io.File

/**
 * Parses `.lrc` synchronized lyrics.
 *
 * ## The format
 *
 * A line is one or more timestamps followed by text:
 *
 * ```
 * [00:12.34]First line
 * [00:15.00][01:02.10]Repeated chorus line
 * ```
 *
 * Metadata tags (`[ar:Artist]`, `[ti:Title]`, `[offset:+200]`) share the bracket
 * syntax but carry no `mm:ss` value, so they are skipped rather than parsed as
 * timestamps at 0 ms — which is the classic way a naive parser puts the entire
 * lyric sheet on the first second of the song.
 *
 * ## Why multiple timestamps per line matter
 *
 * Choruses repeat. Authoring tools emit one text line with two or three
 * timestamps rather than duplicating the words, so a parser that takes only the
 * first timestamp silently drops the rest of the song's lyrics.
 *
 * ## Offset
 *
 * `[offset:+500]` shifts every timestamp by milliseconds. It is relative to when
 * the file was synced against a specific pressing, so honouring it is what makes
 * an off-the-shelf lyric file line up.
 */
object LrcParser {

    /** One synchronized line. */
    data class Line(val timeMs: Long, val text: String)

    data class Lyrics(
        val lines: List<Line>,
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val offsetMs: Long = 0L,
    ) {
        val isEmpty: Boolean get() = lines.isEmpty()

        /**
         * Index of the line that should be highlighted at [positionMs].
         *
         * Binary search rather than a linear scan: the lyrics view calls this on
         * every position tick (roughly 10×/s), and a 200-line sheet scanned
         * linearly 10×/s is 2000 comparisons a second for no reason.
         *
         * @return the index, or -1 before the first line
         */
        fun indexAt(positionMs: Long): Int {
            if (lines.isEmpty()) return -1
            var low = 0
            var high = lines.lastIndex
            var found = -1
            while (low <= high) {
                val mid = (low + high) / 2
                if (lines[mid].timeMs <= positionMs) {
                    found = mid
                    low = mid + 1
                } else {
                    high = mid - 1
                }
            }
            return found
        }
    }

    /** `[mm:ss.xx]`, `[mm:ss.xxx]`, `[mm:ss]`, and `[mm:ss:xx]` (a common typo). */
    private val TIMESTAMP = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")

    /** `[ar:Artist]` and friends. */
    private val META = Regex("""^\[(ar|ti|al|by|offset|length):(.+)]$""", RegexOption.IGNORE_CASE)

    /**
     * Parses LRC text.
     *
     * Never throws: a malformed file yields the lines it could understand, because
     * a partly-synced lyric sheet is more useful to a listener than an error.
     */
    fun parse(text: String): Lyrics {
        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var offset = 0L
        val lines = mutableListOf<Line>()

        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue

            val meta = META.find(line)
            if (meta != null) {
                val key = meta.groupValues[1].lowercase()
                val value = meta.groupValues[2].trim()
                when (key) {
                    "ti" -> title = value
                    "ar" -> artist = value
                    "al" -> album = value
                    "offset" -> offset = value.toLongOrNull() ?: 0L
                }
                // `continue` is load-bearing: a metadata line has no timestamp and
                // must never reach the lyric branch below.
                continue
            }

            val stamps = TIMESTAMP.findAll(line).toList()
            if (stamps.isEmpty()) {
                // An untimed line (a header comment, or plain-text lyrics) carries
                // no position, so it is dropped rather than pinned to 0.
                continue
            }

            // Text after the last timestamp; leading timestamps are stripped.
            val text_ = line.substring(stamps.last().range.last + 1).trim()
            if (text_.isEmpty() && stamps.size == 1) continue

            for (stamp in stamps) {
                val minutes = stamp.groupValues[1].toLongOrNull() ?: continue
                val seconds = stamp.groupValues[2].toLongOrNull() ?: continue
                // Fractions are centiseconds by convention, but some emitters use
                // three digits, so scale by the digit count instead of assuming 2.
                val fractionRaw = stamp.groupValues[3]
                val fractionMs = if (fractionRaw.isEmpty()) {
                    0L
                } else {
                    val value = fractionRaw.toLongOrNull() ?: 0L
                    when (fractionRaw.length) {
                        1 -> value * 100
                        2 -> value * 10
                        else -> value
                    }
                }
                lines += Line(
                    timeMs = minutes * 60_000 + seconds * 1_000 + fractionMs + offset,
                    text = text_,
                )
            }
        }

        // Multiple timestamps per line mean the list is not sorted as authored.
        lines.sortBy { it.timeMs }
        return Lyrics(lines, title, artist, album, offset)
    }

    /** Reads a `.lrc` file. Returns null when it cannot be read. */
    fun parseFile(file: File): Lyrics? =
        runCatching { parse(file.readText()) }.getOrNull()

    /**
     * Looks for a lyric file beside a track.
     *
     * `song.mp3` -> `song.lrc`, then `song.mp3.lrc`. Both conventions exist in
     * the wild and neither is worth arguing about.
     */
    fun findFor(trackFile: File): File? {
        val base = trackFile.nameWithoutExtension
        val candidates = listOf(
            File(trackFile.parentFile, "$base.lrc"),
            File(trackFile.parentFile, "${trackFile.name}.lrc"),
        )
        return candidates.firstOrNull { it.isFile }
    }
}
