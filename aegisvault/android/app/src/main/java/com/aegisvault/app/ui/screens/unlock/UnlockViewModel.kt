package com.aegisvault.app.ui.screens.unlock

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aegisvault.app.core.crypto.VaultCryptoEngine
import com.aegisvault.app.core.security.MasterKeyBackup
import com.aegisvault.app.core.security.VaultKeyStore
import com.aegisvault.app.domain.backup.isNoBackup
import com.aegisvault.app.core.security.VaultSession
import com.aegisvault.app.data.remote.VaultApi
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
/** Authentication lifecycle phase driving the unlock/setup screen. */
enum class AuthPhase {
    /** Secure-storage presence is still being resolved; never show setup yet. */
    INITIALIZING,

    /** A vault exists locally and awaits PIN/biometric unlock. */
    LOCKED,

    /** No local vault exists (stable read) — first-run setup may proceed. */
    SETUP_REQUIRED,

    /** The server probe found an existing vault/backup; restore offered first. */
    RECOVERY_REQUIRED,

    /** Vault key is in memory and the session is open. */
    UNLOCKED,

    /** Secure storage could not be read; retry is offered, setup never is. */
    ERROR,
}

/**
 * Polls [read] until the answer is trustworthy. PRESENT wins immediately;
 * ABSENT must repeat [absentStreakToAccept] times in a row (a still-loading
 * prefs file can transiently read empty — that false ABSENT is exactly what
 * used to open the setup screen over a live vault); UNKNOWN reads reset the
 * streak and, if nothing decisive arrives within [attempts], are returned
 * as UNKNOWN so the caller can surface an error instead of guessing.
 */
internal fun pollVaultPresence(
    read: () -> VaultKeyStore.VaultPresence,
    attempts: Int = 25,
    absentStreakToAccept: Int = 3,
    sleepMs: Long = 100L,
    sleeper: (Long) -> Unit = { Thread.sleep(it) },
): VaultKeyStore.VaultPresence {
    var absentStreak = 0
    var last = VaultKeyStore.VaultPresence.UNKNOWN
    repeat(attempts) {
        last = runCatching { read() }.getOrDefault(VaultKeyStore.VaultPresence.UNKNOWN)
        when (last) {
            VaultKeyStore.VaultPresence.PRESENT -> return last
            VaultKeyStore.VaultPresence.ABSENT -> {
                absentStreak++
                if (absentStreak >= absentStreakToAccept) return last
            }
            VaultKeyStore.VaultPresence.UNKNOWN -> absentStreak = 0
        }
        sleeper(sleepMs)
    }
    return last
}

class UnlockViewModel(private val container: AppContainer) : ViewModel() {



    data class UiState(
        val needsSetup: Boolean = false,
        val isBusy: Boolean = false,
        val error: String? = null,
        val biometricAvailable: Boolean = false,
        val biometricEnrolled: Boolean = false,
        val unlocked: Boolean = false,
        /** Authoritative authentication phase (see [AuthPhase]). */
        val phase: AuthPhase = AuthPhase.INITIALIZING,
        /** Set only in [AuthPhase.ERROR]: why secure storage could not be read. */
        val authError: String? = null,
        /** One-time recovery key to show after setup; cleared on dismiss. */
        val recoveryKeyToShow: String? = null,
        /** Non-fatal setup note: vault created but its key backup failed. */
        val keyBackupWarning: String? = null,
        /** Setup guard: the server already holds a vault (items and/or a key backup). */
        val existingVaultOnServer: Boolean = false,
        val existingVaultHasBackup: Boolean = false,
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
        resolveAuthPhase()
    }

    /**
     * Resolves the initial authentication phase from secure storage.
     *
     * This is the fix for the intermittent "existing vault opens the setup
     * screen" bug: a storage read that transiently fails or reports empty
     * was mapped straight to setup — over a live vault. Presence is now
     * polled on IO (see [pollVaultPresence]); only a *stable* ABSENT read
     * means a genuinely new install, and an unreadable store lands in
     * [AuthPhase.ERROR] with a retry instead of ever offering setup.
     */
    private fun resolveAuthPhase() {
        viewModelScope.launch {
            val presence = withContext(Dispatchers.IO) {
                pollVaultPresence(read = { keyStore.vaultPresence() })
            }
            _state.value = when (presence) {
                VaultKeyStore.VaultPresence.PRESENT -> UiState(
                    phase = AuthPhase.LOCKED,
                    biometricEnrolled = runCatching { keyStore.hasBiometricCache() }
                        .getOrDefault(false),
                )
                VaultKeyStore.VaultPresence.ABSENT -> UiState(
                    phase = AuthPhase.SETUP_REQUIRED,
                    needsSetup = true,
                )
                VaultKeyStore.VaultPresence.UNKNOWN -> UiState(
                    phase = AuthPhase.ERROR,
                    needsSetup = false,
                    authError = "Your vault's secure storage could not be read. " +
                        "Your files are not affected — tap Try again. If this keeps " +
                        "happening, do not create a new vault.",
                )
            }
        }
    }

    /** Re-runs phase resolution after [AuthPhase.ERROR]. */
    fun retryAuthInit() {
        if (_state.value.phase != AuthPhase.ERROR) return
        _state.value = _state.value.copy(phase = AuthPhase.INITIALIZING, authError = null)
        resolveAuthPhase()
    }

    fun setBiometricAvailability(available: Boolean) {
        _state.value = _state.value.copy(biometricAvailable = available)
    }

    /**
     * First launch: create a brand new random vault key wrapped by the PIN —
     * but never silently. When the configured server already holds a vault
     * (items and/or a master-key backup), creation pauses with
     * [UiState.existingVaultOnServer] so the user can restore the ORIGINAL
     * key instead of orphaning every stored file; [forceNewKey] is the
     * explicit, warned override from that prompt.
     *
     * A successful creation also uploads the encrypted master-key backup
     * (password wrap + a fresh recovery key shown once), so a later
     * reinstall can restore this exact key.
     */
    fun createVault(pin: String, forceNewKey: Boolean = false) {
        if (pin.length < 6) {
            _state.value = _state.value.copy(error = "Use at least 6 digits")
            return
        }
        if (_state.value.isBusy) return
        _state.value = _state.value.copy(isBusy = true, error = null, keyBackupWarning = null)
        viewModelScope.launch {
            if (!forceNewKey) {
                val probe = runCatching { probeExistingVault() }
                    .getOrDefault(Probe.UNKNOWN)
                if (probe == Probe.HAS_BACKUP || probe == Probe.HAS_VAULT_NO_BACKUP) {
                    _state.value = _state.value.copy(
                        isBusy = false,
                        phase = AuthPhase.RECOVERY_REQUIRED,
                        existingVaultOnServer = true,
                        existingVaultHasBackup = probe == Probe.HAS_BACKUP,
                    )
                    return@launch
                }
            }
            val vaultKey = VaultCryptoEngine.newVaultKey()
            val chars = pin.toCharArray()
            try {
                withContext(Dispatchers.Default) {
                    keyStore.saveVault(chars, vaultKey)
                }
                session.unlock(vaultKey)
                val (recoveryRaw, recoveryText) = MasterKeyBackup.generateRecoveryKey()
                try {
                    val uploaded = withContext(Dispatchers.IO) {
                        runCatching {
                            container.masterKeyBackup.createAndUpload(vaultKey, chars, recoveryRaw)
                        }.getOrNull()
                    }
                    if (uploaded is com.aegisvault.app.core.network.ApiResult.Success) {
                        keyStore.markKeyBackedUp(MasterKeyBackup.keyId(vaultKey))
                        _state.value = _state.value.copy(recoveryKeyToShow = recoveryText)
                    } else {
                        _state.value = _state.value.copy(
                            keyBackupWarning = "Vault created, but its master-key backup could " +
                                "not be uploaded. Add it any time in Settings under Backup.",
                        )
                    }
                } finally {
                    recoveryRaw.fill(0)
                }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                _state.value = _state.value.copy(
                    isBusy = false,
                    error = t.message ?: "Could not create the vault",
                )
                return@launch
            } finally {
                chars.fill('\u0000')
            }
            bindRepository()
            _state.value = _state.value.copy(
                isBusy = false,
                unlocked = true, phase = AuthPhase.UNLOCKED,
                needsSetup = false,
                existingVaultOnServer = false,
            )
        }
    }

    /**
     * Reinstall restore with the vault password: downloads the server-side
     * master-key envelope, unwraps the ORIGINAL master key locally, and only
     * then writes local storage. Any failure leaves local storage untouched —
     * no replacement key is ever generated on this path.
     */
    fun restoreWithPassword(pin: String, serverSecret: String) {
        if (pin.length < 6) {
            _state.value = _state.value.copy(error = "Use at least 6 digits")
            return
        }
        if (_state.value.isBusy) return
        _state.value = _state.value.copy(isBusy = true, error = null)
        viewModelScope.launch {
            try {
                val envelope = fetchEnvelopeForRestore(serverSecret) ?: return@launch
                val chars = pin.toCharArray()
                try {
                    var vaultKey = withContext(Dispatchers.Default) {
                        runCatching { MasterKeyBackup.unwrapWithPassword(envelope, chars) }.getOrNull()
                    }
                    var usedEnvelope = envelope
                    if (vaultKey == null) {
                        // Rollback: the newest envelope may itself be the
                        // corrupt one; the server retains the previous
                        // generation precisely for this case.
                        val previousJson = fetchPreviousEnvelopeOrNull()
                        if (previousJson != null) {
                            val rolledBack = withContext(Dispatchers.Default) {
                                runCatching {
                                    MasterKeyBackup.unwrapWithPassword(previousJson, chars)
                                }.getOrNull()
                            }
                            if (rolledBack != null) {
                                vaultKey = rolledBack
                                usedEnvelope = previousJson
                            }
                        }
                    }
                    if (vaultKey == null) {
                        _state.value = _state.value.copy(
                            isBusy = false,
                            error = "Wrong password, or the stored key backup is corrupted.",
                        )
                        return@launch
                    }
                    finishRestore(vaultKey, pin, usedEnvelope)
                } finally {
                    chars.fill('\u0000')
                }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                Log.e(TAG, "password restore failed", t)
                _state.value = _state.value.copy(isBusy = false, error = t.message ?: "Restore failed")
            }
        }
    }

    /**
     * Reinstall restore with the recovery key: unwraps the original master
     * key without the password, stores it under a NEW PIN the user chooses,
     * and uploads a fresh backup (new PIN wrap + the same recovery key) so
     * both paths work from the next install.
     */
    fun restoreWithRecovery(recoveryText: String, newPin: String, serverSecret: String) {
        if (newPin.length < 6) {
            _state.value = _state.value.copy(error = "Choose a PIN of at least 6 digits")
            return
        }
        if (_state.value.isBusy) return
        val recoveryRaw = MasterKeyBackup.parseRecoveryKey(recoveryText) ?: run {
            _state.value = _state.value.copy(error = "That recovery key doesn't look right.")
            return
        }
        _state.value = _state.value.copy(isBusy = true, error = null)
        viewModelScope.launch {
            try {
                val envelope = fetchEnvelopeForRestore(serverSecret) ?: return@launch
                var vaultKey = withContext(Dispatchers.Default) {
                    runCatching { MasterKeyBackup.unwrapWithRecovery(envelope, recoveryRaw) }.getOrNull()
                }
                var usedEnvelope = envelope
                if (vaultKey == null) {
                    // Rollback to the previous generation (see password path).
                    val previousJson = fetchPreviousEnvelopeOrNull()
                    if (previousJson != null) {
                        val rolledBack = withContext(Dispatchers.Default) {
                            runCatching {
                                MasterKeyBackup.unwrapWithRecovery(previousJson, recoveryRaw)
                            }.getOrNull()
                        }
                        if (rolledBack != null) {
                            vaultKey = rolledBack
                            usedEnvelope = previousJson
                        }
                    }
                }
                if (vaultKey == null) {
                    _state.value = _state.value.copy(
                        isBusy = false,
                        error = "That recovery key doesn't unlock this backup, or the backup is corrupted.",
                    )
                    return@launch
                }
                // Fresh backup under the new PIN (best effort; the restore
                // itself does not depend on the upload succeeding).
                val newChars = newPin.toCharArray()
                try {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            container.masterKeyBackup.createAndUpload(vaultKey, newChars, recoveryRaw)
                        }
                    }
                } finally {
                    newChars.fill('\u0000')
                }
                finishRestore(vaultKey, newPin, usedEnvelope)
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                Log.e(TAG, "recovery restore failed", t)
                _state.value = _state.value.copy(isBusy = false, error = t.message ?: "Restore failed")
            } finally {
                recoveryRaw.fill(0)
            }
        }
    }

    fun dismissRecoveryKey() {
        _state.value = _state.value.copy(recoveryKeyToShow = null)
    }

    /**
     * Downloads the current server envelope for a restore attempt, applying
     * the typed server secret first. Returns null (with the error already in
     * state) when there is nothing to restore from.
     */
    private suspend fun fetchEnvelopeForRestore(serverSecret: String): String? {
        if (serverSecret.isNotBlank()) container.settings.updateApiSecret(serverSecret)
        val fetched = withContext(Dispatchers.IO) {
            runCatching { container.masterKeyBackup.fetchLatestEnvelope() }.getOrNull()
        }
        return when (fetched) {
            is com.aegisvault.app.core.network.ApiResult.Success -> fetched.value
            is com.aegisvault.app.core.network.ApiResult.Failure -> {
                _state.value = _state.value.copy(
                    isBusy = false,
                    error = if (fetched.isNoBackup()) {
                        "No master-key backup is stored on this server, so there is " +
                            "nothing to restore from here."
                    } else {
                        fetched.message
                    },
                )
                null
            }
            null -> {
                _state.value = _state.value.copy(
                    isBusy = false,
                    error = "Could not reach the server. Check the address and secret, then try again.",
                )
                null
            }
        }
    }

    /** Previous-generation envelope for rollback, or null when unavailable. */
    private suspend fun fetchPreviousEnvelopeOrNull(): String? {
        val fetched = withContext(Dispatchers.IO) {
            runCatching { container.masterKeyBackup.fetchPreviousEnvelope() }.getOrNull()
        }
        return (fetched as? com.aegisvault.app.core.network.ApiResult.Success)?.value
    }

    /**
     * Shared restore tail: verify the key fingerprint, persist the recovered
     * key under [pin], open the session. Wipes [vaultKey] on every path.
     */
    private suspend fun finishRestore(vaultKey: ByteArray, pin: String, envelopeJson: String) {
        val kid = MasterKeyBackup.keyId(vaultKey)
        val expectedId = MasterKeyBackup.parseKeyId(envelopeJson)
        if (expectedId != null && kid != expectedId) {
            vaultKey.fill(0)
            _state.value = _state.value.copy(
                isBusy = false,
                error = "This backup belongs to a different master key. Nothing was changed.",
            )
            return
        }
        val chars = pin.toCharArray()
        try {
            withContext(Dispatchers.Default) { keyStore.saveVault(chars, vaultKey) }
        } finally {
            chars.fill('\u0000')
        }
        session.unlock(vaultKey)
        vaultKey.fill(0)
        // Deterministic derivation check: the session's derived keys must
        // fingerprint back to the verified envelope key id. Anything else
        // means the in-memory key material was corrupted between unwrap
        // and unlock — refuse to open rather than bind a wrong codec.
        val derivedKid = session.keysOrNull()?.vaultKey?.let { MasterKeyBackup.keyId(it) }
        if (derivedKid != kid) {
            session.lock()
            _state.value = _state.value.copy(
                isBusy = false,
                error = "Restore verification failed. Nothing was changed.",
            )
            return
        }
        keyStore.markKeyBackedUp(kid)
        bindRepository()
        withContext(Dispatchers.IO) { runCatching { container.repository.restoreNames() } }
        _state.value = _state.value.copy(
            isBusy = false,
            unlocked = true, phase = AuthPhase.UNLOCKED,
            needsSetup = false,
            existingVaultOnServer = false,
        )
    }

    private enum class Probe { NONE, HAS_BACKUP, HAS_VAULT_NO_BACKUP, UNKNOWN }

    /**
     * What the configured server already holds, for the setup guard. UNKNOWN
     * (no secret configured, offline, bad secret) never blocks creation —
     * first-run setup must keep working offline; only a *positive* sighting
     * of an existing vault pauses to warn.
     */
    private suspend fun probeExistingVault(): Probe {
        val secret = container.settings.apiSecret
        if (secret.isBlank()) return Probe.UNKNOWN
        val backup = withContext(Dispatchers.IO) {
            runCatching { container.masterKeyBackup.latestInfo() }.getOrNull()
        }
        if (backup is com.aegisvault.app.core.network.ApiResult.Success) return Probe.HAS_BACKUP
        val items = withContext(Dispatchers.IO) {
            runCatching { container.api.items(VaultApi.bearer(secret), limit = 1) }.getOrNull()
        }
        if (items == null || !items.isSuccessful) return Probe.UNKNOWN
        val count = items.body()?.count ?: -1
        return when {
            count > 0 -> Probe.HAS_VAULT_NO_BACKUP
            count == 0 -> Probe.NONE
            else -> Probe.UNKNOWN
        }
    }

    /**
     * First-unlock-after-update migration: ensure the server holds a usable
     * backup for the CURRENT master key. Idempotent and quiet — it runs off
     * the unlock critical path, and any failure simply retries next unlock
     * (the local backed-up flag is only set on a confirmed upload).
     */
    private fun launchKeyBackupMigration(vaultKeyCopy: ByteArray, pin: String) {
        if (keyStore.backedUpKeyId() == MasterKeyBackup.keyId(vaultKeyCopy)) {
            vaultKeyCopy.fill(0)
            return
        }
        viewModelScope.launch {
            val chars = pin.toCharArray()
            try {
                migrateKeyBackup(vaultKeyCopy, chars)
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                Log.w(TAG, "master-key backup migration deferred", t)
            } finally {
                chars.fill('\u0000')
                vaultKeyCopy.fill(0)
            }
        }
    }

    private suspend fun migrateKeyBackup(vaultKey: ByteArray, pinChars: CharArray) {
        val kid = MasterKeyBackup.keyId(vaultKey)
        if (keyStore.backedUpKeyId() == kid) return
        val fetched = withContext(Dispatchers.IO) {
            runCatching { container.masterKeyBackup.fetchLatestEnvelope() }.getOrNull()
        }
        val uploaded: com.aegisvault.app.core.network.ApiResult<*>? = when (fetched) {
            is com.aegisvault.app.core.network.ApiResult.Success -> {
                if (MasterKeyBackup.parseKeyId(fetched.value) == kid) {
                    // A password wrap already stored may belong to an OLD PIN
                    // (e.g. after a PIN change on another device missed its
                    // rewrap). Only vouch for it when the CURRENT pin unwraps
                    // it; otherwise rewrite the wrap, preserving recovery.
                    val current = withContext(Dispatchers.Default) {
                        runCatching {
                            MasterKeyBackup.unwrapWithPassword(fetched.value, pinChars)
                        }.getOrNull()
                    }
                    if (current != null) {
                        current.fill(0)
                        keyStore.markKeyBackedUp(kid)
                        null
                    } else {
                        val merged = withContext(Dispatchers.Default) {
                            MasterKeyBackup.withPasswordWrap(fetched.value, vaultKey, pinChars)
                        }
                        container.masterKeyBackup.uploadEnvelope(merged)
                    }
                } else {
                    // A backup for a different (older) key lineage: the current
                    // device key is authoritative now, so replace it.
                    container.masterKeyBackup.createAndUpload(vaultKey, pinChars, null)
                }
            }
            is com.aegisvault.app.core.network.ApiResult.Failure ->
                if (fetched.isNoBackup()) {
                    container.masterKeyBackup.createAndUpload(vaultKey, pinChars, null)
                } else {
                    null // offline/unreachable: retry on a later unlock
                }
            null -> null
        }
        if (uploaded is com.aegisvault.app.core.network.ApiResult.Success) {
            keyStore.markKeyBackedUp(kid)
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
                _state.value = _state.value.copy(isBusy = false, unlocked = true, phase = AuthPhase.UNLOCKED, error = null)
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
            val migrationKey = vaultKey.copyOf()
            vaultKey.fill(0)
            bindRepository()
            // First-unlock-after-update migration (no-op once backed up).
            launchKeyBackupMigration(migrationKey, pin)
            // Lock overwrites the plaintext projection; rebuild it from the
            // ciphertext so the gallery is not title-less on the second unlock.
            withContext(Dispatchers.IO) { runCatching { container.repository.restoreNames() } }
            if (container.settings.biometricUnlock) {
                session.keysOrNull()?.vaultKey?.let(keyStore::cacheForBiometrics)
            }
            _state.value = _state.value.copy(isBusy = false, unlocked = true, phase = AuthPhase.UNLOCKED, error = null)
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
        _state.value = _state.value.copy(unlocked = true, phase = AuthPhase.UNLOCKED, error = null)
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
        _state.value = _state.value.copy(
            unlocked = false,
            phase = if (_state.value.phase == AuthPhase.UNLOCKED) {
                AuthPhase.LOCKED
            } else {
                _state.value.phase
            },
        )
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
        _state.value = UiState(phase = AuthPhase.SETUP_REQUIRED, needsSetup = true)
    }

    private fun performBusy(block: suspend () -> Unit) {
        _state.value = _state.value.copy(isBusy = true, error = null)
        viewModelScope.launch {
            try {
                block()
                bindRepository()
                _state.value = _state.value.copy(isBusy = false, unlocked = true, phase = AuthPhase.UNLOCKED)
            } catch (t: Throwable) {
                _state.value = _state.value.copy(isBusy = false, error = t.message ?: "Failed")
            }
        }
    }

    private companion object {
        const val TAG = "UnlockViewModel"

        /** Wrong PINs in a row before a capture is taken. */
        const val INTRUDER_THRESHOLD = 3
    }

    private fun bindRepository() {
        session.keysOrNull()?.metaKey?.let(container.repository::bindCodec)
    }
}
