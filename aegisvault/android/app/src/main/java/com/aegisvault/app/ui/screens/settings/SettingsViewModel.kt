package com.aegisvault.app.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aegisvault.app.core.crypto.VaultCryptoEngine
import com.aegisvault.app.core.network.ApiResult
import com.aegisvault.app.data.prefs.SecureSettings
import com.aegisvault.app.data.remote.VaultApi
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.di.ConnectionStatus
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

    data class UiState(
        val baseUrl: String = "",
        val apiSecretMasked: String = "",
        val hasSecret: Boolean = false,
        val autoLock: Boolean = true,
        val biometric: Boolean = true,
        val deleteOriginals: Boolean = false,
        /** Strip EXIF/GPS from photos before encryption. */
        val stripExif: Boolean = true,
        val stealthMode: Boolean = false,
        val duressConfigured: Boolean = false,
        val intruderAlerts: Boolean = false,
        val virtualDrive: Boolean = true,
        val duressBusy: Boolean = false,
        /** True when the open vault is the decoy; changes here are not the real ones. */
        val decoyActive: Boolean = false,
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

    init {
        // `bindDecoy` runs before this ViewModel exists, so a single read here is
        // enough; the vault cannot change identity while Settings is open.
        _state.value = _state.value.copy(decoyActive = container.repository.decoyActive)
    }

    val state: StateFlow<UiState> = _state.asStateFlow()

    /** Latest connection verdict; owned by the container so it outlives the screen. */
    val connectionStatus: StateFlow<ConnectionStatus> = container.connectionStatus.asStateFlow()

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
            stealthMode = settings.stealthMode,
            duressConfigured = settings.duressConfigured,
            intruderAlerts = settings.intruderAlerts,
            virtualDrive = settings.virtualDrive,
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
        // Length and character checks live in [testConnection], which reports them
        // on the connection pill. Rejecting silently here produced a red `error`
        // line in a different part of the screen from the one the user was
        // reading, so a short secret looked like an unexplained failure.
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

    /**
     * Toggles the calculator launcher.
     *
     * The component state is changed *and* the preference recorded. The preference
     * alone would not change what the launcher shows, and the component state
     * alone would be lost on the next launch's preference read.
     */
    fun setStealthMode(enabled: Boolean) {
        settings.setStealthMode(enabled)
        _state.value = _state.value.copy(stealthMode = enabled)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { com.aegisvault.app.core.security.StealthManager(container.appContext).setStealth(enabled) }
        }
    }

    fun setIntruderAlerts(enabled: Boolean) {
        settings.setIntruderAlerts(enabled)
        _state.value = _state.value.copy(intruderAlerts = enabled)
    }

    fun setVirtualDrive(enabled: Boolean) {
        settings.setVirtualDrive(enabled)
        _state.value = _state.value.copy(virtualDrive = enabled)
        viewModelScope.launch(Dispatchers.IO) {
            // The provider and the picker are a matched pair: exposing one without
            // the other would either create a dead entry in Files (provider on,
            // picker off) or a picker that can never be reached from the system
            // (picker on, provider off).
            //
            // The preference is recorded regardless; `AegisVaultApplication`
            // reconciles the component state on the next launch, so a failure here
            // is repaired rather than permanent.
            val wantVisible = enabled && !settings.stealthMode
            val target = if (wantVisible) {
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            listOf(
                "com.aegisvault.app.drive.AegisDocumentsProvider",
                "com.aegisvault.app.drive.VaultPickerActivity",
            ).forEach { name ->
                runCatching {
                    container.appContext.packageManager.setComponentEnabledSetting(
                        android.content.ComponentName(container.appContext, name),
                        target,
                        android.content.pm.PackageManager.DONT_KILL_APP,
                    )
                }
            }
        }
    }

    /**
     * Creates the duress PIN, then clears the caller's fields.
     *
     * @param onDone invoked only on success, so a wrong real PIN leaves the form
     *        filled rather than silently wiping what the user typed
     */
    fun configureDuress(realPin: String, duressPin: String, onDone: () -> Unit) {
        if (_state.value.duressBusy) return
        _state.value = _state.value.copy(duressBusy = true)
        viewModelScope.launch {
            val real = realPin.toCharArray()
            val duress = duressPin.toCharArray()
            val result = com.aegisvault.app.core.security.DuressVault(container.appContext)
                .configure(real, duress, container.keyStore)
            real.fill('\u0000')
            duress.fill('\u0000')

            result.fold(
                onSuccess = {
                    settings.setDuressConfigured(true)
                    _state.value = _state.value.copy(
                        duressConfigured = true,
                        duressBusy = false,
                        error = null,
                        message = "Duress PIN set. Entering it opens a separate, empty vault.",
                    )
                    onDone()
                },
                onFailure = { error ->
                    // `error`, not `message`: the banner for `message` is painted
                    // in the success colour, so a wrong current PIN would have
                    // looked like it worked.
                    _state.value = _state.value.copy(
                        duressBusy = false,
                        error = error.message ?: "Could not set the duress PIN",
                    )
                },
            )
        }
    }

    fun setStripExif(enabled: Boolean) {
        settings.setStripExif(enabled)
        _state.value = _state.value.copy(stripExif = enabled)
    }

    /**
     * Persists whatever is typed, then proves the bridge actually works.
     *
     * Three fixes over the previous version, each of which produced a misleading
     * result on its own:
     *
     *  - it **saves first**. This used to read `settings.normalizedBaseUrl()`, so a
     *    URL typed but not saved was silently ignored and the probe went to the
     *    `your-service.onrender.com` placeholder.
     *  - it calls `/health?deep=1` with the bearer token instead of `/ping`. `/ping`
     *    takes no credential, so "Online" was shown for a server whose API secret
     *    was wrong. Only an authenticated 200 means the secret works.
     *  - the verdict goes into [AppContainer.connectionStatus], so leaving the
     *    screen no longer discards it.
     */
    fun testConnection(baseUrl: String, secret: String) {
        // Save first: the probe must test what the user just typed.
        updateBaseUrl(baseUrl)
        if (secret.isNotBlank()) updateSecret(secret)

        // Report a malformed secret here rather than letting OkHttp throw
        // "Unexpected char 0xd7 at 8 in authorization value", which names neither
        // the field nor the fix. Any non-printable-ASCII character makes the
        // secret impossible to send in a header at all.
        settings.apiSecret.firstHeaderHostileChar()?.let { char ->
            container.connectionStatus.value = ConnectionStatus.Broken(
                "The secret contains '$char' (U+%04X) — use plain ASCII only"
                    .format(char.code),
            )
            return
        }

        // A secret that is not the server's value can only come back 401, so say
        // so before spending a network round-trip — and, on a free tier, a cold
        // start.
        if (settings.apiSecret.length < 16) {
            container.connectionStatus.value = ConnectionStatus.Broken(
                "The secret must be at least 16 characters",
            )
            return
        }

        container.connectionStatus.value = ConnectionStatus.Checking
        viewModelScope.launch {
            val started = System.currentTimeMillis()
            val url = settings.normalizedBaseUrl().trimEnd('/') + "/health?deep=1"
            val bearer = "Bearer ${settings.apiSecret}"
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val request = okhttp3.Request.Builder()
                        .url(url)
                        .header("Authorization", bearer)
                        .get()
                        .build()
                    container.httpClient.newCall(request).execute().use { response ->
                        val elapsed = System.currentTimeMillis() - started
                        when {
                            response.isSuccessful -> ConnectionStatus.Online(elapsed)
                            response.code == 401 || response.code == 403 ->
                                ConnectionStatus.Unauthorized
                            else -> {
                                // 503 carries the failing check in `error.message`.
                                val body = response.body?.string().orEmpty()
                                val message = runCatching {
                                    org.json.JSONObject(body)
                                        .getJSONObject("error")
                                        .getString("message")
                                }.getOrNull()
                                ConnectionStatus.Broken(
                                    message ?: "HTTP ${response.code}",
                                )
                            }
                        }
                    }
                }.getOrElse { error ->
                    ConnectionStatus.Broken(error.message ?: "Unreachable")
                }
            }
            container.connectionStatus.value = result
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

    /**
     * Clears the status banners.
     *
     * Settings is a long scrollable page the user may sit on; a success line from
     * three actions ago reads as if the last action produced it.
     */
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

/**
 * First character that cannot appear in an HTTP header value, or null.
 *
 * OkHttp rejects anything outside the visible-ASCII range outright, so a secret
 * containing a typographic quote or a multiplication sign is unreachable rather
 * than merely wrong. HTTP tolerates horizontal tab and space; it does not
 * tolerate `×`, `–`, curly quotes, or C1 punctuation that a paste can carry in
 * unnoticed.
 */
private fun String.firstHeaderHostileChar(): Char? =
    firstOrNull { it.code !in 0x20..0x7E && it != '\t' }
