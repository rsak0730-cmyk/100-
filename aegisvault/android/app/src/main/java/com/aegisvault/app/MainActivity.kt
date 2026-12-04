package com.aegisvault.app

import android.app.Activity.RESULT_OK
import android.content.Intent
import android.net.Uri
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.aegisvault.app.core.security.AutoLockController
import com.aegisvault.app.core.security.BiometricGate
import com.aegisvault.app.core.security.ScreenGuard
import com.aegisvault.app.domain.usecase.DeleteOriginalUseCase
import com.aegisvault.app.ui.navigation.AegisNavHost
import com.aegisvault.app.ui.screens.unlock.UnlockViewModel
import com.aegisvault.app.ui.theme.AegisColors
import com.aegisvault.app.ui.theme.AegisVaultTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/**
 * Single activity host.
 *
 * Things that must live in the Activity rather than Compose:
 *  - `FLAG_SECURE` (screenshot / recents blocking) set before the first frame
 *  - auto-lock on background via [AutoLockController]
 *  - `BiometricPrompt` (needs a FragmentActivity)
 *  - photo picker + document picker launchers
 *  - `ACTION_SEND` / `ACTION_SEND_MULTIPLE` share-sheet intake
 *  - MediaStore delete consent for "delete originals after upload"
 */
class MainActivity : AppCompatActivity() {

    private lateinit var unlockViewModel: UnlockViewModel
    private lateinit var biometricGate: BiometricGate
    private lateinit var autoLock: AutoLockController

    private val container get() = (application as AegisVaultApplication).container

    /** URIs handed to the app by the share sheet, consumed by the Vault screen. */
    private var sharedUris by mutableStateOf<List<String>>(emptyList())

    private lateinit var photoPicker: ActivityResultLauncher<PickVisualMediaRequest>
    private lateinit var documentPicker: ActivityResultLauncher<Array<String>>
    private lateinit var deleteConsentLauncher: ActivityResultLauncher<android.content.IntentSender>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Must run before setContent(): the window is secure from the first frame.
        ScreenGuard.enable(this)

        biometricGate = BiometricGate(this)
        autoLock = AutoLockController()

        unlockViewModel = ViewModelProvider(
            this,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                    UnlockViewModel(container) as T
            },
        )[UnlockViewModel::class.java]

        unlockViewModel.setBiometricAvailability(biometricGate.canAuthenticate())
        registerLaunchers()

        sharedUris = extractSharedUris(intent)

        setContent {
            AegisVaultTheme {
                Box(Modifier.fillMaxSize().background(AegisColors.Abyss)) {
                    AegisNavHost(
                        container = container,
                        unlockViewModel = unlockViewModel,
                        onBiometricRequest = ::promptBiometrics,
                        onRequestPickFiles = ::openPicker,
                        sharedUris = sharedUris,
                        onConsumeSharedUris = { sharedUris = emptyList() },
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Lifecycle / auto-lock
    // ------------------------------------------------------------------

    override fun onResume() {
        super.onResume()
        val elapsedTooLong = autoLock.onForeground()
        if (elapsedTooLong && container.settings.autoLockEnabled && container.session.isUnlocked) {
            Log.i(TAG, "auto-locking after background grace period")
            unlockViewModel.lock()
            recreate()
        }
    }

    override fun onPause() {
        super.onPause()
        if (container.settings.autoLockEnabled) autoLock.onBackground()
    }

    override fun onStop() {
        super.onStop()
        // Only a genuine background (not a rotation or dialog) starts the timer.
        if (container.settings.autoLockEnabled && lifecycle.currentState == Lifecycle.State.CREATED) {
            autoLock.onBackground()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val incoming = extractSharedUris(intent)
        if (incoming.isNotEmpty()) sharedUris = incoming
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) container.session.lock()
    }

    // ------------------------------------------------------------------
    // Launchers
    // ------------------------------------------------------------------

    private fun registerLaunchers() {
        photoPicker = registerForActivityResult(
            ActivityResultContracts.PickMultipleVisualMedia(MAX_PICK),
        ) { uris -> if (uris.isNotEmpty()) handlePickedUris(uris) }

        documentPicker = registerForActivityResult(
            ActivityResultContracts.OpenMultipleDocuments(),
        ) { uris -> if (uris.isNotEmpty()) handlePickedUris(uris) }

        deleteConsentLauncher = registerForActivityResult(
            ActivityResultContracts.StartIntentSenderForResult(),
        ) { result ->
            val uris = DeleteOriginalUseCase.pendingDeletion.getAndSet(emptyList())
            if (result.resultCode == RESULT_OK && uris.isNotEmpty()) {
                lifecycleScope.launch(Dispatchers.IO) {
                    val deleted = container.deleteOriginalUseCase.deleteDirect(uris)
                    Log.i(TAG, "deleted $deleted originals after upload")
                }
            }
        }
    }

    private fun openPicker() {
        if (!container.session.isUnlocked) {
            unlockViewModel.showError("Unlock the vault first")
            return
        }
        // Photo picker first (no storage permission needed on API 33+); fall
        // back to the document picker if the OEM image picker is unavailable.
        runCatching {
            photoPicker.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
            )
        }.onFailure { error ->
            Log.w(TAG, "photo picker unavailable, using documents", error)
            documentPicker.launch(arrayOf("*/*"))
        }
    }

    private fun handlePickedUris(uris: List<Uri>) {
        sharedUris = uris.map(Uri::toString)
        if (container.settings.deleteOriginalsAfterUpload) {
            offerDeleteOriginals(uris)
        }
    }

    private fun offerDeleteOriginals(uris: List<Uri>) {
        lifecycleScope.launch {
            val plan = withContext(Dispatchers.IO) { container.deleteOriginalUseCase.prepare(uris) }
            when (plan.mode) {
                DeleteOriginalUseCase.Plan.Mode.CONSENT -> {
                    val sender = plan.consent
                    if (sender != null) {
                        DeleteOriginalUseCase.pendingDeletion.set(plan.uris)
                        runCatching { deleteConsentLauncher.launch(sender) }
                            .onFailure {
                                DeleteOriginalUseCase.pendingDeletion.set(emptyList())
                                Log.w(TAG, "delete consent unavailable", it)
                            }
                    }
                }

                DeleteOriginalUseCase.Plan.Mode.DIRECT ->
                    withContext(Dispatchers.IO) { container.deleteOriginalUseCase.deleteDirect(plan.uris) }

                DeleteOriginalUseCase.Plan.Mode.UNSUPPORTED -> Unit
            }
        }
    }

    // ------------------------------------------------------------------
    // Biometrics
    // ------------------------------------------------------------------

    private fun promptBiometrics() {
        if (!container.settings.biometricUnlock) return
        if (!biometricGate.canAuthenticate()) {
            unlockViewModel.setBiometricAvailability(false)
            return
        }
        unlockViewModel.setBiometricAvailability(true)
        biometricGate.authenticate(
            title = "Unlock AegisVault",
            subtitle = "Confirm it's you to decrypt your library",
        ) { result ->
            when (result) {
                is BiometricGate.Result.Success -> unlockViewModel.unlockWithBiometrics()
                is BiometricGate.Result.Unavailable ->
                    unlockViewModel.setBiometricAvailability(false)
                is BiometricGate.Result.Failed ->
                    Log.w(TAG, "biometric failure ${result.code}: ${result.message}")
                is BiometricGate.Result.Cancelled -> Unit
            }
        }
    }

    // ------------------------------------------------------------------
    // Share-sheet intake
    // ------------------------------------------------------------------

    private fun extractSharedUris(intent: Intent?): List<String> {
        if (intent == null) return emptyList()
        return when (intent.action) {
            Intent.ACTION_SEND ->
                listOfNotNull(parcelable<Uri>(intent, Intent.EXTRA_STREAM))
                    .map(Uri::toString)

            Intent.ACTION_SEND_MULTIPLE ->
                parcelableList<Uri>(intent, Intent.EXTRA_STREAM)?.map(Uri::toString).orEmpty()

            Intent.ACTION_VIEW -> listOfNotNull(intent.data).map(Uri::toString)

            else -> emptyList()
        }
    }

    @Suppress("DEPRECATION")
    private inline fun <reified T : android.os.Parcelable> parcelable(
        intent: Intent,
        key: String,
    ): T? =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(key, T::class.java)
        } else {
            intent.getParcelableExtra(key) as? T
        }

    @Suppress("DEPRECATION")
    private inline fun <reified T : android.os.Parcelable> parcelableList(
        intent: Intent,
        key: String,
    ): ArrayList<T>? =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(key, T::class.java)
        } else {
            intent.getParcelableArrayListExtra<T>(key)
        }

    private companion object {
        const val TAG = "MainActivity"
        const val MAX_PICK = 40
    }
}
