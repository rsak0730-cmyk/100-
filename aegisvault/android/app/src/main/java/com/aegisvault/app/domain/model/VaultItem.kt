package com.aegisvault.app.domain.model

/**
 * Domain representation of an item. `displayName`, `tags` and `folderName`
 * are already decrypted in memory; nothing here is ever persisted in clear.
 *
 * Audio items additionally carry [artist], [album], [durationMs] and a
 * [playlistId]. Those come from the encrypted metadata blob written at upload
 * time (MediaMetadataRetriever on the device), so the server never learns what
 * song anything is.
 */
data class VaultItem(
    val id: String,
    val displayName: String,
    val category: VaultCategory,
    val mimeType: String,
    val sizeBytes: Long,
    val ivHex: String,
    val thumbIvHex: String?,
    val tgMessageId: Long,
    val thumbMessageId: Long?,
    val folderId: String?,
    val folderName: String?,
    val tags: List<String>,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val artist: String? = null,
    val album: String? = null,
    val durationMs: Long = 0L,
    val playlistId: String? = null,
    /** 0-based split position; null when the file was uploaded whole. */
    val partIndex: Int? = null,
    /** Total parts of a split upload; null when uploaded whole. */
    val totalParts: Int? = null,
    /** UUID linking the parts of one split upload (read from encrypted metadata). */
    val groupId: String? = null,
    /**
     * Payload format of this row's segment (legacy CTR vs authenticated v2),
     * from the encrypted metadata. Null/legacy rows keep the old read path.
     */
    val payloadFormat: PayloadFormat = PayloadFormat.LEGACY,
    /**
     * This segment's plaintext length. Null means "same as [sizeBytes]"
     * (legacy CTR). Recorded at upload time so a v2 segment's logical size
     * survives even though its stored (ciphertext) size is larger.
     */
    val plainSizeBytes: Long? = null,
    /** Telegram channel (`-100...` display id) holding this row's blobs. */
    val channelId: String? = null,
) {
    /** This segment's plaintext length (legacy rows: the stored size). */
    val effectivePlainSizeBytes: Long get() = plainSizeBytes ?: sizeBytes

    /** The stream/download reference for this row's segment. */
    fun payloadPart(): PayloadPart = PayloadPart(
        itemId = id,
        channelId = channelId,
        messageId = tgMessageId,
        ivHex = ivHex,
        storedSizeBytes = sizeBytes,
        plainSizeBytes = effectivePlainSizeBytes,
        format = payloadFormat,
    )
    val extension: String
        get() = displayName.substringAfterLast('.', "").lowercase()

    /**
     * True when this row is one part of a split (> 1.9 GB) upload. Such a row is
     * not a file by itself: downloads resolve the whole group via [SplitGroups]
     * and decrypt the parts back into one plaintext stream.
     */
    val isSplitPart: Boolean
        get() {
            val total = totalParts
            return partIndex != null && total != null && total > 1
        }

    val isPlayable: Boolean
        get() = category == VaultCategory.VIDEOS || category == VaultCategory.MUSIC

    val isAudio: Boolean
        get() = category == VaultCategory.MUSIC

    val isPreviewableImage: Boolean
        get() = category == VaultCategory.PHOTOS

    /** "Artist · Album", "Artist", or the file name when no tags exist. */
    val subtitle: String
        get() = when {
            !artist.isNullOrBlank() && !album.isNullOrBlank() -> "$artist · $album"
            !artist.isNullOrBlank() -> artist
            !album.isNullOrBlank() -> album
            else -> displayName
        }

    /** Human track length, e.g. `3:42`, or empty when unknown. */
    val durationLabel: String
        get() = formatDuration(durationMs)

    /** The searchable text used by the instant search (all lowercase). */
    val searchIndex: String by lazy {
        buildString {
            append(displayName.lowercase())
            append(' ')
            append(extension)
            artist?.let { append(' ').append(it.lowercase()) }
            album?.let { append(' ').append(it.lowercase()) }
            tags.forEach { append(' ').append(it.lowercase()) }
            folderName?.let { append(' ').append(it.lowercase()) }
        }.trim()
    }

    companion object {
        fun formatDuration(durationMs: Long): String {
            if (durationMs <= 0L) return ""
            val totalSeconds = durationMs / 1000
            val minutes = totalSeconds / 60
            val seconds = totalSeconds % 60
            return if (minutes >= 60) {
                val hours = minutes / 60
                "%d:%02d:%02d".format(hours, minutes % 60, seconds)
            } else {
                "%d:%02d".format(minutes, seconds)
            }
        }
    }
}

/**
 * The six automatic buckets.
 *
 * `MUSIC` is deliberately distinct from a generic "audio" bucket: the music tab,
 * the player queue and the playlist feature key off it, and mixing podcasts and
 * voice notes into the track list would make the music UI lie.
 *
 * The wire values must match the bridge (`server/src/lib/validation.js`
 * CATEGORIES). Files uploaded as `AUDIO` by an older build are folded into
 * `MUSIC` on read by [fromWire] so the library never shows two audio tabs.
 */
enum class VaultCategory(val label: String, val wire: String) {
    PHOTOS("Photos", "PHOTOS"),
    VIDEOS("Videos", "VIDEOS"),
    MUSIC("Music", "MUSIC"),
    DOCS("Docs", "DOCS"),
    APKS("Apps", "APKS"),
    OTHER("Other", "OTHER"),
    ;

    companion object {
        /**
         * Parses a server value. Legacy `AUDIO` rows map to [MUSIC] because that
         * is where the player looks; anything unknown becomes [OTHER].
         */
        fun fromWire(value: String?): VaultCategory {
            val normalized = value?.trim()?.uppercase() ?: return OTHER
            return when (normalized) {
                "AUDIO", "MUSIC" -> MUSIC
                else -> entries.firstOrNull { it.wire == normalized } ?: OTHER
            }
        }

        /** Auto-classifier used when a file is picked or shared in. */
        fun classify(mimeType: String?, fileName: String?): VaultCategory {
            val mime = mimeType?.lowercase().orEmpty()
            val name = fileName?.lowercase().orEmpty()

            return when {
                mime.startsWith("image/") -> PHOTOS
                mime.startsWith("video/") -> VIDEOS
                mime.startsWith("audio/") || isAudioExtension(name) -> MUSIC
                mime == "application/vnd.android.package-archive" ||
                    name.endsWith(".apk") || name.endsWith(".apks") ||
                    name.endsWith(".xapk") -> APKS
                mime.startsWith("text/") -> DOCS
                mime.contains("pdf") || mime.contains("word") || mime.contains("document") ||
                    mime.contains("sheet") || mime.contains("presentation") ||
                    mime.contains("officedocument") || mime.contains("epub") ||
                    mime.contains("rtf") || mime == "application/json" ||
                    mime == "application/xml" ||
                    name.endsWith(".doc") || name.endsWith(".docx") || name.endsWith(".txt") ||
                    name.endsWith(".md") || name.endsWith(".csv") || name.endsWith(".xls") ||
                    name.endsWith(".xlsx") || name.endsWith(".ppt") || name.endsWith(".pptx") -> DOCS
                else -> OTHER
            }
        }

        /** Extensions the player can actually decode with Media3. */
        private fun isAudioExtension(name: String): Boolean =
            name.endsWith(".mp3") || name.endsWith(".flac") || name.endsWith(".m4a") ||
                name.endsWith(".aac") || name.endsWith(".wav") || name.endsWith(".ogg") ||
                name.endsWith(".opus") || name.endsWith(".mp4a") || name.endsWith(".wma")

        /** Categories that appear as tabs in the vault, in display order. */
        val tabOrder: List<VaultCategory> = listOf(PHOTOS, VIDEOS, MUSIC, DOCS, APKS, OTHER)
    }
}

/** Virtual folder for files. Stored on-device only, never uploaded in clear. */
data class VaultFolder(
    val id: String,
    val name: String,
    val colorAccent: Long?,
    val createdAtEpochMs: Long,
)

/** A user-created music playlist. Device-local, like folders. */
data class VaultPlaylist(
    val id: String,
    val name: String,
    val createdAtEpochMs: Long,
    val trackCount: Int = 0,
    val totalDurationMs: Long = 0L,
)

/** Result of a completed upload, used to refresh the local cache. */
data class UploadReceipt(
    val id: String,
    val tgMessageId: Long,
    val displayName: String,
)

/** Metadata pulled from an audio file before upload. */
data class AudioMetadata(
    val title: String?,
    val artist: String?,
    val album: String?,
    val durationMs: Long,
    val albumArtBytes: ByteArray?,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioMetadata) return false
        return title == other.title &&
            artist == other.artist &&
            album == other.album &&
            durationMs == other.durationMs &&
            (albumArtBytes?.contentEquals(other.albumArtBytes ?: ByteArray(0)) ?: (other.albumArtBytes == null))
    }

    override fun hashCode(): Int {
        var result = title?.hashCode() ?: 0
        result = 31 * result + (artist?.hashCode() ?: 0)
        result = 31 * result + (album?.hashCode() ?: 0)
        result = 31 * result + durationMs.hashCode()
        result = 31 * result + (albumArtBytes?.contentHashCode() ?: 0)
        return result
    }
}
