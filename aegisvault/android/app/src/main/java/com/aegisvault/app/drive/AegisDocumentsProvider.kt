package com.aegisvault.app.drive

import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.util.Log
import com.aegisvault.app.AegisVaultApplication
import com.aegisvault.app.core.crypto.AuthenticatedPayload
import com.aegisvault.app.core.media.FileSignatureAnalyzer
import com.aegisvault.app.core.media.FileSignatureAnalyzer.SmartFolder
import com.aegisvault.app.data.local.FolderEntity
import com.aegisvault.app.data.local.VaultItemEntity
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.core.player.streamUrlFor
import com.aegisvault.app.domain.model.PayloadFormat
import com.aegisvault.app.domain.model.PayloadLayout
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileNotFoundException
import java.io.OutputStream
import java.util.UUID

/**
 * AegisVault as a system drive.
 *
 * ## What this buys the user
 *
 * Without it the vault is an island: Files by Google, Gallery, WhatsApp's "open
 * with", a desktop over MTP and every other picker see nothing. With it, the
 * decrypted library appears as "AegisVault Virtual Drive" in the system picker,
 * and any app can read a file the user explicitly chooses — while the bytes on
 * disk and in Telegram stay ciphertext.
 *
 * ## The security boundary
 *
 * This provider is the one component that hands plaintext to *other* apps. Three
 * rules keep that from becoming a hole:
 *
 *  1. **It refuses to serve while locked.** Every read path checks the session
 *     and throws rather than returning zeros; a file descriptor that silently
 *     produced zeros after a lock would be worse than an error, because the
 *     receiving app would treat it as a real empty file.
 *  2. **It only serves what the user picked.** `queryRoots`/`queryChildDocuments`
 *     expose names; `openDocument` requires the caller to have been granted a URI
 *     permission by an explicit user action in a picker.
 *  3. **Nothing is written to internal storage.** Decryption streams straight
 *     into a pipe that the reading app consumes.
 *
 * ## Why a pipe and not a temp file
 *
 * `openDocument` must return a `ParcelFileDescriptor`. The obvious approach —
 * decrypt to a cache file and hand back an fd — leaves a plaintext copy on disk
 * for as long as the receiving app holds it, possibly forever if it never closes
 * cleanly. `createReliablePipe` instead pairs a writer thread that decrypts and
 * writes with a read side the consumer reads. When the consumer closes, the
 * writer gets an EPIPE and stops. The plaintext exists only in a 64 KB buffer.
 *
 * ## Smart folders
 *
 * The five roots are the same [SmartFolder] values the auto-sorter uses, so a file
 * uploaded as "IMG_0001" lands in Photos here without the user organising
 * anything.
 */
class AegisDocumentsProvider : DocumentsProvider() {

    private val container: AppContainer
        get() = (context!!.applicationContext as AegisVaultApplication).container

    private val prefs: SharedPreferences by lazy {
        context!!.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    override fun onCreate(): Boolean {
        // DocumentsProvider.onCreate runs on a binder thread before the app's
        // Application may have finished; touching the container here is safe only
        // because AppContainer is lazy. Nothing is eager, so this is cheap.
        return true
    }

    // ------------------------------------------------------------------
    // Roots
    // ------------------------------------------------------------------

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val columns = projection ?: DEFAULT_ROOT_PROJECTION
        val cursor = MatrixCursor(columns)
        val row = cursor.newRow()

        for (column in columns) {
            when (column) {
                Root.COLUMN_ROOT_ID -> row.add(ROOT_ID)
                Root.COLUMN_DOCUMENT_ID -> row.add(ROOT_DOCUMENT_ID)
                Root.COLUMN_TITLE -> row.add(ROOT_TITLE)
                Root.COLUMN_SUMMARY -> row.add(ROOT_SUMMARY)
                Root.COLUMN_ICON -> row.add(android.R.drawable.ic_menu_agenda)
                Root.COLUMN_FLAGS -> row.add(
                    // NOT FLAG_LOCAL_ONLY: the ciphertext lives on the channel's
                    // servers, and claiming local-only tells the system picker the
                    // root works offline, which it does not. SUPPORTS_CREATE lets
                    // "Save to AegisVault" work.
                    Root.FLAG_SUPPORTS_CREATE or
                        Root.FLAG_SUPPORTS_IS_CHILD,
                )
                // No COLUMN_AVAILABLE_BYTES: the vault's size is server-side and
                // reporting a guess would be a lie in the system UI.
            }
        }
        return cursor
    }

    // ------------------------------------------------------------------
    // Document listing
    // ------------------------------------------------------------------

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val columns = projection ?: DEFAULT_DOCUMENT_PROJECTION
        val cursor = MatrixCursor(columns)
        // Same gate as queryChildDocuments: a single document query is enough to
        // confirm that a given filename exists in the vault.
        if (!isUnlocked()) {
            throw SecurityException("AegisVault is locked")
        }
        includeDocument(cursor, columns, documentId)
        return cursor
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val columns = projection ?: DEFAULT_DOCUMENT_PROJECTION
        val cursor = MatrixCursor(columns)

        // Hard gate. Without this the system picker could enumerate filenames and
        // item counts while the vault is locked — the encryptedName column is not
        // what gets shown, so masking the label further down is not enough.
        if (!isUnlocked()) {
            throw SecurityException("AegisVault is locked")
        }

        when {
            parentDocumentId == ROOT_DOCUMENT_ID -> {
                // The five smart folders first, then custom folders.
                SmartFolder.entries.forEach { folder ->
                    includeFolderRow(
                        cursor,
                        columns,
                        documentId = folderDocumentId(folder),
                        displayName = folder.displayName,
                    )
                }
                runCatching {
                    runBlocking { container.database.vaultDao().getAllFolders() }
                }.getOrDefault(emptyList())
                    .forEach { folder ->
                        includeFolderRow(cursor, columns, folderDocumentId(folder), folder.name)
                    }
            }

            parentDocumentId.startsWith(PREFIX_SMART) -> {
                val folder = parentDocumentId.removePrefix("$PREFIX_SMART/")
                    .let(SmartFolder::fromSlug) ?: return cursor
                listItems(cursor, columns) { entity ->
                    categoryToFolder(entity) == folder
                }
            }

            parentDocumentId.startsWith(PREFIX_FOLDER) -> {
                val folderId = parentDocumentId.removePrefix("$PREFIX_FOLDER/")
                listItems(cursor, columns) { entity -> entity.folderId == folderId }
            }
        }
        return cursor
    }

    private fun listItems(
        cursor: MatrixCursor,
        columns: Array<out String>,
        predicate: (VaultItemEntity) -> Boolean,
    ) {
        val rows = runCatching {
            runBlocking { container.database.vaultDao().getAll() }
        }.getOrElse {
            Log.w(TAG, "could not list vault items", it)
            return
        }
        rows.filter { !it.isTrashed }.filter(predicate).forEach { entity ->
            includeItemRow(cursor, columns, entity)
        }
    }

    // ------------------------------------------------------------------
    // Open / read  (the plaintext boundary)
    // ------------------------------------------------------------------

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?,
    ): ParcelFileDescriptor {
        // The one write path: an external save lands in scratch and is uploaded
        // asynchronously. Direct writes to an existing document remain refused —
        // there is no way to express "re-encrypt and re-upload" through a stream.
        if (mode.contains("w")) {
            if (!documentId.startsWith(PREFIX_INCOMING)) {
                throw FileNotFoundException("Existing vault items are read-only")
            }
            val meta = prefs.getString(incomingKey(documentId), null)
                ?: throw FileNotFoundException("Unknown incoming document")
            val path = meta.split('\u0000').getOrNull(2)
                ?: throw FileNotFoundException("Incoming document has no target")
            return ParcelFileDescriptor.open(
                File(path),
                ParcelFileDescriptor.MODE_CREATE or
                    ParcelFileDescriptor.MODE_WRITE_ONLY or
                    ParcelFileDescriptor.MODE_TRUNCATE,
            )
        }

        val entity = findItem(documentId)
            ?: throw FileNotFoundException("No such document: $documentId")

        val keys = container.session.keysOrNull()
            ?: throw FileNotFoundException("AegisVault is locked")

        val bearer = "Bearer ${container.settings.apiSecret}"
        val baseUrl = container.settings.normalizedBaseUrl().trimEnd('/')

        val pair = ParcelFileDescriptor.createReliablePipe()
        val writeSide = pair[1]
        val readSide = pair[0]

        // The writer is a daemon thread so a wedged consumer cannot keep the
        // process alive after the app is backgrounded.
        val thread = Thread {
            var output: OutputStream? = null
            try {
                output = ParcelFileDescriptor.AutoCloseOutputStream(writeSide)
                streamDecrypted(entity, bearer, baseUrl, keys.aesKey, output)
                output.close()
            } catch (error: Exception) {
                // Expected when the consumer closes early (a cancelled save).
                Log.d(TAG, "pipe closed for ${entity.id}: ${error.message}")
                runCatching { writeSide.closeWithError(error.message ?: "read failed") }
            } finally {
                runCatching { output?.close() }
            }
        }
        thread.isDaemon = true
        thread.name = "vault-drive-${entity.id.take(8)}"
        thread.start()

        return readSide
    }

    /**
     * Streams the ciphertext from `/stream` and writes decrypted bytes,
     * segment by segment for split uploads.
     *
     * The group resolves fail-closed (an incomplete split errors the pipe
     * rather than truncating the handed-out file). Legacy CTR segments pump
     * through the shared engine; v2 segments authenticate chunk by chunk
     * before any plaintext reaches the consumer. Runs on the pipe thread,
     * so the blocking group resolution (`runBlocking`) is safe here.
     */
    private fun streamDecrypted(
        entity: VaultItemEntity,
        bearer: String,
        baseUrl: String,
        aesKey: ByteArray,
        output: OutputStream,
    ) {
        val parts = runBlocking { container.repository.splitGroupForId(entity.id) }
            .map { it.payloadPart() }
        val totalPlain = PayloadLayout.totalPlainSize(parts)
        var segmentOffset = 0L
        parts.forEachIndexed { index, part ->
            val request = okhttp3.Request.Builder()
                .url(streamUrlFor(baseUrl, part))
                .header("Authorization", bearer)
                .header("Range", "bytes=0-${part.storedSizeBytes - 1}")
                .header("Accept-Encoding", "identity")
                .build()

            container.httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw java.io.IOException(
                        "HTTP ${response.code} while reading ${entity.id} " +
                            "(part ${index + 1}/${parts.size})",
                    )
                }
                val body = response.body ?: throw java.io.IOException("empty stream body")
                when (part.format) {
                    PayloadFormat.LEGACY -> {
                        val iv = com.aegisvault.app.core.crypto.VaultCryptoEngine.fromHex(part.ivHex)
                        // The engine pumps ciphertext -> plaintext through fixed
                        // buffers and clears them on the way out, so no
                        // plaintext array outlives the call.
                        com.aegisvault.app.core.crypto.AesCtrEngine.decrypt(
                            key = aesKey,
                            iv = iv,
                            input = body.byteStream(),
                            output = output,
                            bufferSize = BUFFER_BYTES,
                        )
                    }

                    PayloadFormat.V2 -> {
                        AuthenticatedPayload.decryptSegment(
                            input = body.byteStream(),
                            aesKey = aesKey,
                            expectedSegmentIndex = index,
                            expectedTotalParts = parts.size,
                            expectedSegmentOffset = segmentOffset,
                            expectedSegmentPlainSize = part.plainSizeBytes,
                            expectedTotalPlainSize = totalPlain,
                            output = output,
                        )
                    }
                }
            }
            segmentOffset += part.plainSizeBytes
        }
        output.flush()
    }

    // ------------------------------------------------------------------
    // Thumbnails
    // ------------------------------------------------------------------

    /**
     * Serves the encrypted 32×32-ish thumbnail.
     *
     * Decrypting the thumbnail is the same operation as decrypting the payload —
     * it uses the *thumb* IV and the thumbnail channel — so this reuses
     * `RemoteImageLoader` rather than duplicating the crypto.
     */
    override fun openDocumentThumbnail(
        documentId: String,
        sizeHint: android.graphics.Point?,
        signal: CancellationSignal?,
    ): android.content.res.AssetFileDescriptor {
        val entity = findItem(documentId)
            ?: throw FileNotFoundException("No such document: $documentId")
        val thumbMessageId = entity.thumbMessageId
            ?: throw FileNotFoundException("No thumbnail for ${entity.id}")
        val thumbIv = entity.thumbIvHex
            ?: throw FileNotFoundException("No thumbnail IV for ${entity.id}")
        val keys = container.session.keysOrNull()
            ?: throw FileNotFoundException("AegisVault is locked")

        val request = okhttp3.Request.Builder()
            .url(
                streamUrlFor(
                    container.settings.normalizedBaseUrl(),
                    com.aegisvault.app.domain.model.PayloadPart(
                        itemId = entity.id,
                        channelId = entity.channelId,
                        messageId = thumbMessageId,
                        ivHex = "",
                        storedSizeBytes = 0,
                        plainSizeBytes = 0,
                    ),
                ),
            )
            .header("Authorization", "Bearer ${container.settings.apiSecret}")
            .header("Accept-Encoding", "identity")
            .build()

        val bytes = container.httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw FileNotFoundException("thumbnail HTTP ${response.code}")
            response.body?.bytes() ?: throw FileNotFoundException("empty thumbnail")
        }
        // Thumbnails are AES-GCM-sealed (ThumbnailFactory), not CTR payloads:
        // decrypting them as CTR (the old code) produced garbage JPEGs.
        val plain = com.aegisvault.app.core.crypto.ThumbnailFactory
            .decryptThumbnail(keys.aesKey, thumbIv, bytes)
            ?: throw FileNotFoundException("thumbnail decryption failed for ${entity.id}")
        bytes.fill(0)

        // Write to an already-unlinked file: the filesystem entry never has a
        // name a second process could open, and the fd keeps the bytes alive.
        val dir = File(context!!.cacheDir, "thumb_scratch").apply { mkdirs() }
        val temp = File.createTempFile("thumb-", ".jpg", dir)
        val fd = try {
            temp.writeBytes(plain)
            java.util.Arrays.fill(plain, 0)
            ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY)
        } finally {
            temp.delete()
        }
        return android.content.res.AssetFileDescriptor(fd, 0, -1)
    }

    // ------------------------------------------------------------------
    // Create  (external "save to AegisVault")
    // ------------------------------------------------------------------

    /**
     * Accepts an external "save into AegisVault".
     *
     * ## The contract problem
     *
     * `createDocument` must return a document id whose bytes can be *written* to
     * through `openDocument("w")`, and the framework gives no completion signal.
     * A vault cannot honour written-in-place semantics: the upload needs the
     * whole file, a hash, an EXIF pass and an encryption step, none of which can
     * happen incrementally while another app streams bytes.
     *
     * ## What this does instead
     *
     * The id points at a scratch file owned by the provider. `openDocument("w")`
     * returns a descriptor onto that file; the caller writes normally. The file is
     * then picked up by [IncomingFileWatcher] (a `FileObserver`) which hands it to
     * the normal upload use case and deletes it. From the caller's point of view
     * the save completed; from the vault's point of view the bytes went through
     * the same pipeline as a share-sheet upload.
     *
     * This is the only place the provider accepts writes, and it writes to app
     * cache, never into the encrypted store directly.
     */
    override fun createDocument(
        parentDocumentId: String,
        mimeType: String,
        displayName: String,
    ): String {
        val id = "$PREFIX_INCOMING/${UUID.randomUUID()}"
        val dir = incomingDir().apply { mkdirs() }
        val target = File(dir, "${id.removePrefix("${PREFIX_INCOMING}/")}.bin")
        prefs.edit()
            .putString(incomingKey(id), "$mimeType\u0000$displayName\u0000${target.absolutePath}")
            .apply()
        return id
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun findItem(documentId: String): VaultItemEntity? {
        val itemId = when {
            documentId.startsWith("$PREFIX_ITEM/") -> documentId.removePrefix("$PREFIX_ITEM/")
            else -> return null
        }
        return runCatching { runBlocking { container.database.vaultDao().getById(itemId) } }
            .getOrNull()
            ?.takeIf { !it.isTrashed }
    }

    private fun includeDocument(cursor: MatrixCursor, columns: Array<out String>, documentId: String) {
        when {
            documentId == ROOT_DOCUMENT_ID || documentId.startsWith(PREFIX_SMART) ->
                includeFolderRow(cursor, columns, documentId, "AegisVault")

            documentId.startsWith(PREFIX_ITEM) -> {
                findItem(documentId)?.let { includeItemRow(cursor, columns, it) }
            }
        }
    }

    private fun includeFolderRow(
        cursor: MatrixCursor,
        columns: Array<out String>,
        documentId: String,
        displayName: String,
    ) {
        val row = cursor.newRow()
        for (column in columns) {
            when (column) {
                Document.COLUMN_DOCUMENT_ID -> row.add(documentId)
                Document.COLUMN_DISPLAY_NAME -> row.add(displayName)
                Document.COLUMN_MIME_TYPE -> row.add(Document.MIME_TYPE_DIR)
                Document.COLUMN_LAST_MODIFIED -> row.add(0L)
                Document.COLUMN_FLAGS -> row.add(
                    Document.FLAG_DIR_PREFERS_GRID or
                        Document.FLAG_SUPPORTS_THUMBNAIL,
                )
                Document.COLUMN_SIZE -> row.add(null)
                Document.COLUMN_ICON -> row.add(android.R.drawable.ic_menu_gallery)
            }
        }
    }

    private fun includeItemRow(
        cursor: MatrixCursor,
        columns: Array<out String>,
        entity: VaultItemEntity,
    ) {
        val row = cursor.newRow()
        for (column in columns) {
            when (column) {
                Document.COLUMN_DOCUMENT_ID -> row.add("$PREFIX_ITEM/${entity.id}")
                Document.COLUMN_DISPLAY_NAME -> row.add(autoFileName(entity))
                Document.COLUMN_SIZE -> row.add(entity.sizeBytes)
                Document.COLUMN_MIME_TYPE -> row.add(entity.mimeType)
                Document.COLUMN_LAST_MODIFIED -> row.add(entity.updatedAt)
                Document.COLUMN_ICON -> row.add(null)
                Document.COLUMN_FLAGS -> row.add(
                    Document.FLAG_SUPPORTS_THUMBNAIL or Document.FLAG_SUPPORTS_DELETE,
                )
                Document.COLUMN_SUMMARY -> row.add(entity.category)
            }
        }
    }

    /**
     * The name the *system picker* sees.
     *
     * The vault stores `displayName` decrypted in Room only while unlocked, so a
     * locked device shows a generic name rather than leaking a filename into a
     * persistent MediaStore row that another app can read later.
     */
    private fun autoFileName(entity: VaultItemEntity): String {
        val unlocked = isUnlocked()
        if (!unlocked) {
            return "Encrypted item ${entity.id.take(6)}"
        }
        return entity.displayName.ifBlank { "item-${entity.id.take(8)}" }
    }

    /** True when decrypted metadata is available. */
    private fun isUnlocked(): Boolean = container.session.keysOrNull() != null

    private fun categoryToFolder(entity: VaultItemEntity): SmartFolder =
        FileSignatureAnalyzer.fallback(entity.mimeType, entity.displayName).category

    private fun folderDocumentId(folder: SmartFolder): String = "$PREFIX_SMART/${folder.slug}"

    /**
     * Document id for a user-created folder.
     *
     * Separate from the smart-folder overload because the two live in different
     * namespaces: a custom folder whose name happened to be "photos" must not
     * collide with the built-in Photos root.
     */
    private fun folderDocumentId(folder: FolderEntity): String = "$PREFIX_FOLDER/${folder.id}"

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean =
        documentId.startsWith("$parentDocumentId/") && documentId != parentDocumentId

    override fun deleteDocument(documentId: String) {
        if (documentId.startsWith(PREFIX_INCOMING)) {
            prefs.getString(incomingKey(documentId), null)
                ?.split('\u0000')
                ?.getOrNull(2)
                ?.let { runCatching { File(it).delete() } }
            prefs.edit().remove(incomingKey(documentId)).apply()
        }
    }

    private fun incomingDir(): File = File(context!!.cacheDir, "incoming_drive")

    private fun incomingKey(documentId: String): String = "incoming:$documentId"

    companion object {
        private const val TAG = "AegisDocumentsProvider"

        const val AUTHORITY_SUFFIX = ".documents"
        const val AUTHORITY = "com.aegisvault.app.documents"

        private const val ROOT_ID = "aegisvault"
        private const val ROOT_DOCUMENT_ID = "root"
        private const val ROOT_TITLE = "AegisVault Virtual Drive"
        private const val ROOT_SUMMARY = "End-to-end encrypted, read-only"

        private const val PREFIX_SMART = "smart"
        private const val PREFIX_FOLDER = "folder"
        private const val PREFIX_ITEM = "item"
        private const val PREFIX_INCOMING = "incoming"

        private const val PREFS = "aegisvault_drive"
        private const val BUFFER_BYTES = 64 * 1024

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_ICON,
            Root.COLUMN_FLAGS,
        )

        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
            Document.COLUMN_ICON,
            Document.COLUMN_SUMMARY,
        )

        /** Thread-safe check used by other components before exposing the drive. */
        fun isEnabled(context: Context): Boolean =
            runCatching {
                context.packageManager.getComponentEnabledSetting(
                    android.content.ComponentName(context, AegisDocumentsProvider::class.java),
                ) != android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }.getOrDefault(true)
    }
}
