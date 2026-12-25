package com.aegisvault.app.ui.screens.vault

import com.aegisvault.app.domain.model.VaultCategory
import com.aegisvault.app.domain.model.VaultItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The category classifier decides thumbnails, the Music tab membership and the
 * player queue, so its rules are pinned here rather than discovered in
 * production. Every case below corresponds to a real file type a user shares in.
 */
class CategoryClassifierTest {

    @Test
    fun `mime prefixes win`() {
        assertEquals(VaultCategory.PHOTOS, VaultCategory.classify("image/jpeg", "a.jpg"))
        assertEquals(VaultCategory.VIDEOS, VaultCategory.classify("video/mp4", "a.mp4"))
        assertEquals(VaultCategory.DOCS, VaultCategory.classify("text/plain", "a.txt"))
    }

    @Test
    fun `audio mime types land in MUSIC`() {
        assertEquals(VaultCategory.MUSIC, VaultCategory.classify("audio/mpeg", "song.mp3"))
        assertEquals(VaultCategory.MUSIC, VaultCategory.classify("audio/flac", "song.flac"))
        assertEquals(VaultCategory.MUSIC, VaultCategory.classify("audio/mp4", "song.m4a"))
        assertEquals(VaultCategory.MUSIC, VaultCategory.classify("audio/ogg", "song.opus"))
    }

    @Test
    fun `audio extensions are recognised without a mime type`() {
        // Share-sheet providers frequently report null mime types.
        for (name in listOf("a.mp3", "b.FLAC", "c.m4a", "d.wav", "e.ogg", "f.aac", "g.opus")) {
            assertEquals(name, VaultCategory.MUSIC, VaultCategory.classify(null, name))
        }
    }

    @Test
    fun `apks are detected by mime and extension`() {
        assertEquals(
            VaultCategory.APKS,
            VaultCategory.classify("application/vnd.android.package-archive", "app.apk"),
        )
        assertEquals(VaultCategory.APKS, VaultCategory.classify(null, "app.apk"))
        assertEquals(VaultCategory.APKS, VaultCategory.classify(null, "bundle.XAPK"))
    }

    @Test
    fun `office documents classify as docs`() {
        val docx = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        assertEquals(VaultCategory.DOCS, VaultCategory.classify(docx, "resume.docx"))
        assertEquals(VaultCategory.DOCS, VaultCategory.classify("application/pdf", "scan.pdf"))
        assertEquals(VaultCategory.DOCS, VaultCategory.classify(null, "notes.md"))
    }

    @Test
    fun `unknown types fall back to other`() {
        assertEquals(VaultCategory.OTHER, VaultCategory.classify("application/octet-stream", "x.bin"))
        assertEquals(VaultCategory.OTHER, VaultCategory.classify(null, null))
        assertEquals(VaultCategory.OTHER, VaultCategory.classify("", "blob"))
    }

    @Test
    fun `legacy AUDIO rows read back as MUSIC`() {
        // Rows uploaded by an earlier build used AUDIO; the player must still find
        // them, and the UI must not grow a second audio tab.
        assertEquals(VaultCategory.MUSIC, VaultCategory.fromWire("AUDIO"))
        assertEquals(VaultCategory.MUSIC, VaultCategory.fromWire("audio"))
        assertEquals(VaultCategory.MUSIC, VaultCategory.fromWire("MUSIC"))
    }

    @Test
    fun `wire values map both ways`() {
        for (category in VaultCategory.entries) {
            assertEquals(category, VaultCategory.fromWire(category.wire))
            assertEquals(category, VaultCategory.fromWire(category.wire.lowercase()))
        }
        assertEquals(VaultCategory.OTHER, VaultCategory.fromWire("NOT_A_CATEGORY"))
        assertEquals(VaultCategory.OTHER, VaultCategory.fromWire(null))
    }

    @Test
    fun `every category has a wire value the server accepts`() {
        val serverAccepted = setOf("PHOTOS", "VIDEOS", "MUSIC", "DOCS", "APKS", "AUDIO", "OTHER")
        for (category in VaultCategory.entries) {
            assertTrue(
                "server rejects ${category.wire}",
                category.wire in serverAccepted,
            )
        }
    }
}

/** Item-level behaviour that the UI relies on: durations, subtitles, search. */
class VaultItemTest {

    private fun item(
        name: String,
        category: VaultCategory,
        artist: String? = null,
        album: String? = null,
        durationMs: Long = 0L,
        tags: List<String> = emptyList(),
    ) = VaultItem(
        id = name,
        displayName = name,
        category = category,
        mimeType = "application/octet-stream",
        sizeBytes = 1024,
        ivHex = "0".repeat(32),
        thumbIvHex = null,
        tgMessageId = 1,
        thumbMessageId = null,
        folderId = null,
        folderName = null,
        tags = tags,
        createdAtEpochMs = 0,
        updatedAtEpochMs = 0,
        artist = artist,
        album = album,
        durationMs = durationMs,
    )

    @Test
    fun `extension handles dot files and no extension`() {
        assertEquals("mp4", item("movie.MP4", VaultCategory.VIDEOS).extension)
        assertEquals("", item("README", VaultCategory.DOCS).extension)
    }

    @Test
    fun `only videos and music are playable`() {
        assertTrue(item("a", VaultCategory.VIDEOS).isPlayable)
        assertTrue(item("a", VaultCategory.MUSIC).isPlayable)
        assertFalse(item("a", VaultCategory.DOCS).isPlayable)
        assertFalse(item("a", VaultCategory.PHOTOS).isPlayable)
    }

    @Test
    fun `images are previewable but audio is not`() {
        assertTrue(item("a", VaultCategory.PHOTOS).isPreviewableImage)
        assertFalse(item("a", VaultCategory.MUSIC).isPreviewableImage)
    }

    @Test
    fun `duration formats as mss and hmmss`() {
        assertEquals("", VaultItem.formatDuration(0))
        assertEquals("0:05", VaultItem.formatDuration(5_000))
        assertEquals("3:42", VaultItem.formatDuration(222_000))
        assertEquals("1:02:03", VaultItem.formatDuration(3_723_000))
    }

    @Test
    fun `subtitle prefers artist and album`() {
        assertEquals("A · B", item("x", VaultCategory.MUSIC, artist = "A", album = "B").subtitle)
        assertEquals("A", item("x", VaultCategory.MUSIC, artist = "A").subtitle)
        assertEquals("x", item("x", VaultCategory.MUSIC).subtitle)
    }

    @Test
    fun `search index covers name, extension, artist and tags`() {
        val track = item(
            name = "Midnight.Mp3",
            category = VaultCategory.MUSIC,
            artist = "Nova",
            album = "Deep",
            tags = listOf("chill", "Night"),
        )
        assertTrue(track.searchIndex.contains("midnight.mp3"))
        assertTrue(track.searchIndex.contains("mp3"))
        assertTrue(track.searchIndex.contains("nova"))
        assertTrue(track.searchIndex.contains("deep"))
        assertTrue(track.searchIndex.contains("chill"))
        assertTrue(track.searchIndex.contains("night"))
    }
}
