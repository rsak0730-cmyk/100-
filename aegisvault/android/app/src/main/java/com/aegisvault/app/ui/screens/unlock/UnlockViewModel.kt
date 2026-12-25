package com.aegisvault.app.ui.screens.unlock

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aegisvault.app.core.crypto.VaultCryptoEngine
import com.aegisvault.app.core.security.VaultSession
import com.aegisvault.app.di.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Drives first-run setup and unlock.
 *
 * Security-relevant choices:
 *  - PBKDF2 runs on Dispatchers.Default (CPU bound, ~1 s at 210k iterations)
 *  - the PIN CharArray is wiped after derivation
 *  - the vault key is handed to [VaultSession] which owns its lifetime
 */
class UnlockViewModel(private val container: AppContainer) : ViewModel() {



    data class UiState(
        val needsSetup: Boolean = false,
        val isBusy: Boolean = false,
        val error: String? = null,
        val biometricAvailable: Boolean = false,
        val biometricEnrolled: Boolean = false,
        val unlocked: Boolean = false,
    )

    private val session: VaultSession = container.session
    private val keyStore = container.keyStore

    /**
     * The activity's lifecycle, injected by the composable that hosts this
     * ViewModel.
     *
     * CameraX needs a LifecycleOwner to bind to, and a ViewModel must not hold an
     * Activity reference. The host sets this on first composition and clears it
     * when the screen goes away, so the reference is never outlived by its owner.
     */
    @Volatile
    var lifecycleOwner: androidx.lifecycle.LifecycleOwner? = null

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    init {
        _state.value = UiState(
            needsSetup = !keyStore.isInitialised,
            biometricAvailable = false,
            biometricEnrolled = keyStore.hasBiometricCache(),
        )
    }

    fun setBiometricAvailability(available: Boolean) {
        _state.value = _state.value.copy(biometricAvailable = available)
    }

    /** First launch: create a brand new random vault key wrapped by the PIN. */
    fun createVault(pin: String) {
        if (pin.length < 6) {
            _state.value = _state.value.copy(error = "Use at least 6 digits")
            return
        }
        performBusy {
            val vaultKey = VaultCryptoEngine.newVaultKey()
            val chars = pin.toCharArray()
            try {
                withContext(Dispatchers.Default) {
                    keyStore.saveVault(chars, vaultKey)
                }
                session.unlock(vaultKey)
            } finally {
                chars.fill('\u0000')
            }
        }
    }

    /** Consecutive wrong PINs; resets on success. */
    private var failedAttempts = 0

    fun unlockWithPin(pin: String) {
        if (pin.isBlank()) return
        _state.value = _state.value.copy(isBusy = true, error = null)
        viewModelScope.launch {
            val chars = pin.toCharArray()

            // The duress PIN is checked BEFORE the real one. Checking the real
            // vault first would open it for a moment when the duress PIN was
            // entered, and would also increment the failure counter that fires
            // the intruder selfie — punishing the user for using the feature
            // designed to protect them.
            val decoyKey = runCatching {
                withContext(Dispatchers.Default) {
                    com.aegisvault.app.core.security.DuressVault(application())
                        .unlock(chars.copyOf())
                }
            }.getOrNull()

            if (decoyKey != null) {
                chars.fill('\u0000')
                failedAttempts = 0
                session.unlock(decoyKey)
                decoyKey.fill(0)
                // bindDecoy, not bindCodec: the decoy's metadata key cannot
                // decrypt any real row, and reading the index at all would show
                // the real library's ciphertext. The decoy opens empty.
                session.keysOrNull()?.metaKey?.let(container.repository::bindDecoy)
                _state.value = _state.value.copy(isBusy = false, unlocked = true, error = null)
                return@launch
            }

            val vaultKey = try {
                withContext(Dispatchers.Default) { keyStore.unlock(chars) }
            } finally {
                chars.fill('\u0000')
            }
            if (vaultKey == null) {
                failedAttempts++
                _state.value = _state.value.copy(isBusy = false, error = "Wrong PIN")
                maybeCaptureIntruder()
                return@launch
            }
            failedAttempts = 0
            session.unlock(vaultKey)
            vaultKey.fill(0)
            bindRepository()
            // Lock overwrites the plaintext projection; rebuild it from the
            // ciphertext so the gallery is not title-less on the second unlock.
            withContext(Dispatchers.IO) { runCatching { container.repository.restoreNames() } }
            if (container.settings.biometricUnlock) {
                session.keysOrNull()?.vaultKey?.let(keyStore::cacheForBiometrics)
            }
            _state.value = _state.value.copy(isBusy = false, unlocked = true, error = null)
        }
    }

    /** Biometric path: only available after at least one successful PIN unlock. */
    fun unlockWithBiometrics() {
        val vaultKey = keyStore.biometricCachedKey() ?: run {
            _state.value = _state.value.copy(error = "Enter your PIN once to enable biometrics")
            return
        }
        session.unlock(vaultKey)
        vaultKey.fill(0)
        bindRepository()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { container.repository.restoreNames() }
        }
        _state.value = _state.value.copy(unlocked = true, error = null)
    }

    /**
     * Fires the silent front-camera capture on the third consecutive failure.
     *
     * Runs only on the exact threshold rather than every failure after it: three
     * photos of the same person add nothing, and a capture on every wrong PIN
     * would drain the battery of someone who simply forgot.
     *
     * Never surfaces an error — a failed capture must be indistinguishable from a
     * successful one, so the person guessing learns nothing.
     */
    private fun maybeCaptureIntruder() {
        if (failedAttempts != INTRUDER_THRESHOLD) return
        if (!container.settings.intruderAlerts) return
        viewModelScope.launch {
            val owner = lifecycleOwner ?: return@launch
            runCatching {
                com.aegisvault.app.core.security.IntruderCapture(application())
                    .capture(attempts = failedAttempts, owner = owner)
            }
        }
    }

    private fun application(): android.content.Context = container.appContext

    fun lock() {
        session.lock()
        if (!container.settings.biometricUnlock) keyStore.clearBiometricKey()
        container.repository.unbind()
        // Order matters: the purge needs the codec gone first so a concurrent
        // read cannot re-populate a title after the UPDATE lands.
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { container.repository.purgePlaintext() }
        }
        _state.value = _state.value.copy(unlocked = false)
    }

    fun clearError() {
        _state.value = _state.value.copy(error = null)
    }

    /** Surfaces a UI-level validation error (PIN mismatch, etc.). */
    fun showError(message: String) {
        _state.value = _state.value.copy(error = message)
    }

    /** Wipes the vault: removes the wrapped key. Files become unreadable. */
    fun resetVault() {
        keyStore.wipe()
        session.lock()
        container.repository.unbind()
        _state.value = UiState(needsSetup = true)
    }

    private fun performBusy(block: suspend () -> Unit) {
        _state.value = _state.value.copy(isBusy = true, error = null)
        viewModelScope.launch {
            try {
                block()
                bindRepository()
                _state.value = _state.value.copy(isBusy = false, unlocked = true)
            } catch (t: Throwable) {
                _state.value = _state.value.copy(isBusy = false, error = t.message ?: "Failed")
            }
        }
    }

    private companion object {
        /** Wrong PINs in a row before a capture is taken. */
        const val INTRUDER_THRESHOLD = 3
    }

    private fun bindRepository() {
        session.keysOrNull()?.metaKey?.let(container.repository::bindCodec)
    }
}
