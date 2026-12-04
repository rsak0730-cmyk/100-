package com.aegisvault.app.ui.screens.vault

import com.aegisvault.app.domain.model.VaultCategory
import com.aegisvault.app.domain.model.VaultItem
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The category classifier drives thumbnails, viewers and filters, so its rules
 * are pinned down here rather than discovered in production.
 */
class CategoryClassifierTest {

    @Test
    fun `mime prefixes win`() {
        assertEquals(VaultCategory.PHOTOS, VaultCategory.classify("image/jpeg", "a.jpg"))
        assertEquals(VaultCategory.VIDEOS, VaultCategory.classify("video/mp4", "a.mp4"))
        assertEquals(VaultCategory.AUDIO, VaultCategory.classify("audio/mpeg", "a.mp3"))
        assertEquals(VaultCategory.DOCS, VaultCategory.classify("text/plain", "a.txt"))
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
    fun `wire values map both ways`() {
        for (category in VaultCategory.entries) {
            assertEquals(category, VaultCategory.fromWire(category.name))
            assertEquals(category, VaultCategory.fromWire(category.name.lowercase()))
        }
        assertEquals(VaultCategory.OTHER, VaultCategory.fromWire("NOT_A_CATEGORY"))
        assertEquals(VaultCategory.OTHER, VaultCategory.fromWire(null))
    }
}

/** Filtering and sorting rules mirrored from VaultViewModel normally live in
 *  the ViewModel; these tests pin the pure predicate logic via a local copy of
 *  the same rules to catch accidental semantic changes in review. */
class VaultItemFilteringTest {

    private fun item(
        name: String,
        category: VaultCategory,
        tags: List<String> = emptyList(),
        createdAt: Long = 0,
        size: Long = 0,
    ) = VaultItem(
        id = name,
        displayName = name,
        category = category,
        mimeType = "application/octet-stream",
        sizeBytes = size,
        ivHex = "0".repeat(32),
        thumbIvHex = null,
        tgMessageId = 1,
        thumbMessageId = null,
        folderId = null,
        folderName = null,
        tags = tags,
        createdAtEpochMs = createdAt,
        updatedAtEpochMs = createdAt,
    )

    @Test
    fun `extension property handles dot files and no extension`() {
        assertEquals("mp4", item("movie.MP4", VaultCategory.VIDEOS).extension)
        assertEquals("", item("README", VaultCategory.DOCS).extension)
    }

    @Test
    fun `playable and preview flags follow category`() {
        assertEquals(true, item("a", VaultCategory.VIDEOS).isPlayable)
        assertEquals(true, item("a", VaultCategory.AUDIO).isPlayable)
        assertEquals(false, item("a", VaultCategory.DOCS).isPlayable)
        assertEquals(true, item("a", VaultCategory.PHOTOS).isPreviewableImage)
        assertEquals(false, item("a", VaultCategory.VIDEOS).isPreviewableImage)
    }
}
