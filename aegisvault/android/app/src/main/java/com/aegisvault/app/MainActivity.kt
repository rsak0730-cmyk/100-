package com.aegisvault.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.aegisvault.app.core.security.AutoLockController
import com.aegisvault.app.core.security.BiometricGate
import com.aegisvault.app.core.security.ScreenGuard
import com.aegisvault.app.ui.navigation.AegisNavHost
import com.aegisvault.app.ui.screens.unlock.UnlockViewModel
import com.aegisvault.app.ui.theme.AegisVaultTheme
import com.aegisvault.app.ui.theme.ThemeMode
import com.aegisvault.app.ui.theme.NeumTheme
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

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
class MainActivity : AppCompatActivity() {

    private lateinit var biometricGate: BiometricGate
    private lateinit var autoLock: AutoLockController
    private lateinit var unlockViewModel: UnlockViewModel

    private lateinit var photoPicker: ActivityResultLauncher<PickVisualMediaRequest>
    private lateinit var documentPicker: ActivityResultLauncher<Array<String>>

    /** URIs handed over by the share sheet, in the order the user shared them. */
    private var sharedUris by mutableStateOf<List<String>>(emptyList())

    /** The active neomorphic theme; null until DataStore answers (one frame). */
    private var themeMode by mutableStateOf<ThemeMode?>(null)

    private val container get() = (application as AegisVaultApplication).container

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The window must be secure before any content is measured, otherwise the
        // recents thumbnail captures the first frame.
        ScreenGuard.enable(this)

        biometricGate = BiometricGate(this)
        autoLock = AutoLockController()

        unlockViewModel = viewModel(
            factory = androidx.lifecycle.ViewModelProvider.Factory {
                UnlockViewModel(container)
            },
        )
        unlockViewModel.setBiometricAvailability(biometricGate.canAuthenticate())

        registerLaunchers()

        // Hold the first frame until DataStore answers, so the app does not flash
        // the default palette and then re-theme (which reads as a glitch on cold
        // start). `setContent` runs exactly once; afterwards the theme is a
        // Compose state read.
        lifecycleScope.launch {
            val first = container.themePreferences.themeMode.first()
            themeMode = first
            setContent {
                val active = themeMode ?: ThemeMode.default
                AegisVaultTheme(mode = active) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(NeumTheme.colors.base),
                    ) {
                        AegisNavHost(
                            container = container,
                            unlockViewModel = unlockViewModel,
                            themeMode = active,
                            onSelectTheme = ::selectTheme,
                            onBiometricRequest = ::promptBiometrics,
                            onRequestPickFiles = ::openDocumentPicker,
                            sharedUris = sharedUris,
                            onConsumeSharedUris = { sharedUris = emptyList() },
                        )
                    }
                }
            }
            // Keep following changes from here on (the theme picker writes them).
            container.themePreferences.themeMode.collectLatest { mode ->
                if (mode != themeMode) themeMode = mode
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // A second share while the app is already open must not be dropped.
        val incoming = extractSharedUris(intent)
        if (incoming.isNotEmpty()) sharedUris = incoming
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
            if (uris.isNotEmpty()) {
                sharedUris = uris.map(Uri::toString)
            } else {
                openDocumentPicker()
            }
        }

        documentPicker = registerForActivityResult(
            ActivityResultContracts.OpenMultipleDocuments(),
        ) { uris ->
            if (uris.isNotEmpty()) sharedUris = uris.map(Uri::toString)
        }
    }

    /** Opens the photo picker first, falling back to the document picker. */
    private fun openDocumentPicker() {
        runCatching {
            photoPicker.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
            )
        }.onFailure {
            documentPicker.launch(arrayOf("*/*"))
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
            onSuccess = { unlockViewModel.unlockWithBiometrics() },
            onError = { message -> unlockViewModel.showError(message) },
        )
    }

    // ------------------------------------------------------------------
    // Lifecycle / auto-lock
    // ------------------------------------------------------------------

    override fun onResume() {
        super.onResume()
        autoLock.onForeground()
        if (sharedUris.isEmpty()) {
            sharedUris = extractSharedUris(intent)
        }
    }

    override fun onStop() {
        super.onStop()
        val locked = autoLock.onBackground()
        if (locked && container.settings.autoLockEnabled) {
            Log.i(TAG, "auto-locking after background grace period")
            lockVault()
        }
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
    }
}
