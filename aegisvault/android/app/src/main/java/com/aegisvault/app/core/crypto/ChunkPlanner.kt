package com.aegisvault.app.core.crypto

/**
 * Splits oversized payloads into sequential parts.
 *
 * Telegram caps a document at 2 GB for a free account. Below that ceiling the
 * bridge spools the whole upload to `/tmp` and posts one document; above it the
 * upload cannot succeed at all, so the client has to split the ciphertext first.
 *
 * ## Why the split is on the *ciphertext* boundary
 *
 * Each part is encrypted with its own IV and uploaded independently, and the
 * parts are concatenated back together before decryption on download. Because
 * AES-CTR is a stream cipher and each part keeps its own IV, the concatenation is
 * *not* the same as encrypting the whole file under one IV — which is why the
 * part's byte offset is recorded with it. Download reassembles in `partIndex`
 * order and the original IV of part 0 is irrelevant to the others; each part is
 * decrypted with its own IV and the plaintext parts are concatenated.
 *
 * That is deliberate: it means a part can be re-downloaded, retried, or
 * re-uploaded in isolation without invalidating the rest of the file.
 *
 * ## Sizing
 *
 * The cap is [MAX_SINGLE_PART_BYTES], a byte count chosen to sit just under
 * Telegram's 2 GB intent limit (`1_900_000_000`), leaving ~100 MB of headroom for
 * MTProto framing and the tail of the final part.
 */
object ChunkPlanner {

    /** Telegram's per-file ceiling for a free account, with safety headroom. */
    const val MAX_SINGLE_PART_BYTES: Long = 1_900_000_000L

    /**
     * One part of a split payload.
     *
     * @param index 0-based position
     * @param offset byte offset in the original plaintext
     * @param length byte length of this part
     */
    data class Part(val index: Int, val offset: Long, val length: Long) {
        val isFirst: Boolean get() = index == 0
    }

    /** True when `sizeBytes` has to be split before it can be uploaded. */
    fun requiresSplit(sizeBytes: Long): Boolean = sizeBytes > MAX_SINGLE_PART_BYTES

    /**
     * Plans the parts for a payload.
     *
     * The last part absorbs the remainder rather than producing a tiny tail part,
     * so a 1.9 GB + 1 byte file yields two near-equal parts instead of two parts
     * and a 1-byte third one.
     *
     * @param sizeBytes total plaintext length
     * @param maxPartBytes override for tests
     * @return the parts in order; a single part covering everything when no split
     *         is needed
     */
    fun plan(
        sizeBytes: Long,
        maxPartBytes: Long = MAX_SINGLE_PART_BYTES,
    ): List<Part> {
        require(sizeBytes >= 0) { "sizeBytes must not be negative" }
        require(maxPartBytes > 0) { "maxPartBytes must be positive" }

        if (sizeBytes == 0L) return listOf(Part(0, 0, 0))
        if (sizeBytes <= maxPartBytes) return listOf(Part(0, 0, sizeBytes))

        // Ceiling division: a payload of exactly 2 * max needs 2 parts, not 3.
        val rawCount = (sizeBytes + maxPartBytes - 1) / maxPartBytes
        val count = rawCount.toInt()

        // Divide as evenly as possible so no part is smaller than the others by
        // more than one byte. Even parts make per-part progress meaningful and
        // avoid a runt final part that wastes a round trip.
        val base = sizeBytes / count
        val remainder = sizeBytes % count

        val parts = ArrayList<Part>(count)
        var offset = 0L
        for (index in 0 until count) {
            val length = base + if (index < remainder) 1 else 0
            parts += Part(index, offset, length)
            offset += length
        }
        return parts
    }

    /**
     * Human-readable part label for logs and progress, e.g. `part 2/3`.
     * 1-based for display; [Part.index] stays 0-based on the wire.
     */
    fun label(part: Part, total: Int): String = "part ${part.index + 1}/$total"
}
