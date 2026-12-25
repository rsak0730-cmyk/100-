package com.aegisvault.app.core.upload

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Uploads tab is only as trustworthy as this record: every transition must
 * land on the right row, in order, with a timestamp, and a finished upload must
 * never read as running.
 */
class UploadTrackerTest {

    private var now = 1_000L
    private fun tracker() = UploadTracker(clock = { now++ })

    @Test
    fun `a new upload starts queued at the top`() {
        val tracker = tracker()
        val first = tracker.begin("a.jpg")
        val second = tracker.begin("b.jpg")

        val entries = tracker.entries.value
        assertEquals(listOf(second, first), entries.map { it.id })
        assertEquals(UploadStage.QUEUED, entries.first().stage)
        assertTrue(entries.first().isActive)
    }

    @Test
    fun `progress updates the name stage and fraction and logs each stage once`() {
        val tracker = tracker()
        val id = tracker.begin("File 1 of 1")

        tracker.progress(id, "holiday.mp4", UploadStage.PREPARING, 0f)
        tracker.progress(id, "holiday.mp4", UploadStage.UPLOADING, 0.25f)
        tracker.progress(id, "holiday.mp4", UploadStage.UPLOADING, 0.75f)

        val entry = tracker.entries.value.single()
        assertEquals("holiday.mp4", entry.name)
        assertEquals(UploadStage.UPLOADING, entry.stage)
        assertEquals(0.75f, entry.fraction, 0.0001f)
        // queued, preparing, uploading: the repeated UPLOADING event adds no step
        assertEquals(3, entry.steps.size)
    }

    @Test
    fun `success finishes the entry`() {
        val tracker = tracker()
        val id = tracker.begin("a")
        tracker.succeed(id)

        val entry = tracker.entries.value.single()
        assertEquals(UploadStage.DONE, entry.stage)
        assertEquals(1f, entry.fraction, 0.0001f)
        assertFalse(entry.isActive)
        assertTrue(entry.finishedAtMillis != null)
    }

    @Test
    fun `failure keeps the reason on the entry and in its timeline`() {
        val tracker = tracker()
        val id = tracker.begin("a")
        tracker.fail(id, "The secret was rejected.")

        val entry = tracker.entries.value.single()
        assertEquals(UploadStage.FAILED, entry.stage)
        assertEquals("The secret was rejected.", entry.error)
        assertTrue(entry.steps.last().isError)
        assertFalse(entry.isActive)
    }

    @Test
    fun `a duplicate is finished but not an error`() {
        val tracker = tracker()
        val id = tracker.begin("a")
        tracker.duplicate(id)

        val entry = tracker.entries.value.single()
        assertEquals(UploadStage.DUPLICATE, entry.stage)
        assertNull(entry.error)
        assertFalse(entry.isActive)
    }

    @Test
    fun `clearing removes only finished entries`() {
        val tracker = tracker()
        val running = tracker.begin("running")
        val done = tracker.begin("done")
        tracker.succeed(done)

        tracker.clearFinished()

        assertEquals(listOf(running), tracker.entries.value.map { it.id })
    }

    @Test
    fun `an update for an unknown id changes nothing`() {
        val tracker = tracker()
        tracker.begin("a")
        tracker.fail(999L, "nope")

        assertEquals(UploadStage.QUEUED, tracker.entries.value.single().stage)
    }

    @Test
    fun `the list is capped so a long session cannot grow without bound`() {
        val tracker = tracker()
        repeat(150) { tracker.begin("file $it") }

        assertEquals(100, tracker.entries.value.size)
        assertEquals("file 149", tracker.entries.value.first().name)
    }
}
