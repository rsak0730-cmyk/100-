package com.aegisvault.app.data.repository

import com.aegisvault.app.data.local.VaultItemEntity
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The lock purge wipes `display_name`; on unlock the titles are rebuilt
 * from `encrypted_name` in one transaction (previously one UPDATE per row,
 * each re-emitting and re-mapping the whole list — large galleries stayed
 * title-less for seconds after every unlock). [planNameRestores] is the
 * pure planning half: which rows need an update, and to what.
 */
class NameRestorePlanTest {

    private fun entity(id: String, encryptedName: String, displayName: String = "") =
        VaultItemEntity(
            id = id,
            encryptedName = encryptedName,
            displayName = displayName,
            category = "IMAGE",
            mimeType = "image/jpeg",
            sizeBytes = 10,
            ivHex = "00",
            thumbIvHex = null,
            tgMessageId = 1,
            thumbMessageId = null,
            folderId = null,
            tags = "[]",
            createdAt = 0,
            updatedAt = 0,
        )

    /** Stand-in codec: plaintext is the ciphertext with the prefix stripped. */
    private val decrypt: (String) -> String = { encrypted ->
        if (encrypted.startsWith("enc:")) encrypted.removePrefix("enc:") else ""
    }

    @Test
    fun plannedUpdatesAreExactlyTheStaleTitles() {
        val rows = listOf(
            entity("1", "enc:photo.jpg"), // purged -> restore
            entity("2", "enc:photo.jpg", displayName = "photo.jpg"), // already correct -> skip
            entity("3", "corrupt-ciphertext"), // undecryptable -> skip (stays blank, never ciphertext)
            entity("4", "enc:photo.jpg"), // duplicate name, different row -> restore
        )

        val plan = planNameRestores(rows, decrypt)

        assertEquals(
            listOf("1" to "photo.jpg", "4" to "photo.jpg"),
            plan,
        )
    }

    @Test
    fun decryptReturningCiphertextVerbatimIsSkipped() {
        // tryDecryptName implementations may echo the input on failure;
        // writing that back would leak ciphertext into the UI as a title.
        val rows = listOf(entity("1", "enc:photo.jpg"))
        val plan = planNameRestores(rows) { encrypted -> encrypted }
        assertEquals(emptyList<Pair<String, String>>(), plan)
    }

    @Test
    fun emptyVaultPlansNothing() {
        assertEquals(emptyList<Pair<String, String>>(), planNameRestores(emptyList(), decrypt))
    }
}
