package com.aegisvault.app.drive

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.aegisvault.app.AegisVaultApplication
import com.aegisvault.app.core.crypto.AuthenticatedPayload
import com.aegisvault.app.core.media.FileSignatureAnalyzer
import com.aegisvault.app.core.media.FileSignatureAnalyzer.SmartFolder
import com.aegisvault.app.core.player.streamUrlFor
import com.aegisvault.app.domain.model.PayloadFormat
import com.aegisvault.app.domain.model.PayloadLayout
import com.aegisvault.app.core.security.ScreenGuard
import com.aegisvault.app.data.local.VaultItemEntity
import com.aegisvault.app.ui.picker.VaultPickerScreen
import com.aegisvault.app.data.prefs.ThemePreferences
import com.aegisvault.app.ui.theme.AegisVaultTheme
import com.aegisvault.app.ui.theme.ThemeMode
import com.aegisvault.app.ui.picker.PickerState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The gallery-like chooser other apps see.
 *
 * ## Why this exists when the DocumentsProvider already exists
 *
 * A `DocumentsProvider` is only reachable through the Storage Access Framework
 * picker, which many apps — especially ones written before SAF — never open. They
 * call `ACTION_GET_CONTENT` or `ACTION_PICK` and expect a gallery. Without this
 * activity the vault is simply absent from those apps' file dialogs.
 *
 * ## The flow
 *
 *  1. the caller's MIME type decides which smart folder opens first
 *  2. if the vault is locked, unlock is required before any filename is shown
 *  3. the user picks one or many items
 *  4. each pick is decrypted into a `FileProvider`-backed temp file
 *  5. the result URI is returned to the caller
 *  6. the temp files are deleted five minutes later, whatever happens
 *
 * ## Why the plaintext temp file is unavoidable here
 *
 * `ACTION_GET_CONTENT` returns a `content://` URI, and the receiving app may read
 * it at any point in the following minutes or hours. There is no pipe that
 * survives an activity result. The mitigation is not "avoid the file" but
 * "bound its lifetime": the file lives in an app-private `cacheDir` subtree
 * exposed only through a non-exported `FileProvider`, and a scheduled cleanup
 * removes it after [SHARE_TTL_MINUTES] even if the user never returns.
 */
class VaultPickerActivity : ComponentActivity() {

    private var pickerThemeMode by mutableStateOf(ThemeMode.SYSTEM)

    private val container by lazy {
        (application as AegisVaultApplication).container
    }

    /** What the caller asked for, resolved to a starting folder. */
    private var startFolder by mutableStateOf(SmartFolder.PHOTOS)

    /** True when the caller accepts more than one item. */
    private var allowMultiple = true

    private var pickerState by mutableStateOf<PickerState>(PickerState.Loading)

    private var selected = mutableStateOf<Set<String>>(emptySet())

    private val cleanupHandler = Handler(Looper.getMainLooper())

    /**
     * Unlocks in place.
     *
     * An earlier version launched MainActivity for the unlock. That cannot work:
     * MainActivity runs in its own task, never calls `setResult`, and this picker
     * would block on a cancelled future forever. The PIN is therefore verified
     * here, through the same [VaultKeyStore] the unlock screen uses, and the picker
     * simply re-renders when it succeeds.
     */
    private fun submitPin(pin: String) {
        if (pin.length < 6 || unlocking.value) return
        unlocking.value = true
        lifecycleScope.launch {
            val chars = pin.toCharArray()
            val vaultKey = try {
                withContext(Dispatchers.Default) { container.keyStore.unlock(chars) }
            } finally {
                chars.fill('\u0000')
            }
            unlocking.value = false
            if (vaultKey == null) {
                pickerState = PickerState.Error("Wrong PIN")
                return@launch
            }
            container.session.unlock(vaultKey)
            vaultKey.fill(0)
            container.session.keysOrNull()?.metaKey?.let(container.repository::bindCodec)
            // Same rehydrate as the main unlock path: lock() wipes titles.
            runCatching { container.repository.restoreNames() }
            loadItems()
        }
    }

    /** True while PBKDF2 is running, so the button can show progress. */
    private val unlocking = mutableStateOf(false)


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Screenshots of someone else's photo library are exactly the leak this
        // app exists to prevent.
        ScreenGuard.enable(this)

        // A previous process may have died before its five-minute timer fired and
        // left plaintext behind. Every entry into the picker starts from a clean
        // slate rather than trusting the last one's cleanup.
        sweepStaleShares(this)

        val requestedType = intent.type ?: "*/*"
        allowMultiple = intent.getBooleanExtra(EXTRA_ALLOW_MULTIPLE, true)
        startFolder = folderForMime(requestedType)

        // The picker is a separate entry point from MainActivity, so it follows
        // the same persisted theme preference (starting at System, which matches
        // the OS window background, until DataStore answers).
        lifecycleScope.launch {
            ThemePreferences(this@VaultPickerActivity).themeMode.collect { mode ->
                pickerThemeMode = mode
            }
        }

        setContent {
            AegisVaultTheme(mode = pickerThemeMode) {
            VaultPickerScreen(
                state = pickerState,
                folder = startFolder,
                allowMultiple = allowMultiple,
                selected = selected.value,
                onFolderChange = { folder ->
                    startFolder = folder
                    loadItems()
                },
                onToggle = { id ->
                    val current = selected.value
                    selected.value = if (id in current) {
                        current - id
                    } else if (allowMultiple) {
                        current + id
                    } else {
                        setOf(id)
                    }
                },
                onConfirm = { confirmSelection() },
                onCancel = {
                    setResult(Activity.RESULT_CANCELED)
                    finish()
                },
                onUnlock = ::submitPin,
                unlocking = unlocking.value,
            )
            }
        }

        if (container.session.keysOrNull() == null) {
            // The picker must not reveal filenames while locked, so it shows a PIN
            // prompt rather than a blurred list behind a dialog.
            pickerState = PickerState.Locked
        } else {
            loadItems()
        }
    }

    private fun folderForMime(mime: String?): SmartFolder = when {
        mime == null -> SmartFolder.PHOTOS
        mime.startsWith("image/") -> SmartFolder.PHOTOS
        mime.startsWith("video/") -> SmartFolder.VIDEOS
        mime.startsWith("audio/") -> SmartFolder.AUDIO
        mime == "application/pdf" -> SmartFolder.DOCUMENTS
        mime.contains("word") || mime.contains("sheet") || mime.contains("presentation") ->
            SmartFolder.DOCUMENTS
        else -> SmartFolder.PHOTOS
    }

    private fun loadItems() {
        pickerState = PickerState.Loading
        lifecycleScope.launch {
            val rows = withContext(Dispatchers.IO) {
                runCatching { container.database.vaultDao().getAll() }
                    .getOrDefault(emptyList())
            }
            pickerState = PickerState.Ready(
                rows.filter { !it.isTrashed && folderOf(it) == startFolder },
            )
        }
    }

    private fun folderOf(entity: VaultItemEntity): SmartFolder =
        FileSignatureAnalyzer.fallback(entity.mimeType, entity.displayName).category

    /**
     * Decrypts the chosen items to shareable files and returns them.
     *
     * Sequential rather than parallel on purpose: decrypting five 20 MB photos at
     * once spikes memory on a 3 GB phone, and the caller is blocked on this
     * activity anyway, so throughput gains would be invisible.
     */
    private fun confirmSelection() {
        val ids = selected.value
        if (ids.isEmpty()) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }
        pickerState = PickerState.Decrypting

        lifecycleScope.launch {
            val keys = container.session.keysOrNull()
            if (keys == null) {
                setResult(Activity.RESULT_CANCELED)
                finish()
                return@launch
            }

            val dao = container.database.vaultDao()
            val shareDir = shareDir()
            shareDir.mkdirs()

            val uris = mutableListOf<Uri>()
            for (id in ids) {
                val entity = withContext(Dispatchers.IO) { dao.getById(id) } ?: continue
                val file = withContext(Dispatchers.IO) {
                    decryptToShareFile(entity, keys.aesKey, shareDir)
                } ?: continue
                uris += FileProvider.getUriForFile(
                    this@VaultPickerActivity,
                    "$packageName.fileprovider",
                    file,
                )
            }

            if (uris.isEmpty()) {
                setResult(Activity.RESULT_CANCELED)
                finish()
                return@launch
            }

            scheduleCleanup(shareDir)

            val result = Intent().apply {
                if (uris.size == 1) {
                    data = uris.first()
                } else {
                    clipData = ClipData.newRawUri("AegisVault", uris.first()).apply {
                        uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                    }
                }
                // The receiving app needs read access to the temp files; this
                // grant is scoped to the URIs and dies with the receiving task.
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            setResult(Activity.RESULT_OK, result)
            finish()
        }
    }

    /**
     * Decrypts [entity] straight to a file in [dir].
     *
     * Streamed, not buffered. An earlier version called `loadPlainBytes` and wrote
     * the array, which capped shares at the in-memory limit and — worse — allocated
     * the whole plaintext in the heap on a device that may only have a few hundred
     * MB free. A 200 MB video would OOM the picker and take the process with it.
     * `AesCtrEngine.decrypt` pumps through a fixed buffer instead, so peak memory is
     * that buffer regardless of file size.
     */
    private suspend fun decryptToShareFile(
        entity: VaultItemEntity,
        aesKey: ByteArray,
        dir: File,
    ): File? = runCatching {
        // Split uploads share out whole or not at all: resolve the group
        // fail-closed first, then stream each segment into the share file.
        val parts = container.repository.splitGroupForId(entity.id).map { it.payloadPart() }
        val totalPlain = PayloadLayout.totalPlainSize(parts)

        // A share is a temp copy in cacheDir; a multi-gigabyte one would fill the
        // disk and get the whole share directory evicted mid-read by the receiver.
        if (totalPlain > MAX_SHARE_BYTES) {
            throw java.io.IOException(
                "File is ${totalPlain / (1024 * 1024)} MB, above the share limit",
            )
        }
        val safeName = entity.displayName
            .replace(Regex("[^A-Za-z0-9._ -]"), "_")
            .ifBlank { "vault-${entity.id.take(8)}" }
        val target = File(dir, "${System.currentTimeMillis()}-$safeName")

        // Written to a sibling temp file and renamed, so a failure halfway
        // through cannot leave a truncated file that looks shareable.
        val partial = File(dir, "${target.name}.part")
        try {
            partial.outputStream().use { output ->
                var segmentOffset = 0L
                parts.forEachIndexed { index, part ->
                    val response = container.httpClient.newCall(
                        okhttp3.Request.Builder()
                            .url(streamUrlFor(container.settings.normalizedBaseUrl(), part))
                            .header(
                                "Authorization",
                                "Bearer ${container.settings.apiSecret}",
                            )
                            .build(),
                    ).execute()
                    response.use {
                        if (!response.isSuccessful) {
                            throw java.io.IOException(
                                "HTTP ${response.code} (part ${index + 1}/${parts.size})",
                            )
                        }
                        val body = response.body ?: throw java.io.IOException("Empty stream")
                        when (part.format) {
                            PayloadFormat.LEGACY -> {
                                val iv = com.aegisvault.app.core.crypto.VaultCryptoEngine
                                    .fromHex(part.ivHex)
                                com.aegisvault.app.core.crypto.AesCtrEngine.decrypt(
                                    aesKey,
                                    iv,
                                    body.byteStream(),
                                    output,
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
            }
            if (!partial.renameTo(target)) throw java.io.IOException("rename failed")
        } finally {
            runCatching { partial.delete() }
        }
        target
    }.onFailure { Log.w(TAG, "could not decrypt ${entity.id} for sharing", it) }.getOrNull()

    /**
     * Deletes the shared copies after five minutes.
     *
     * A `Handler` rather than WorkManager: the delay is five minutes, the process
     * is usually alive for it, and a persistent worker for a cache cleanup would
     * outlive the relevance of the data it is deleting. If the process dies first,
     * the next [sweepStaleShares] on launch catches the leftovers.
     */
    private fun scheduleCleanup(dir: File) {
        cleanupHandler.postDelayed(
            { runCatching { dir.deleteRecursively() } },
            TimeUnit.MINUTES.toMillis(SHARE_TTL_MINUTES),
        )
    }

    private fun shareDir(): File = File(cacheDir, "vault_picker_share")

    override fun onDestroy() {
        cleanupHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "VaultPickerActivity"

        /** Extra read by [VaultPickerScreen]; defaults to multi-select. */
        const val EXTRA_ALLOW_MULTIPLE = "android.intent.extra.ALLOW_MULTIPLE"

        /** How long a decrypted share copy survives. */
        const val SHARE_TTL_MINUTES = 5L

        /**
         * Refuse to materialise a file larger than this for a share.
         *
         * Not a memory limit any more (decryption streams), a *disk* limit: the
         * copy is uncompressed plaintext in cacheDir and has to survive five
         * minutes while another app reads it.
         */
        private const val MAX_SHARE_BYTES = 512L * 1024 * 1024

        /**
         * Removes any share copies left by a process that died before its timer.
         *
         * Called from [onCreate], so every entry into the picker begins clean and
         * a process killed mid-share cannot leave plaintext cached indefinitely.
         */
        fun sweepStaleShares(activity: Activity) {
            runCatching {
                File(activity.cacheDir, "vault_picker_share").deleteRecursively()
            }.onFailure { Log.w(TAG, "could not sweep stale shares", it) }
        }
    }
}
