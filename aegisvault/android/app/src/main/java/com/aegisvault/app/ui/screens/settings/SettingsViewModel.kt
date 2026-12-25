package com.aegisvault.app.ui.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aegisvault.app.core.crypto.VaultCryptoEngine
import com.aegisvault.app.core.network.ApiResult
import com.aegisvault.app.domain.usecase.UploadFileUseCase
import com.aegisvault.app.data.prefs.SecureSettings
import com.aegisvault.app.data.remote.VaultApi
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.di.ConnectionStatus
import com.aegisvault.app.domain.backup.IndexBackupService
import com.aegisvault.app.core.security.MasterKeyBackup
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
        /** Offline music cache ceiling in MB (100–2048). */
        val cacheLimitMb: Int = 500,
        /** Transfers hold until on Wi-Fi. */
        val wifiOnlyTransfers: Boolean = false,
        /** Transfers hold until charging. */
        val chargingOnlyTransfers: Boolean = false,
        /** Liquid sign-in preview (demo auth) is enabled. */
        val liquidAuthPreview: Boolean = false,
        /** Show the account sign-out row (auth gate active or preview on). */
        val showAccountSignOut: Boolean = false,
        /** Per-transfer speed cap in MB/s; 0 = unlimited. */
        val transferLimitMb: Int = 0,
        /** Simultaneous uploads/downloads (1–10). */
        val transferConcurrency: Int = 3,
        /** Log request lines (never the secret) for diagnosing connection trouble. */
        val verboseLogging: Boolean = false,
        val duressBusy: Boolean = false,
        /** A diagnostic test upload is in flight. */
        val uploadTestBusy: Boolean = false,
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
        // --- master-key recovery -------------------------------------------
        val recoveryKeyInProgress: Boolean = false,
        val recoveryKeyStatus: String? = null,
        val recoveryKeyFailed: Boolean = false,
        /** One-time recovery key text; cleared on dismiss. Never persisted. */
        val showRecoveryKeyOnce: String? = null,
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
            cacheLimitMb = (settings.cacheLimitBytes / (1024L * 1024L)).toInt(),
            wifiOnlyTransfers = settings.wifiOnlyTransfers,
            chargingOnlyTransfers = settings.chargingOnlyTransfers,
            transferLimitMb = (settings.transferRateLimitBytesPerSecond / (1024L * 1024L)).toInt(),
            transferConcurrency = settings.transferConcurrency,
            verboseLogging = settings.verboseLogging,
            liquidAuthPreview = settings.liquidAuthPreview,
            showAccountSignOut = container.authGateActive,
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
        saveBaseUrl(url)
    }

    /** Normalises and saves the address; false (with an error shown) if unusable. */
    private fun saveBaseUrl(url: String): Boolean {
        val clean = SecureSettings.normalizeBaseUrlInput(url)
        if (clean == null) {
            _state.value = _state.value.copy(error = "Enter a valid server address, e.g. https://my-bridge.onrender.com")
            return false
        }
        settings.updateBaseUrl(clean)
        container.refreshNetwork()
        _state.value = fromSettings().copy(message = "Saved")
        return true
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

    fun setLiquidAuthPreview(enabled: Boolean) {
        settings.setLiquidAuthPreview(enabled)
        _state.value = _state.value.copy(
            liquidAuthPreview = enabled,
            showAccountSignOut = container.authGateActive,
        )
    }

    /** Explicit account sign-out (spec: no silent/remember-me sessions). */
    fun signOutAccount() {
        container.authViewModel.signOut()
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

    /**
     * Uploads a tiny generated text file through the real upload path.
     *
     * It needs no file picker, so it separates "the upload pipeline works" from
     * "I could not choose a file", and it reports the exact failure instead of
     * leaving the user guessing. The file lands in the vault like any other
     * and can be deleted from there.
     */
    fun sendTestUpload() {
        if (_state.value.uploadTestBusy) return
        val keys = container.session.keysOrNull()
        if (keys == null) {
            _state.value = _state.value.copy(error = "Unlock the vault first")
            return
        }
        if (!settings.state.value.isConfigured) {
            _state.value = _state.value.copy(error = "Set the server address and secret first")
            return
        }
        _state.value = _state.value.copy(uploadTestBusy = true, error = null, message = null)
        viewModelScope.launch {
            val file = java.io.File(container.appContext.cacheDir, "aegis-test-${System.currentTimeMillis()}.txt")
            val outcome: ApiResult<com.aegisvault.app.domain.model.UploadReceipt> = try {
                withContext(Dispatchers.IO) {
                    file.writeText("AegisVault upload test ${java.util.Date()}\n".repeat(20))
                }
                container.uploadUseCase.execute(
                    UploadFileUseCase.Request(
                        uri = android.net.Uri.fromFile(file),
                        metasKey = keys.metaKey,
                        aesKey = keys.aesKey,
                        folderId = null,
                        stripExif = false,
                    ),
                ) { }
            } catch (t: kotlinx.coroutines.CancellationException) {
                throw t
            } catch (t: Throwable) {
                ApiResult.Failure(t.message ?: t.javaClass.simpleName, cause = t)
            } finally {
                runCatching { file.delete() }
            }
            when (outcome) {
                is ApiResult.Success -> {
                    container.repository.sync()
                    _state.value = _state.value.copy(
                        uploadTestBusy = false,
                        message = "Test upload worked. A small text file is now in your vault.",
                    )
                }
                is ApiResult.Failure -> {
                    val detail = outcome.cause?.javaClass?.simpleName?.let { " [$it]" }.orEmpty()
                    _state.value = _state.value.copy(
                        uploadTestBusy = false,
                        error = "Test upload failed: ${outcome.message}$detail",
                    )
                }
            }
        }
    }

    fun setCacheLimitMb(megabytes: Int) {
        settings.setCacheLimitBytes(megabytes.toLong() * 1024L * 1024L)
        _state.value = _state.value.copy(cacheLimitMb = (settings.cacheLimitBytes / (1024L * 1024L)).toInt())
    }

    fun setVerboseLogging(enabled: Boolean) {
        settings.setVerboseLogging(enabled)
        _state.value = _state.value.copy(verboseLogging = enabled)
    }

    fun setWifiOnlyTransfers(enabled: Boolean) {
        settings.setWifiOnlyTransfers(enabled)
        _state.value = _state.value.copy(wifiOnlyTransfers = enabled)
    }

    fun setChargingOnlyTransfers(enabled: Boolean) {
        settings.setChargingOnlyTransfers(enabled)
        _state.value = _state.value.copy(chargingOnlyTransfers = enabled)
    }

    fun setTransferConcurrency(count: Int) {
        settings.setTransferConcurrency(count)
        _state.value = _state.value.copy(
            transferConcurrency = settings.transferConcurrency,
        )
    }

    fun setTransferLimitMb(megabytesPerSecond: Int) {
        settings.setTransferRateLimitBytesPerSecond(
            if (megabytesPerSecond <= 0) 0 else megabytesPerSecond.toLong() * 1024L * 1024L,
        )
        _state.value = _state.value.copy(transferLimitMb = megabytesPerSecond.coerceAtLeast(0))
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
    fun testConnection(secret: String): Boolean {
        // Always probe the shipped address. A saved override from an older build
        // must not be able to redirect the check somewhere the user did not intend.
        saveBaseUrl(DEFAULT_SERVER_URL)

        // The pasted secret is judged and then SAVED here. The Settings screen has no
        // separate Save button (its comment says "Test saves first"), but nothing ever
        // saved it: the checks below read the previously stored secret, so a correct
        // paste was reported as "must be at least 16 characters" because the old,
        // empty or short value was what got measured.
        val typed = secret.trim()
        if (typed.isNotEmpty()) {
            // Report a malformed secret here rather than letting OkHttp throw
            // "Unexpected char 0xd7 at 8 in authorization value", which names neither
            // the field nor the fix.
            typed.firstHeaderHostileChar()?.let { char ->
                container.connectionStatus.value = ConnectionStatus.Broken(
                    "The secret contains '$char' (U+%04X) — use plain ASCII only"
                        .format(char.code),
                )
                return false
            }
            // The bridge refuses to start with a secret under 16 characters, so a
            // shorter one cannot be right. Say how much arrived: that shows at once
            // whether the paste was cut off. Nothing is saved in this case.
            val minLength = 16
            if (typed.length < minLength) {
                container.connectionStatus.value = ConnectionStatus.Broken(
                    "Only ${typed.length} characters reached the app, but the server's secret " +
                        "is at least $minLength, so it was probably cut off when pasting. " +
                        "Tap the eye icon to see what was received. Your saved secret was not changed.",
                )
                return false
            }
            updateSecret(typed)
        }
        if (settings.apiSecret.isBlank()) {
            container.connectionStatus.value = ConnectionStatus.Broken(
                "No secret saved yet. Paste it into the token box, then tap Test connection.",
            )
            return false
        }

        container.connectionStatus.value = ConnectionStatus.Checking
        // appScope, not viewModelScope: the verdict belongs to the app-level
        // connectionStatus (see the doc above), and a cancelled ViewModel
        // scope must not silently discard it back into a stuck "Checking".
        container.appScope.launch {
            container.connectionStatus.value = container.probeConnection()
        }
        return true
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
            if (ok) {
                // The PIN changed locally; keep the server key backup in step
                // so a future reinstall accepts the NEW PIN.
                rewrapKeyBackup(keys.vaultKey, oldPin, newPin)
            }
            _state.value = _state.value.copy(
                busy = false,
                error = if (ok) null else "Current PIN is incorrect",
                message = if (ok) "Master PIN updated" else null,
            )
        }
    }

    /**
     * Keeps the server-side master-key backup usable after a PIN change: the
     * password wrap is re-wrapped under the new PIN (the recovery wrap, if
     * any, is preserved). Best effort — the PIN change itself has already
     * been applied locally, and any miss is retried by the unlock-time
     * migration on the next unlock.
     */
    private suspend fun rewrapKeyBackup(vaultKey: ByteArray, oldPin: String, newPin: String) {
        val vaultKeyCopy = vaultKey.copyOf()
        val oldChars = oldPin.toCharArray()
        val newChars = newPin.toCharArray()
        try {
            val fetched = runCatching {
                container.masterKeyBackup.fetchLatestEnvelope()
            }.getOrNull()
            val uploaded = when (fetched) {
                is ApiResult.Success -> {
                    val rewrapped = container.masterKeyBackup.rewrapAndUpload(
                        fetched.value, oldChars, newChars,
                    )
                    if (rewrapped is ApiResult.Success) {
                        rewrapped
                    } else {
                        // The stored envelope is not unwrappable with the old
                        // PIN (different lineage or corrupted): this device's
                        // key is authoritative now, so write a fresh envelope.
                        container.masterKeyBackup.createAndUpload(vaultKeyCopy, newChars, null)
                    }
                }
                else -> container.masterKeyBackup.createAndUpload(vaultKeyCopy, newChars, null)
            }
            if (uploaded is ApiResult.Success) {
                container.keyStore.markKeyBackedUp(MasterKeyBackup.keyId(vaultKeyCopy))
            }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            // Offline or server error: the unlock-time migration retries.
        } finally {
            oldChars.fill('\u0000')
            newChars.fill('\u0000')
            vaultKeyCopy.fill(0)
        }
    }

    /**
     * Mints a fresh recovery key and uploads an envelope carrying its wrap,
     * preserving the existing password wrap when there is one. The key text
     * is shown exactly once via [UiState.showRecoveryKeyOnce]; it is never
     * persisted anywhere. Replaces any previous recovery key.
     */
    fun createNewRecoveryKey() {
        val keys = container.session.keysOrNull() ?: run {
            _state.value = _state.value.copy(error = "Unlock the vault first")
            return
        }
        if (_state.value.recoveryKeyInProgress) return
        _state.value = _state.value.copy(
            recoveryKeyInProgress = true,
            recoveryKeyStatus = null,
            recoveryKeyFailed = false,
            showRecoveryKeyOnce = null,
        )
        viewModelScope.launch {
            val vaultKeyCopy = keys.vaultKey.copyOf()
            val (raw, text) = MasterKeyBackup.generateRecoveryKey()
            try {
                val existing = runCatching {
                    container.masterKeyBackup.fetchLatestEnvelope()
                }.getOrNull()
                val existingJson = (existing as? ApiResult.Success)?.value
                val result = container.masterKeyBackup.replaceRecoveryAndUpload(
                    existingJson, vaultKeyCopy, raw,
                )
                when (result) {
                    is ApiResult.Success -> {
                    // Only vouch for "backed up" locally when the stored
                    // envelope also carries a password wrap; a recovery-only
                    // envelope is completed by the unlock-time migration.
                    if (existingJson != null && MasterKeyBackup.hasPasswordWrap(existingJson)) {
                        container.keyStore.markKeyBackedUp(MasterKeyBackup.keyId(vaultKeyCopy))
                    }
                    _state.value = _state.value.copy(
                        recoveryKeyInProgress = false,
                        recoveryKeyFailed = false,
                        recoveryKeyStatus = "Recovery key saved. Write it down somewhere " +
                            "safe — it is shown only once.",
                        showRecoveryKeyOnce = text,
                    )
                    }
                    is ApiResult.Failure -> {
                        _state.value = _state.value.copy(
                            recoveryKeyInProgress = false,
                            recoveryKeyFailed = true,
                            recoveryKeyStatus = result.message,
                        )
                    }
                }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                _state.value = _state.value.copy(
                    recoveryKeyInProgress = false,
                    recoveryKeyFailed = true,
                    recoveryKeyStatus = t.message ?: "Could not save the recovery key.",
                )
            } finally {
                raw.fill(0)
                vaultKeyCopy.fill(0)
            }
        }
    }

    /** Hides the one-time recovery key from [createNewRecoveryKey]. */
    fun dismissRecoveryKeyOnce() {
        _state.value = _state.value.copy(showRecoveryKeyOnce = null)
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
        /**
         * The deployed bridge.
         *
         * Fixed at build time. It used to be a free-text field pre-filled with the
         * `your-service.onrender.com` placeholder, which resolves like a real host,
         * so an unsaved edit produced a DNS failure that was indistinguishable from
         * a wrong token. One backend, one address.
         */
        const val DEFAULT_SERVER_URL = "https://one00-hrzf.onrender.com"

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
