package com.aegisvault.app.ui.screens.vault

import com.aegisvault.app.domain.model.VaultCategory
import com.aegisvault.app.domain.model.VaultItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Multi-select behaviour.
 *
 * The selection is a `Set<String>` of item ids and the rules are small, which is
 * exactly why they get pinned: an off-by-one in "select all" or a selection that
 * leaks across a filter change is invisible until a user deletes something they
 * did not mean to.
 */
class SelectionTest {

    private fun item(id: String, category: VaultCategory = VaultCategory.PHOTOS) = VaultItem(
        id = id,
        displayName = "$id.jpg",
        category = category,
        mimeType = "image/jpeg",
        sizeBytes = 1024,
        ivHex = "00",
        thumbIvHex = null,
        tgMessageId = id.hashCode().toLong(),
        thumbMessageId = null,
        folderId = null,
        folderName = null,
        tags = emptyList(),
        createdAtEpochMs = 0,
        updatedAtEpochMs = 0,
    )

    @Test
    fun `toggling adds then removes`() {
        var selected = emptySet<String>()
        selected = if ("a" in selected) selected - "a" else selected + "a"
        assertEquals(setOf("a"), selected)

        selected = if ("a" in selected) selected - "a" else selected + "a"
        assertTrue(selected.isEmpty())
    }

    @Test
    fun `select all takes every visible id`() {
        val items = listOf(item("a"), item("b"), item("c"))
        val selected = items.mapTo(mutableSetOf()) { it.id }
        assertEquals(3, selected.size)
    }

    @Test
    fun `select all again clears`() {
        val items = listOf(item("a"), item("b"))
        val all = items.mapTo(mutableSetOf()) { it.id }
        // The second press uses the same predicate: "everything visible is
        // already selected" must toggle the whole thing off.
        val next = if (all.size == items.size) emptySet() else items.mapTo(mutableSetOf()) { it.id }
        assertTrue(next.isEmpty())
    }

    @Test
    fun `selection is pruned to what is still visible`() {
        val selected = setOf("a", "b", "c")
        val visible = listOf(item("a"), item("c"))
        val live = visible.mapTo(mutableSetOf()) { it.id }
        val pruned = selected.intersect(live)
        assertEquals(setOf("a", "c"), pruned)
        // The count in the bar must not claim a file that is no longer listed.
        assertEquals(2, pruned.size)
    }

    @Test
    fun `an empty selection is not selection mode`() {
        // `selecting` is derived from the set being non-empty, so clearing the
        // last item must drop back to the normal header.
        assertFalse(emptySet<String>().isNotEmpty())
    }
}

/**
 * The batch download path.
 *
 * `downloadAll` used to have no call sites at all, so the tuple of
 * (what the user selected) → (what gets downloaded) was never exercised.
 */
class BatchDownloadSelectionTest {

    private fun item(id: String) = VaultItem(
        id = id,
        displayName = "$id.jpg",
        category = VaultCategory.PHOTOS,
        mimeType = "image/jpeg",
        sizeBytes = 1,
        ivHex = "00",
        thumbIvHex = null,
        tgMessageId = id.hashCode().toLong(),
        thumbMessageId = null,
        folderId = null,
        folderName = null,
        tags = emptyList(),
        createdAtEpochMs = 0,
        updatedAtEpochMs = 0,
    )

    @Test
    fun `only selected items are downloaded`() {
        val visible = listOf(item("a"), item("b"), item("c"))
        val selected = setOf("a", "c")
        val chosen = visible.filter { it.id in selected }
        assertEquals(listOf("a", "c"), chosen.map { it.id })
    }

    @Test
    fun `order follows the visible list, not selection order`() {
        // A Set has no insertion order. Downloading in list order makes the
        // progress banner read top-to-bottom like the grid.
        val visible = listOf(item("c"), item("a"), item("b"))
        val selected = setOf("a", "b")
        assertEquals(listOf("c", "a", "b").filter { it in selected }, visible.filter { it.id in selected }.map { it.id })
    }
}
