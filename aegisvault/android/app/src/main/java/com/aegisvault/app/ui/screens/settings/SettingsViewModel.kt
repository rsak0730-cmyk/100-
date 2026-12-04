package com.aegisvault.app.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aegisvault.app.core.crypto.VaultCryptoEngine
import com.aegisvault.app.core.network.ApiResult
import com.aegisvault.app.data.prefs.SecureSettings
import com.aegisvault.app.data.remote.VaultApi
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.domain.backup.IndexBackupService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
        /** Strip EXIF/GPS from photos before encryption. */
        val stripExif: Boolean = true,
        val serverStatus: ServerStatus = ServerStatus.IDLE,
        val serverLatencyMs: Long? = null,
        val error: String? = null,
        val message: String? = null,
        val busy: Boolean = false,
        // --- encrypted index backup ---------------------------------------
        val backupInProgress: Boolean = false,
        val backupStatus: String? = null,
        val backupFailed: Boolean = false,
        /** Epoch ms of the newest snapshot, once known. */
        val lastBackupAt: Long? = null,
    )

    private val settings: SecureSettings = container.settings

    /**
     * The backup service is stateless apart from its collaborators, so one
     * instance serves all three actions. `bearer` is a lambda rather than a
     * captured string so a secret changed in this screen is picked up without
     * rebuilding anything.
     */
    private val backupService: IndexBackupService by lazy {
        IndexBackupService(
            dao = container.database.vaultDao(),
            api = container.api,
            session = container.session,
            bearer = { VaultApi.bearer(settings.apiSecret) },
        )
    }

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
            stripExif = settings.stripExif,
        )
    }

    /**
     * Encrypts the local index and stores it in Telegram.
     *
     * The service does the crypto; this only manages UI state. A failure is
     * surfaced as text rather than a dialog because Settings is a long scroll and
     * a dialog here would hide the row the user just pressed.
     */
    fun backupIndex() {
        if (_state.value.backupInProgress) return
        _state.value = _state.value.copy(
            backupInProgress = true,
            backupStatus = "Encrypting and uploading the index…",
            backupFailed = false,
        )

        viewModelScope.launch {
            when (val result = backupService.backup()) {
                is ApiResult.Success -> {
                    _state.value = _state.value.copy(
                        backupInProgress = false,
                        backupStatus = "Backed up ${result.value.sizeBytes} bytes to Telegram.",
                        backupFailed = false,
                        lastBackupAt = parseTimestamp(result.value.createdAt),
                    )
                }
                is ApiResult.Failure -> {
                    _state.value = _state.value.copy(
                        backupInProgress = false,
                        backupStatus = result.message,
                        backupFailed = true,
                    )
                }
            }
        }
    }

    /** Downloads the newest snapshot and merges it into the local database. */
    fun restoreIndex() {
        if (_state.value.backupInProgress) return
        _state.value = _state.value.copy(
            backupInProgress = true,
            backupStatus = "Downloading the encrypted index…",
            backupFailed = false,
        )

        viewModelScope.launch {
            when (val result = backupService.restore()) {
                is ApiResult.Success -> {
                    val outcome = result.value
                    _state.value = _state.value.copy(
                        backupInProgress = false,
                        backupStatus = buildString {
                            append("Restored ${outcome.items} items")
                            if (outcome.newItems > 0) append(" (${outcome.newItems} new)")
                            append(", ${outcome.folders} folders, ${outcome.playlists} playlists.")
                        },
                        backupFailed = false,
                        lastBackupAt = outcome.createdAt.takeIf { it > 0 },
                    )
                }
                is ApiResult.Failure -> {
                    _state.value = _state.value.copy(
                        backupInProgress = false,
                        backupStatus = result.message,
                        backupFailed = true,
                    )
                }
            }
        }
    }

    /** Reads the newest snapshot's metadata so Settings can show a date. */
    fun refreshBackupInfo() {
        viewModelScope.launch {
            val result = backupService.latest()
            if (result is ApiResult.Success) {
                _state.value = _state.value.copy(
                    lastBackupAt = parseTimestamp(result.value.createdAt),
                )
            }
        }
    }

    /** Parses the server's ISO-8601 timestamp, tolerating nulls and bad values. */
    private fun parseTimestamp(iso: String?): Long? {
        if (iso.isNullOrBlank()) return null
        return runCatching { java.time.Instant.parse(iso).toEpochMilli() }.getOrNull()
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

    fun setStripExif(enabled: Boolean) {
        settings.setStripExif(enabled)
        _state.value = _state.value.copy(stripExif = enabled)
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
