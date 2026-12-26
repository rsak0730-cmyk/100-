package com.aegisvault.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.material.icons.outlined.GppBad
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.aegisvault.app.core.security.AutoLockController
import com.aegisvault.app.core.security.DuressVault
import com.aegisvault.app.core.security.SignatureVerifier
import com.aegisvault.app.core.security.StealthManager
import com.aegisvault.app.ui.screens.calculator.CalculatorScreen
import com.aegisvault.app.core.security.BiometricGate
import com.aegisvault.app.core.security.ScreenGuard
import com.aegisvault.app.di.containerFactory
import com.aegisvault.app.domain.usecase.DeleteOriginalRequest
import com.aegisvault.app.ui.navigation.AegisNavHost
import com.aegisvault.app.ui.screens.unlock.UnlockViewModel
import com.aegisvault.app.ui.theme.AegisVaultTheme
import com.aegisvault.app.ui.theme.ThemeMode
import com.aegisvault.app.ui.theme.NeumTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.core.security.AppLockVerifier
import com.aegisvault.app.ui.screens.applock.AppLockGateScreen

/**
 * The single Activity.
 *
 * Responsibilities that must live here rather than in Compose:
 *  - `FLAG_SECURE` before the first frame,
 *  - the biometric prompt (needs a `FragmentActivity` + a stable prompt handle),
 *  - `ActivityResult` pickers and the share-sheet intake,
 *  - auto-lock timing (it tracks window lifecycle, which Compose does not own),
 *  - collecting the persisted theme before the first composition.
 */
/**
 * The user's accent override (Profile -> Personalization) as a Compose
 * color, or null when the theme palette should be used untouched.
 */
@Composable
private fun containerAccentOverride(container: AppContainer): Color? {
    val settingsState by container.settings.state.collectAsStateWithLifecycle()
    val argb = settingsState.accentColorArgb
    if (argb == 0) return null
    return Color(
        red = ((argb shr 16) and 0xFF) / 255f,
        green = ((argb shr 8) and 0xFF) / 255f,
        blue = (argb and 0xFF) / 255f,
        alpha = ((argb ushr 24) and 0xFF) / 255f,
    )
}

class MainActivity : AppCompatActivity() {

    private lateinit var biometricGate: BiometricGate
    private lateinit var autoLock: AutoLockController
    private lateinit var unlockViewModel: UnlockViewModel

    /**
     * Created through the provider rather than the `viewModel()` composable.
     *
     * `viewModel()` is a @Composable function and `onCreate` is not a composable
     * context, so it cannot be used here. Building it from the same
     * [containerFactory] keeps a single construction path, and scoping it to the
     * activity's ViewModelStore still gives the normal survive-config-change
     * behaviour.
     */
    private fun obtainUnlockViewModel(): UnlockViewModel =
        ViewModelProvider(this, containerFactory(container) { UnlockViewModel(it) })[UnlockViewModel::class.java]

    private lateinit var photoPicker: ActivityResultLauncher<PickVisualMediaRequest>
    private lateinit var documentPicker: ActivityResultLauncher<Array<String>>
    private lateinit var folderPicker: ActivityResultLauncher<Uri?>

    /**
     * Launches `MediaStore`'s delete confirmation.
     *
     * Must go through `registerForActivityResult`: the legacy
     * `startIntentSenderForResult` path is deprecated and, on API 34+, a
     * `singleTask` activity can be recreated while the dialog is up, which is
     * exactly when an unregistered code path loses the callback.
     */
    private lateinit var deleteOriginalLauncher: ActivityResultLauncher<IntentSenderRequest>

    /** The request currently being confirmed, so the result can be matched to it. */
    private var deleteConsent: DeleteOriginalRequest.Consent? = null

    /** URIs handed over by the share sheet, in the order the user shared them. */
    private var sharedUris by mutableStateOf<List<String>>(emptyList())

    /** Deep-link tab from a launcher shortcut (`open_tab` extra), consumed by the nav host. */
    private var externalTab by mutableStateOf<String?>(null)

    /** The active neomorphic theme; null until DataStore answers (one frame). */
    private var themeMode by mutableStateOf<ThemeMode?>(null)

    private val container get() = (application as AegisVaultApplication).container

    private lateinit var signatureVerdict: SignatureVerifier.Verdict
    private lateinit var stealth: StealthManager

    private val duress by lazy { com.aegisvault.app.core.security.DuressVault(this) }

    /**
     * True when the open vault is the decoy.
     *
     * Settings reads `repository.decoyActive` rather than this field — it has the
     * container, not the Activity — but this copy keeps the Activity's own
     * decisions (e.g. suppressing a real-vault prompt) from needing a lookup.
     */
    @Volatile
    var decoyActive: Boolean = false
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The window must be secure before any content is measured, otherwise the
        // recents thumbnail captures the first frame.
        ScreenGuard.enable(this)
        externalTab = intent.getStringExtra(EXTRA_OPEN_TAB)

        // Start following the persisted theme immediately, before the early-exit
        // screens below compose, so they render in the saved appearance instead
        // of a hardcoded default palette. Until the first DataStore emission
        // lands they use ThemeMode.SYSTEM, which matches the OS and the XML
        // window background (values / values-night), so there is no dark flash.
        lifecycleScope.launch {
            container.themePreferences.themeMode.collectLatest { mode ->
                if (mode != themeMode) themeMode = mode
            }
        }

        // Refuse to run from a repackaged APK. Checked before anything else so a
        // tampered build cannot reach the unlock screen at all.
        signatureVerdict = SignatureVerifier(this).verify()
        if (!signatureVerdict.trusted) {
            // Wrapped in the app theme like every other screen: previously this
            // composed outside AegisVaultTheme and read the static default
            // (dark) palette locals even on a light system.
            setContent {
                AegisVaultTheme(mode = themeMode ?: ThemeMode.SYSTEM, accentOverride = containerAccentOverride(container)) {
                    TamperedBuildScreen(signatureVerdict.reason)
                }
            }
            return
        }

        // A steal-your-phone attacker's first glimpse is the calculator.
        stealth = StealthManager(this)
        // `container.session.isUnlocked` is the escape hatch: once the calculator
        // has unlocked a vault it calls recreate(), and without this guard that
        // recreation would immediately show the calculator again.
        if (container.settings.stealthMode && !container.session.isUnlocked) {
            setContent {
                AegisVaultTheme(mode = themeMode ?: ThemeMode.SYSTEM, accentOverride = containerAccentOverride(container)) {
                    CalculatorScreen(
                        pinLength = 6,
                        onUnlock = ::tryUnlockFromCalculator,
                    )
                }
            }
            return
        }

        biometricGate = BiometricGate(this)
        autoLock = AutoLockController(
            graceMillis = AppLockVerifier.timeoutSecondsToGraceMs(
                container.settings.state.value.appLockTimeoutSeconds,
            ),
        )
        // Keep the background grace in step with the App Lock timeout setting.
        lifecycleScope.launch {
            container.settings.state.collect { settings ->
                autoLock.setGraceMillis(
                    AppLockVerifier.timeoutSecondsToGraceMs(settings.appLockTimeoutSeconds),
                )
            }
        }

        unlockViewModel = obtainUnlockViewModel()
        // The intruder capture needs a LifecycleOwner for CameraX, and a ViewModel
        // cannot hold one. The activity is the correct lifetime: a capture only
        // ever happens while the unlock screen is visible.
        unlockViewModel.lifecycleOwner = this
        unlockViewModel.setBiometricAvailability(biometricGate.canAuthenticate())

        registerLaunchers()

        // `setContent` must be called from onCreate directly: it is a @Composable
        // host entry point and cannot legally be invoked from inside a coroutine.
        // The theme therefore starts at ThemeMode.SYSTEM (the default) and is
        // corrected on the first DataStore emission. System mode already matches
        // the OS and the XML window background, so only an explicit Light/Dark
        // saved choice can show a brief first-frame correction; a blocking
        // DataStore read on the main thread to avoid it is not worth the jank.
        setContent {
            val active = themeMode ?: ThemeMode.default
            AegisVaultTheme(mode = active, accentOverride = containerAccentOverride(container)) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background),
                ) {
                    // App Lock gate: when configured, nothing else renders —
                    // not even the intro or auth flow — until the separate
                    // App Lock PIN (or chosen biometrics) passes. Passing is
                    // per-process: a cold start always gates again.
                    val appLockSettings by container.settings.state.collectAsStateWithLifecycle()
                    var appLockPassed by remember { mutableStateOf(false) }
                    if (appLockSettings.appLockConfigured && !appLockPassed) {
                        AppLockGateScreen(
                            container = container,
                            onUnlocked = { appLockPassed = true },
                        )
                    } else {
                        AegisNavHost(
                        container = container,
                        unlockViewModel = unlockViewModel,
                        themeMode = active,
                        onSelectTheme = ::selectTheme,
                        onBiometricRequest = ::promptBiometrics,
                        onRequestPickFiles = ::openDocumentPicker,
                        onRequestPickKind = { kind -> openPickerForKind(kind) },
                        externalTab = externalTab,
                        onConsumeExternalTab = { externalTab = null },
                        sharedUris = sharedUris,
                        onConsumeSharedUris = { sharedUris = emptyList() },
                        )
                    }
                }
            }
        }

        // Anything written through the system picker is sitting in cacheDir as
        // plaintext. Drain it as soon as the vault is open — that is the first
        // moment the bytes can be encrypted.
        lifecycleScope.launch {
            // No wipe() here: `keysOrNull()` is the live session instance, not a
            // copy. Zeroing it would strand the open vault. The watcher only reads
            // these arrays.
            if (container.session.keysOrNull() != null) {
                com.aegisvault.app.drive.IncomingFileWatcher(this@MainActivity, container)
                    .runNow()
            }
        }


        observeOriginalDeletion()
    }

    // ------------------------------------------------------------------
    // Delete originals after upload
    // ------------------------------------------------------------------

    /**
     * Watches for the "originals can be removed now" request raised by the
     * upload flow and turns it into the platform's delete confirmation.
     *
     * The request sits on the container, not on a ViewModel: the vault
     * destination can be recreated between the upload finishing and this
     * collector running, and a destination-scoped ViewModel would leave the
     * prompt orphaned.
     */
    private fun observeOriginalDeletion() {
        lifecycleScope.launch {
            container.pendingOriginalDeletion.collect { request ->
                when (request) {
                    null -> Unit

                    is DeleteOriginalRequest.Direct -> {
                        container.deleteOriginalUseCase.deleteDirect(request.uris)
                        container.pendingOriginalDeletion.value = null
                    }

                    is DeleteOriginalRequest.Consent -> {
                        // The sender is single-use: consuming the request
                        // immediately keeps a second launch from throwing.
                        container.pendingOriginalDeletion.value = null
                        launchDeleteConsent(request)
                    }
                }
            }
        }
    }

    /** Launches the system delete dialog and honours the answer. */
    private fun launchDeleteConsent(request: DeleteOriginalRequest.Consent) {
        deleteConsent = request
        runCatching {
            deleteOriginalLauncher.launch(IntentSenderRequest.Builder(request.sender).build())
        }.onFailure {
            Log.w(TAG, "could not launch the delete-original consent dialog", it)
            deleteConsent = null
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // A second share while the app is already open must not be dropped.
        val incoming = extractSharedUris(intent)
        if (incoming.isNotEmpty()) sharedUris = incoming
        intent.getStringExtra(EXTRA_OPEN_TAB)?.let { externalTab = it }
    }

    // ------------------------------------------------------------------
    // Theme
    // ------------------------------------------------------------------

    private fun selectTheme(mode: ThemeMode) {
        lifecycleScope.launch { container.themePreferences.setThemeMode(mode) }
    }

    // ------------------------------------------------------------------
    // Launchers
    // ------------------------------------------------------------------

    private fun registerLaunchers() {
        // Modern photo picker: no permission needed on API 33+, and it survives
        // the Android 14 partial-access change.
        photoPicker = registerForActivityResult(
            ActivityResultContracts.PickMultipleVisualMedia(MAX_PICK),
        ) { uris ->
            // An empty result is the user backing out. It used to call
            // openDocumentPicker(), which launched this same picker again, so
            // pressing Back could never leave it.
            if (uris.isNotEmpty()) sharedUris = uris.map(Uri::toString)
        }

        documentPicker = registerForActivityResult(
            ActivityResultContracts.OpenMultipleDocuments(),
        ) { uris ->
            if (uris.isNotEmpty()) sharedUris = uris.map(Uri::toString)
        }

        // Folder import: walk the picked SAF tree (read-only) and hand every
        // file to the same upload intake as any other pick. Originals are
        // never moved/deleted — the tree is only read.
        folderPicker = registerForActivityResult(
            ActivityResultContracts.OpenDocumentTree(),
        ) { treeUri ->
            if (treeUri != null) {
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
                lifecycleScope.launch(Dispatchers.IO) {
                    val files = collectTreeFiles(treeUri)
                    if (files.isEmpty()) {
                        runOnUiThread {
                            Toast.makeText(
                                this@MainActivity,
                                "No files found in that folder",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    } else {
                        Log.i(TAG, "folder pick: ${files.size} files queued")
                        sharedUris = files.map(Uri::toString)
                    }
                }
            }
        }

        deleteOriginalLauncher = registerForActivityResult(
            ActivityResultContracts.StartIntentSenderForResult(),
        ) { result ->
            val pending = deleteConsent
            deleteConsent = null
            if (pending == null) return@registerForActivityResult
            // Both outcomes leave the files in the vault; a refusal only means
            // the originals stayed on disk, which is the safe direction to fail.
            if (result.resultCode == RESULT_OK) {
                Log.i(TAG, "originals confirmed for deletion (${pending.uris.size})")
            } else {
                Log.i(TAG, "user kept the originals")
            }
        }
    }

    /**
     * Opens the system file picker.
     *
     * The photo picker only lists photos and videos, so a vault could never be
     * handed a PDF, a track or a zip through the + button, and a failed launch
     * was swallowed silently. The document picker lists everything (photos,
     * videos, music, documents), so it is the primary path; the photo picker is
     * only a fallback, and if neither exists the user is told instead of left
     * tapping a button that does nothing.
     */
    /** Typed pickers for the Upload center chips. Each falls back to the
     *  all-files document picker, then to a toast — never a silent no-op. */
    private fun openPickerForKind(kind: com.aegisvault.app.ui.navigation.PickKind) {
        when (kind) {
            com.aegisvault.app.ui.navigation.PickKind.PHOTOS -> launchPhotoPicker(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
            com.aegisvault.app.ui.navigation.PickKind.VIDEOS -> launchPhotoPicker(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly),
            )
            com.aegisvault.app.ui.navigation.PickKind.AUDIO ->
                launchDocuments(arrayOf("audio/*"))
            com.aegisvault.app.ui.navigation.PickKind.DOCUMENTS ->
                launchDocuments(
                    arrayOf(
                        "application/pdf",
                        "text/*",
                        "application/msword",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                        "application/zip",
                    ),
                )
            com.aegisvault.app.ui.navigation.PickKind.FOLDER ->
                runCatching { folderPicker.launch(null) }.onFailure { first ->
                    Log.w(TAG, "folder picker unavailable", first)
                    openDocumentPicker()
                }
            com.aegisvault.app.ui.navigation.PickKind.ANY -> openDocumentPicker()
        }
    }

    private fun launchPhotoPicker(request: PickVisualMediaRequest) {
        runCatching { photoPicker.launch(request) }.onFailure { first ->
            Log.w(TAG, "photo picker unavailable", first)
            launchDocuments(arrayOf("image/*", "video/*"))
        }
    }

    private fun launchDocuments(mimes: Array<String>) {
        runCatching { documentPicker.launch(mimes) }.onFailure { first ->
            Log.w(TAG, "document picker unavailable", first)
            runCatching { documentPicker.launch(arrayOf("*/*")) }.onFailure { second ->
                Log.e(TAG, "no file picker available", second)
                Toast.makeText(this, "No file picker found on this phone", Toast.LENGTH_LONG).show()
            }
        }
    }

    /**
     * Every file under [treeUri], depth-first, capped at [MAX_FOLDER_FILES].
     * Runs on IO: a deep tree is one cursor query per directory.
     */
    private fun collectTreeFiles(treeUri: Uri): List<Uri> {
        val resolver = contentResolver
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val result = mutableListOf<Uri>()
        val pending = ArrayDeque<String>()
        pending.add(DocumentsContract.getTreeDocumentId(treeUri))
        while (pending.isNotEmpty() && result.size < MAX_FOLDER_FILES) {
            val dirId = pending.removeFirst()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId)
            runCatching {
                resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    while (cursor.moveToNext() && result.size < MAX_FOLDER_FILES) {
                        val docId = cursor.getString(0) ?: continue
                        val mime = cursor.getString(1).orEmpty()
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            pending.add(docId)
                        } else {
                            result.add(docUri)
                        }
                    }
                }
            }.onFailure { Log.w(TAG, "folder walk skipped a directory", it) }
        }
        return result
    }

    private fun openDocumentPicker() {
        runCatching { documentPicker.launch(arrayOf("*/*")) }.onFailure { first ->
            Log.w(TAG, "document picker unavailable", first)
            runCatching {
                photoPicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                )
            }.onFailure { second ->
                Log.e(TAG, "no file picker available", second)
                Toast.makeText(this, "No file picker found on this phone", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun promptBiometrics() {
        if (!biometricGate.canAuthenticate()) {
            unlockViewModel.showError("No biometric hardware enrolled")
            return
        }
        biometricGate.authenticate(
            title = "Unlock AegisVault",
            subtitle = "Confirm it is you",
        ) { result ->
            when (result) {
                is BiometricGate.Result.Success -> unlockViewModel.unlockWithBiometrics()
                // Cancelling the prompt is a choice, not an error: saying
                // "cancelled" in red would be noise on every back-out.
                is BiometricGate.Result.Cancelled -> Unit
                is BiometricGate.Result.Unavailable -> unlockViewModel.showError(
                    "Biometrics are not available on this device",
                )
                is BiometricGate.Result.Failed -> unlockViewModel.showError(result.message)
            }
        }
    }

    /**
     * Called by the camouflage calculator on a double `=`.
     *
     * Order matters: the duress PIN is checked *first*. If the real check ran
     * first, entering the duress PIN would briefly open the real vault before the
     * decoy was considered, which would defeat the whole mechanism.
     *
     * @return true when the app is transitioning away from the calculator
     */
    private fun tryUnlockFromCalculator(pin: String): Boolean {
        if (pin.isBlank()) return false
        val chars = pin.toCharArray()

        // Decoy first.
        duress.unlock(chars.copyOf())?.let { decoyKey ->
            chars.fill('\u0000')
            openVault(decoyKey, decoy = true)
            return true
        }

        val vaultKey = runCatching { container.keyStore.unlock(chars) }.getOrNull()
        chars.fill('\u0000')
        if (vaultKey == null) return false

        openVault(vaultKey, decoy = false)
        return true
    }

    /**
     * Opens a vault (real or decoy) and swaps the calculator for the real UI.
     *
     * The content is rebuilt rather than navigated to: the calculator was set with
     * its own `setContent`, so there is no nav graph to push onto.
     */
    private fun openVault(vaultKey: ByteArray, decoy: Boolean) {
        // Unlock before recreating: onCreate checks `session.isUnlocked` to
        // decide whether the disguise still applies, so the order is load-bearing.
        container.session.unlock(vaultKey)
        vaultKey.fill(0)
        val metaKey = container.session.keysOrNull()?.metaKey
        if (decoy) {
            // A decoy must never read the real index: its metadata key decrypts
            // nothing, so every row would render as base64 ciphertext.
            metaKey?.let(container.repository::bindDecoy)
            Log.i(TAG, "duress PIN accepted; opening the decoy vault")
        } else {
            metaKey?.let(container.repository::bindCodec)
            // Rebuild titles that lockVault() overwrote.
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching { container.repository.restoreNames() }
            }
        }
        decoyActive = decoy
        recreate()
    }

    // ------------------------------------------------------------------
    // Lifecycle / auto-lock
    // ------------------------------------------------------------------

    override fun onResume() {
        super.onResume()
        val awayTooLong = autoLock.onForeground()
        if (awayTooLong && container.settings.autoLockEnabled && unlockViewModel.state.value.unlocked) {
            Log.i(TAG, "auto-locking: backgrounded past the grace period")
            lockVault()
        }
        if (sharedUris.isEmpty()) {
            sharedUris = extractSharedUris(intent)
        }
    }

    override fun onStop() {
        super.onStop()
        // Record the departure here; the decision to lock is made on the way back
        // in, because that is the only moment we know how long we were away.
        autoLock.onBackground()
    }

    override fun onDestroy() {
        // The service outlives the Activity while music plays, so the controller
        // must not be released here; it is released with the process.
        super.onDestroy()
    }

    /**
     * Locks the vault.
     *
     * Playback is stopped deliberately: the media service's data source decrypts
     * with the in-memory vault key, so leaving it playing after lock would mean
     * the app keeps a decryption oracle alive while locked. Music resuming after
     * unlock is a small price for that guarantee.
     */
    private fun lockVault() {
        container.playback.stop()
        unlockViewModel.lock()
        container.artworkCache.clear()
        decoyActive = false
        // `unlockViewModel.lock()` already schedules the purge; doing it here as
        // well would race the same UPDATE from two coroutines.
    }

    // ------------------------------------------------------------------
    // Share sheet
    // ------------------------------------------------------------------

    @Suppress("DEPRECATION")
    private inline fun <reified T : android.os.Parcelable> parcelable(
        intent: Intent,
        key: String,
    ): T? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(key, T::class.java)
        } else {
            intent.getParcelableExtra(key) as? T
        }

    @Suppress("DEPRECATION")
    private inline fun <reified T : android.os.Parcelable> parcelableList(
        intent: Intent,
        key: String,
    ): ArrayList<T>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(key, T::class.java)
        } else {
            intent.getParcelableArrayListExtra<T>(key)
        }

    /** Normalises the three inbound intents that can carry files into a list. */
    private fun extractSharedUris(intent: Intent?): List<String> {
        if (intent == null) return emptyList()
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val single = parcelable<Uri>(intent, Intent.EXTRA_STREAM)
                listOfNotNull(single).map(Uri::toString)
            }

            Intent.ACTION_SEND_MULTIPLE -> {
                parcelableList<Uri>(intent, Intent.EXTRA_STREAM)
                    ?.map(Uri::toString)
                    .orEmpty()
            }

            // "Open with" from a file manager arrives as VIEW, often with a
            // clipData only.
            Intent.ACTION_VIEW -> {
                val data = intent.data
                when {
                    data != null -> listOf(data.toString())
                    intent.clipData != null -> {
                        val clip = intent.clipData!!
                        (0 until clip.itemCount).mapNotNull { index ->
                            clip.getItemAt(index).uri?.toString()
                        }
                    }

                    else -> emptyList()
                }
            }

            else -> emptyList()
        }
    }

    private companion object {
        const val TAG = "MainActivity"
        const val MAX_PICK = 40
        const val MAX_FOLDER_FILES = 500
        const val EXTRA_OPEN_TAB = "open_tab"
    }
}

/**
 * Shown when the signing certificate does not match the one the app was installed
 * with.
 *
 * Deliberately has no "continue anyway" button and no hidden bypass: the point is
 * to make a repackaged build useless, and a dismissible warning would not. The
 * only guidance offered is a reinstall from the original source, which is the only
 * safe recovery.
 */
@androidx.compose.runtime.Composable
private fun TamperedBuildScreen(reason: String?) {
    val palette = com.aegisvault.app.ui.theme.NeumTheme.colors
    androidx.compose.foundation.layout.Box(
        modifier = androidx.compose.ui.Modifier
            .fillMaxSize()
            .background(palette.base)
            .padding(28.dp),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
        androidx.compose.foundation.layout.Column(
            horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
        ) {
            androidx.compose.material3.Icon(
                imageVector = androidx.compose.material.icons.Icons.Outlined.GppBad,
                contentDescription = null,
                tint = palette.danger,
                modifier = androidx.compose.ui.Modifier.size(44.dp),
            )
            androidx.compose.foundation.layout.Spacer(
                androidx.compose.ui.Modifier.height(18.dp),
            )
            androidx.compose.material3.Text(
                text = "Unverified build",
                style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
            )
            androidx.compose.foundation.layout.Spacer(
                androidx.compose.ui.Modifier.height(10.dp),
            )
            androidx.compose.material3.Text(
                text = reason ?: "This copy of AegisVault could not be verified.",
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                color = palette.textSecondary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
            androidx.compose.foundation.layout.Spacer(
                androidx.compose.ui.Modifier.height(12.dp),
            )
            androidx.compose.material3.Text(
                text = "Reinstall from the original source. Your encrypted files are not affected.",
                style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
                color = palette.textTertiary,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}
