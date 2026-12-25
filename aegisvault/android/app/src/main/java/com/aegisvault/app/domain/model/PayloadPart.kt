package com.aegisvault.app.domain.model

/**
 * On-the-wire payload format of one stored segment.
 *
 * [LEGACY] is the original AES-256-CTR stream (seekable, unauthenticated;
 * ciphertext length equals plaintext length). [V2] is the authenticated
 * chunked format from `AuthenticatedPayload` (64-byte header, AES-GCM chunks
 * with a terminator). New uploads always write V2; legacy segments remain
 * readable forever. The format is recorded inside the encrypted metadata
 * blob at upload time, so old rows decode as [LEGACY] by default.
 */
enum class PayloadFormat(val wire: String) {
    LEGACY("legacy"),
    V2("v2");

    companion object {
        fun fromWire(value: String?): PayloadFormat =
            entries.firstOrNull { it.wire.equals(value, ignoreCase = true) } ?: LEGACY
    }
}

/**
 * One stored segment of a logical file: a whole upload, or one part of a
 * split upload. Playback, viewing, downloading, the DocumentsProvider and
 * the picker all reassemble the logical file from parts in list order —
 * global plaintext offset `N` lands in the part whose
 * `[plainOffset, plainOffset + plainSizeBytes)` window contains it, and the
 * per-format decryption for that part starts at its own local offset 0.
 *
 * [storedSizeBytes] is the ciphertext length recorded server-side (what a
 * Range request is measured against); [plainSizeBytes] is this segment's
 * plaintext length. They are equal for legacy CTR and differ for v2
 * (header + per-chunk tags).
 */
data class PayloadPart(
    val itemId: String? = null,
    val channelId: String? = null,
    val messageId: Long,
    val ivHex: String,
    val storedSizeBytes: Long,
    val plainSizeBytes: Long,
    val format: PayloadFormat = PayloadFormat.LEGACY,
) {
    init {
        require(storedSizeBytes >= 0) { "storedSizeBytes must not be negative" }
        require(plainSizeBytes >= 0) { "plainSizeBytes must not be negative" }
        if (format == PayloadFormat.LEGACY) {
            require(plainSizeBytes == storedSizeBytes) {
                "Legacy CTR segments keep cipher and plain lengths equal"
            }
        }
    }

    /** Short code used inside stream URIs. */
    val formatCode: String get() = if (format == PayloadFormat.V2) "v2" else "legacy"
}

/** Pure offset arithmetic over an ordered part list (unit-testable off-device). */
object PayloadLayout {

    fun totalPlainSize(parts: List<PayloadPart>): Long =
        parts.sumOf { it.plainSizeBytes }

    fun totalStoredSize(parts: List<PayloadPart>): Long =
        parts.sumOf { it.storedSizeBytes }

    /** Cumulative plaintext offset at which part [index] begins. */
    fun plainOffsetOf(parts: List<PayloadPart>, index: Int): Long {
        require(index in parts.indices) { "Part index $index out of range" }
        var offset = 0L
        for (i in 0 until index) offset += parts[i].plainSizeBytes
        return offset
    }

    data class Located(
        val index: Int,
        val part: PayloadPart,
        /** Offset of the global position inside this segment's plaintext. */
        val localOffset: Long,
        /** Cumulative plaintext offset where this segment begins. */
        val segmentOffset: Long,
    )

    /**
     * The segment containing global plaintext [offset], or null when the
     * offset is at/past the end (or negative). Zero-length segments own no
     * offsets and are skipped.
     */
    fun locate(parts: List<PayloadPart>, offset: Long): Located? {
        if (offset < 0) return null
        var segmentOffset = 0L
        for ((index, part) in parts.withIndex()) {
            val size = part.plainSizeBytes
            if (size > 0 && offset < segmentOffset + size) {
                return Located(index, part, offset - segmentOffset, segmentOffset)
            }
            segmentOffset += size
        }
        return null
    }

    /** The segment after [index] that owns at least one plaintext byte. */
    fun nextNonEmpty(parts: List<PayloadPart>, index: Int): Located? {
        var segmentOffset = plainOffsetOf(parts, index) + parts[index].plainSizeBytes
        for (i in index + 1 until parts.size) {
            val part = parts[i]
            if (part.plainSizeBytes > 0) {
                return Located(i, part, 0L, segmentOffset)
            }
            segmentOffset += part.plainSizeBytes
        }
        return null
    }
}
