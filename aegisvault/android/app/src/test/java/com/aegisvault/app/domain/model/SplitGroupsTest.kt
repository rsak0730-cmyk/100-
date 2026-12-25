package com.aegisvault.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B2 regression: a > 1.9 GB upload is stored as several vault rows (one per
 * Telegram document). Downloading any one must reassemble the whole file in
 * part order — and must refuse, loudly, when the group in the vault is
 * incomplete, because a partial file that looks complete is worse than an
 * honest error.
 */
class SplitGroupsTest {

    private fun item(
        id: String,
        partIndex: Int? = null,
        totalParts: Int? = null,
        groupId: String? = null,
        displayName: String = "big.bin",
    ) = VaultItem(
        id = id,
        displayName = displayName,
        category = VaultCategory.OTHER,
        mimeType = "application/octet-stream",
        sizeBytes = 100,
        ivHex = "00".repeat(16),
        thumbIvHex = null,
        tgMessageId = id.hashCode().toLong(),
        thumbMessageId = null,
        folderId = null,
        folderName = null,
        tags = emptyList(),
        createdAtEpochMs = 0,
        updatedAtEpochMs = 0,
        partIndex = partIndex,
        totalParts = totalParts,
        groupId = groupId,
    )

    private fun part(id: String, index: Int, total: Int = 3, group: String = "g1") =
        item(id, partIndex = index, totalParts = total, groupId = group)

    @Test
    fun wholeFileResolvesToItself() {
        val anchor = item("whole")
        val resolved = SplitGroups.resolve(anchor, listOf(part("p0", 0), part("p1", 1)))
        assertEquals(listOf(anchor), resolved)
        assertFalse(anchor.isSplitPart)
    }

    @Test
    fun completeGroupIsReturnedInPartOrder() {
        // Shuffled candidates, plus a foreign part from another upload that
        // happens to reuse the same file name: names must not group files.
        val p0 = part("p0", 0)
        val p1 = part("p1", 1)
        val p2 = part("p2", 2)
        val foreign = item("other", partIndex = 0, totalParts = 2, groupId = "g2")

        val resolved = SplitGroups.resolve(p0, listOf(p2, foreign, p1, p0))

        assertEquals(listOf("p0", "p1", "p2"), resolved.map { it.id })
    }

    @Test
    fun anyPartCanAnchorTheGroup() {
        val p0 = part("p0", 0)
        val p1 = part("p1", 1)
        val p2 = part("p2", 2)

        // Anchor is the middle part and is NOT among the candidates.
        val resolved = SplitGroups.resolve(p1, listOf(p0, p2))

        assertEquals(listOf("p0", "p1", "p2"), resolved.map { it.id })
        assertTrue(p1.isSplitPart)
    }

    @Test
    fun missingPartFailsClosed() {
        val anchor = part("p0", 0)
        assertThrows(IllegalStateException::class.java) {
            SplitGroups.resolve(anchor, listOf(anchor, part("p2", 2)))
        }
    }

    @Test
    fun duplicatePartFailsClosed() {
        val anchor = part("p0", 0)
        assertThrows(IllegalStateException::class.java) {
            SplitGroups.resolve(anchor, listOf(anchor, part("p1a", 1), part("p1b", 1), part("p2", 2)))
        }
    }

    @Test
    fun inconsistentTotalFailsClosed() {
        val anchor = part("p0", 0, total = 3)
        val rogue = item("rogue", partIndex = 1, totalParts = 4, groupId = "g1")
        assertThrows(IllegalStateException::class.java) {
            SplitGroups.resolve(anchor, listOf(anchor, rogue, part("p2", 2)))
        }
    }

    @Test
    fun splitShapeWithoutGroupLinkFailsClosed() {
        // Wire fields say "split" but the encrypted metadata carries no
        // groupId: there is no safe way to find the siblings.
        val anchor = item("orphan", partIndex = 0, totalParts = 3, groupId = null)
        assertThrows(IllegalStateException::class.java) {
            SplitGroups.resolve(anchor, listOf(anchor))
        }
    }

    @Test
    fun halfLinkageFailsClosed() {
        val onlyIndex = item("a", partIndex = 0, totalParts = null, groupId = "g1")
        val onlyTotal = item("b", partIndex = null, totalParts = 3, groupId = "g1")
        assertThrows(IllegalStateException::class.java) {
            SplitGroups.resolve(onlyIndex, listOf(onlyIndex))
        }
        assertThrows(IllegalStateException::class.java) {
            SplitGroups.resolve(onlyTotal, listOf(onlyTotal))
        }
    }

    @Test
    fun singlePartClaimIsTheWholeFile() {
        // part 0 of 1 (the bridge accepts it): exactly one part exists, so
        // resolving to the row itself cannot truncate anything.
        val anchor = item("solo", partIndex = 0, totalParts = 1, groupId = "g1")
        assertEquals(listOf(anchor), SplitGroups.resolve(anchor, emptyList()))
        assertFalse(anchor.isSplitPart)
    }
}
