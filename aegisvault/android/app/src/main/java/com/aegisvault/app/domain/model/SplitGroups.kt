package com.aegisvault.app.domain.model

/**
 * Resolves the parts of a split upload into one ordered file.
 *
 * A payload over Telegram's single-document ceiling is sent as several
 * documents, each CTR-encrypted under its own IV and stored as its own vault
 * row. The rows link up three ways:
 *
 *  - `part_index` / `total_parts` on the server row (wire fields);
 *  - `groupId`, a UUID inside every part's encrypted metadata, identical
 *    across the parts of one upload and different between uploads;
 *  - the shared display name (same metadata file name on every part).
 *
 * Only the first two are trusted. Names collide legitimately (two different
 * "VID_2024.mp4" recordings), so grouping falls back to `groupId` alone and
 * fails closed when the linkage is incomplete: a download that quietly
 * produced only part 1 of 3 would hand the user a truncated file that looks
 * complete. [resolve] throws instead, and callers surface the message.
 *
 * Rows uploaded before split linkage existed have null fields everywhere and
 * resolve as single files — the same behaviour they have always had.
 */
object SplitGroups {

    /**
     * The parts of [anchor]'s upload in `partIndex` order, or just [anchor]
     * when it was uploaded whole.
     *
     * @param candidates every cached item that might belong to the group
     *   (the repository passes the `groupId` siblings; [anchor] itself is
     *   always considered too, so callers need not pre-filter).
     * @throws IllegalStateException when [anchor] claims to be split but its
     *   group is incomplete or inconsistent (missing/duplicate part, mixed
     *   `totalParts`, missing link fields).
     */
    fun resolve(anchor: VaultItem, candidates: List<VaultItem>): List<VaultItem> {
        val index = anchor.partIndex
        val total = anchor.totalParts
        if (index == null && total == null) return listOf(anchor)
        // Degenerate claim (part 0 of 1): there is exactly one part, so the
        // row IS the whole file and nothing can be truncated.
        if (index == 0 && total == 1) return listOf(anchor)

        val groupId = anchor.groupId
        if (index == null || total == null || total <= 1 || groupId == null) {
            throw IllegalStateException(
                "“${anchor.displayName}” looks like part of a split file but its " +
                    "linkage is incomplete, so it cannot be reassembled safely.",
            )
        }

        val group = (listOf(anchor) + candidates)
            .filter { it.groupId == groupId }
            .distinctBy { it.id }

        val byIndex = HashMap<Int, VaultItem>(group.size)
        for (part in group) {
            val partIndex = part.partIndex
            if (partIndex == null || part.totalParts != total) {
                throw IllegalStateException(
                    "“${anchor.displayName}” has inconsistent split parts " +
                        "(part ${partIndex ?: "?"} of ${part.totalParts ?: "?"} " +
                        "inside a $total-part file); refusing to reassemble.",
                )
            }
            if (partIndex !in 0 until total) {
                throw IllegalStateException(
                    "“${anchor.displayName}” part ${partIndex + 1} is outside " +
                        "its $total-part file; refusing to reassemble.",
                )
            }
            if (byIndex.put(partIndex, part) != null) {
                throw IllegalStateException(
                    "“${anchor.displayName}” has two copies of part " +
                        "${partIndex + 1} of $total; refusing to reassemble.",
                )
            }
        }

        return (0 until total).map { i ->
            byIndex[i] ?: throw IllegalStateException(
                "“${anchor.displayName}” is missing part ${i + 1} of $total " +
                    "in the vault, so the file cannot be reassembled. " +
                    "Sync the vault and try again.",
            )
        }
    }
}
