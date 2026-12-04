package com.aegisvault.app.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aegisvault.app.core.crypto.VaultCryptoEngine
import com.aegisvault.app.data.prefs.SecureSettings
import com.aegisvault.app.di.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue

/**
 * Settings: server URL, API secret, toggles, wake-health badge and master PIN
 * rotation (which re-wraps the vault key, never touches stored files).
 */
class SettingsViewModel(private val container: AppContainer) : ViewModel() {

    enum class ServerStatus { IDLE, WAKING, ONLINE, OFFLINE }

    data class UiState(
        val baseUrl: String = "",
        val apiSecretMasked: String = "",
        val hasSecret: Boolean = false,
        val autoLock: Boolean = true,
        val biometric: Boolean = true,
        val deleteOriginals: Boolean = false,
        val serverStatus: ServerStatus = ServerStatus.IDLE,
        val serverLatencyMs: Long? = null,
        val error: String? = null,
        val message: String? = null,
        val busy: Boolean = false,
    )

    private val settings: SecureSettings = container.settings

    private val _state = MutableStateFlow(fromSettings())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private fun fromSettings(): UiState {
        val secret = settings.apiSecret
        return UiState(
            baseUrl = settings.baseUrl,
            apiSecretMasked = mask(secret),
            hasSecret = secret.isNotBlank(),
            autoLock = settings.autoLockEnabled,
            biometric = settings.biometricUnlock,
            deleteOriginals = settings.deleteOriginalsAfterUpload,
        )
    }

    private fun mask(secret: String): String =
        if (secret.length <= 8) "••••••••" else "${secret.take(4)}••••${secret.takeLast(4)}"

    fun updateBaseUrl(url: String) {
        if (!SecureSettings.isValidBaseUrl(url)) {
            _state.value = _state.value.copy(error = "Enter a valid http(s):// URL")
            return
        }
        settings.updateBaseUrl(url)
        container.refreshNetwork()
        _state.value = fromSettings().copy(message = "Saved")
    }

    fun updateSecret(secret: String) {
        if (secret.length < 16) {
            _state.value = _state.value.copy(error = "The vault secret is at least 16 characters")
            return
        }
        settings.updateApiSecret(secret)
        _state.value = fromSettings().copy(message = "Saved")
    }

    fun setAutoLock(enabled: Boolean) {
        settings.setAutoLock(enabled)
        _state.value = _state.value.copy(autoLock = enabled)
    }

    fun setBiometric(enabled: Boolean) {
        settings.setBiometricUnlock(enabled)
        if (!enabled) container.keyStore.clearBiometricKey()
        _state.value = _state.value.copy(biometric = enabled)
    }

    fun setDeleteOriginals(enabled: Boolean) {
        settings.setDeleteOriginals(enabled)
        _state.value = _state.value.copy(deleteOriginals = enabled)
    }

    /** Calls /ping (no auth needed) to wake Render and report latency. */
    fun wakeServer() {
        _state.value = _state.value.copy(serverStatus = ServerStatus.WAKING, serverLatencyMs = null)
        viewModelScope.launch {
            val started = System.currentTimeMillis()
            val client = container.httpClient
            val url = settings.normalizedBaseUrl().trimEnd('/') + "/ping"
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val request = okhttp3.Request.Builder().url(url).get().build()
                    client.newCall(request).execute().use { it.isSuccessful }
                }.getOrDefault(false)
            }
            val elapsed = System.currentTimeMillis() - started
            _state.value = _state.value.copy(
                serverStatus = if (ok) ServerStatus.ONLINE else ServerStatus.OFFLINE,
                serverLatencyMs = if (ok) elapsed else null,
            )
        }
    }

    /** Rotates the master PIN by re-wrapping the in-memory vault key. */
    fun changePin(oldPin: String, newPin: String) {
        if (newPin.length < 6) {
            _state.value = _state.value.copy(error = "New PIN must be at least 6 digits")
            return
        }
        val keys = container.session.keysOrNull() ?: run {
            _state.value = _state.value.copy(error = "Unlock the vault first")
            return
        }
        _state.value = _state.value.copy(busy = true, error = null)
        viewModelScope.launch {
            val ok = withContext(Dispatchers.Default) {
                runCatching {
                    val oldChars = oldPin.toCharArray()
                    val newChars = newPin.toCharArray()
                    try {
                        // Verify the old PIN against the stored wrapped key...
                        val verified = container.keyStore.unlock(oldChars)
                        try {
                            if (verified == null || !verified.contentEquals(keys.vaultKey)) {
                                false
                            } else {
                                // ...then re-wrap under the new one.
                                container.keyStore.saveVault(newChars, keys.vaultKey)
                                true
                            }
                        } finally {
                            verified?.fill(0)
                        }
                    } finally {
                        oldChars.fill('\u0000')
                        newChars.fill('\u0000')
                    }
                }.getOrDefault(false)
            }
            _state.value = _state.value.copy(
                busy = false,
                error = if (ok) null else "Current PIN is incorrect",
                message = if (ok) "Master PIN updated" else null,
            )
        }
    }

    fun clearMessages() {
        _state.value = _state.value.copy(error = null, message = null)
    }

    /** Exposes masked secret for the UI; kept out of logs. */
    fun maskedSecret(): String = mask(settings.apiSecret)

    companion object {
        /** Short fingerprint of the master key, shown in Settings. */
        fun fingerprint(vaultKey: ByteArray?): String {
            if (vaultKey == null) return "locked"
            val digest = VaultCryptoEngine.sha256(vaultKey)
            return VaultCryptoEngine.toHex(digest.copyOfRange(0, 4)).uppercase().chunked(4).joinToString("-")
        }
    }
}
