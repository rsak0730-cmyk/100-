package com.aegisvault.app.core.crypto

import com.google.gson.Gson
import com.google.gson.JsonObject

/**
 * Encrypts and decrypts the human-meaningful metadata that must never reach
 * the server in clear: the file name and the tag list.
 *
 * Wire format for `encrypted_name` (what the bridge stores):
 * ```
 * v1:<base64url(iv, 12B) without padding>:<base64url(ciphertext||tag)>
 * ```
 * The same value is reused as the payload for `encrypted_tags`, prefixed with
 * `tags:` so the two are never confused.
 */
class MetadataCodec(private val metaKey: ByteArray) {

    private val gson = Gson()

    data class FileMetadata(
        val name: String,
        val tags: List<String> = emptyList(),
        val folderId: String? = null,
        val plainSizeBytes: Long = 0,
        val integrityTagHex: String? = null,
        val createdAtEpochMs: Long = 0,
        /** Audio-only fields; null/0 for every other category. */
        val artist: String? = null,
        val album: String? = null,
        val durationMs: Long = 0,
        /** Playlist the track belongs to (device-local id, opaque to the server). */
        val playlistId: String? = null,
        /**
         * UUID shared by every part of a split (> 1.9 GB) upload, so the parts
         * can be found and reassembled after a reinstall. Null for whole files.
         * Lives inside the encrypted blob: the server learns nothing from it,
         * and blobs written before this field existed simply decode to null.
         */
        val groupId: String? = null,
        /**
         * V2 authenticated-payload linkage. `payloadFormat` is "v2" for new
         * uploads and null for legacy CTR rows (the reader's default).
         * The segment fields describe THIS row's slice of the logical file;
         * they are duplicated inside the segment's self-describing header,
         * and readers cross-check the two before trusting either.
         */
        val payloadFormat: String? = null,
        val segmentPlainSizeBytes: Long? = null,
        val segmentPlainOffsetBytes: Long? = null,
        val totalPlainSizeBytes: Long? = null,
    )

    fun encryptName(name: String): String {
        val iv = VaultCryptoEngine.newGcmIv()
        val sealed = VaultCryptoEngine.aesGcmEncryptWithIv(metaKey, iv, name.toByteArray(Charsets.UTF_8))
        return "v1:${stripPadding(VaultCryptoEngine.toBase64(iv))}:${stripPadding(VaultCryptoEngine.toBase64(sealed))}"
    }

    fun decryptName(encrypted: String): String {
        val parts = encrypted.split(":")
        require(parts.size == 3 && parts[0] == "v1") { "Unsupported encrypted name: $encrypted" }
        val iv = VaultCryptoEngine.fromBase64(parts[1])
        val sealed = VaultCryptoEngine.fromBase64(parts[2])
        return String(VaultCryptoEngine.aesGcmDecryptWithIv(metaKey, iv, sealed), Charsets.UTF_8)
    }

    fun encryptTags(tags: List<String>): String {
        if (tags.isEmpty()) return ""
        val iv = VaultCryptoEngine.newGcmIv()
        val plain = gson.toJson(tags).toByteArray(Charsets.UTF_8)
        val sealed = VaultCryptoEngine.aesGcmEncryptWithIv(metaKey, iv, plain)
        return "tags:v1:${stripPadding(VaultCryptoEngine.toBase64(iv))}:${stripPadding(VaultCryptoEngine.toBase64(sealed))}"
    }

    fun decryptTags(encrypted: String?): List<String> {
        if (encrypted.isNullOrBlank()) return emptyList()
        val parts = encrypted.split(":")
        require(parts.size == 4 && parts[0] == "tags" && parts[1] == "v1") {
            "Unsupported encrypted tags payload"
        }
        val iv = VaultCryptoEngine.fromBase64(parts[2])
        val sealed = VaultCryptoEngine.fromBase64(parts[3])
        val json = String(VaultCryptoEngine.aesGcmDecryptWithIv(metaKey, iv, sealed), Charsets.UTF_8)
        val array = runCatching { gson.fromJson(json, Array<String>::class.java) }.getOrNull()
        return array?.toList() ?: emptyList()
    }

    /** Encrypts the full metadata blob (used by the `encrypted_name` field). */
    fun encryptMetadata(metadata: FileMetadata): String {
        val iv = VaultCryptoEngine.newGcmIv()
        val json = gson.toJson(metadata).toByteArray(Charsets.UTF_8)
        val sealed = VaultCryptoEngine.aesGcmEncryptWithIv(metaKey, iv, json)
        return "v1:${stripPadding(VaultCryptoEngine.toBase64(iv))}:${stripPadding(VaultCryptoEngine.toBase64(sealed))}"
    }

    fun decryptMetadata(encrypted: String): FileMetadata? {
        val parts = encrypted.split(":")
        if (parts.size != 3 || parts[0] != "v1") return null
        return runCatching {
            val iv = VaultCryptoEngine.fromBase64(parts[1])
            val sealed = VaultCryptoEngine.fromBase64(parts[2])
            val json = String(VaultCryptoEngine.aesGcmDecryptWithIv(metaKey, iv, sealed), Charsets.UTF_8)
            val obj = gson.fromJson(json, JsonObject::class.java)
            if (obj?.has("name") == true) {
                gson.fromJson(json, FileMetadata::class.java)
            } else {
                // Legacy short form: the plaintext itself was the name.
                FileMetadata(name = json)
            }
        }.getOrNull()
    }

    /** Best effort: server-side rows may carry names this device cannot read. */
    fun tryDecryptName(encrypted: String): String =
        runCatching { decryptMetadata(encrypted)?.name ?: decryptName(encrypted) }
            .getOrDefault(encrypted)

    private fun stripPadding(value: String): String = value.trimEnd('=')
}
