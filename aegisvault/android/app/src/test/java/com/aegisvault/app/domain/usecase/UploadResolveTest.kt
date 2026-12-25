package com.aegisvault.app.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.UnknownHostException

/**
 * Regression coverage for the "app crashes when uploading a file" bug.
 *
 * Root cause: `UploadFileUseCase.execute()` resolved the MIME type with
 * `contentResolver.getType(uri)` *outside* its try/catch. For a content URI
 * whose read grant had expired (or from a provider that throws), `getType`
 * raises SecurityException, which escaped `execute()` and — because the Vault
 * screen launched the upload in the app scope with no handler — killed the
 * whole process.
 *
 * The fix routes that call through [UploadFileUseCase.resolveMimeType], which
 * must degrade to the extension guess on *any* provider failure, and maps
 * failures through [UploadFileUseCase.describeUploadFailure] so an expired
 * grant tells the user to re-pick the file instead of crashing.
 *
 * These are pure-JVM tests of the exact guarded calls execute() now makes; a
 * full execute() run needs a ContentResolver, which is what the guard exists
 * to survive, so the throwing-provider case is exercised here at its source.
 */
class UploadResolveTest {

    @Test
    fun `mime resolution survives a SecurityException from the provider`() {
        val mime = UploadFileUseCase.resolveMimeType(
            getType = { throw SecurityException("Permission Denial: opening provider") },
            displayName = "clip.mp4",
        )
        assertEquals("video/mp4", mime)
    }

    @Test
    fun `mime resolution survives other provider failures`() {
        val mime = UploadFileUseCase.resolveMimeType(
            getType = { throw IllegalArgumentException("bad uri") },
            displayName = "report.pdf",
        )
        assertEquals("application/pdf", mime)
    }

    @Test
    fun `mime resolution falls back when the provider returns null or blank`() {
        assertEquals(
            "image/png",
            UploadFileUseCase.resolveMimeType(getType = { null }, displayName = "photo.png"),
        )
        assertEquals(
            "text/plain",
            UploadFileUseCase.resolveMimeType(getType = { "  " }, displayName = "notes.txt"),
        )
    }

    @Test
    fun `provider mime type wins over the extension guess`() {
        assertEquals(
            "image/jpeg",
            UploadFileUseCase.resolveMimeType(getType = { "image/jpeg" }, displayName = "photo.png"),
        )
    }

    @Test
    fun `expired-grant failures explain themselves`() {
        val message = UploadFileUseCase.describeUploadFailure(
            SecurityException("Permission Denial"),
        )
        assertTrue(message.contains("pick the file again"))
    }

    @Test
    fun `io failures keep their network explanation`() {
        val message = UploadFileUseCase.describeUploadFailure(UnknownHostException("nope"))
        assertTrue(message.contains("server"))
    }

    @Test
    fun `other failures surface their message`() {
        assertEquals(
            "boom",
            UploadFileUseCase.describeUploadFailure(IllegalStateException("boom")),
        )
        assertEquals(
            "Upload failed",
            UploadFileUseCase.describeUploadFailure(IllegalStateException()),
        )
    }

    @Test
    fun `extension guesses cover the common upload types`() {
        assertEquals("image/jpeg", UploadFileUseCase.guessMimeType("a.JPG"))
        assertEquals("video/x-matroska", UploadFileUseCase.guessMimeType("a.mkv"))
        assertEquals("audio/mpeg", UploadFileUseCase.guessMimeType("track.mp3"))
        assertEquals("application/pdf", UploadFileUseCase.guessMimeType("doc.pdf"))
        assertEquals("application/octet-stream", UploadFileUseCase.guessMimeType("no-extension"))
    }
}
