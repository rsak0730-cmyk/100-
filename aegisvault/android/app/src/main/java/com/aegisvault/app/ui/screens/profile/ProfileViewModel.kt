package com.aegisvault.app.ui.screens.profile

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aegisvault.app.auth.AuthResult
import com.aegisvault.app.auth.AuthUser
import com.aegisvault.app.auth.BackendAccountProfile
import com.aegisvault.app.auth.BackendAuthException
import com.aegisvault.app.auth.BackendDevice
import com.aegisvault.app.core.network.ApiResult
import com.aegisvault.app.di.AppContainer
import com.aegisvault.app.domain.backup.isNoBackup
import com.aegisvault.app.domain.model.VaultCategory
import com.aegisvault.app.ui.screens.applock.AppLockDialogMode
import com.aegisvault.app.ui.screens.profile.ProfileAnalytics.AnalyticsRange
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * State holder for the Profile & Analytics dashboard.
 *
 * Data sources, all measured and account-scoped:
 *  - identity: the shared [com.aegisvault.app.auth.AuthViewModel] state
 *    (single source of truth, in sync with the Home header avatar);
 *  - storage + transfers: local Room projections aggregated by
 *    [ProfileAnalytics] (no file contents are ever read for statistics);
 *  - quota/status/dates: `GET /auth/me` on the bridge;
 *  - devices: `GET /auth/devices` — the account's live bridge sessions;
 *  - master-key recovery: the existing key-backup envelope probe.
 *
 * No tokens, keys, or secrets are ever held in [UiState].
 */
class ProfileViewModel(private val container: AppContainer) : ViewModel() {

    sealed interface SessionsUiState {
        data object Loading : SessionsUiState
        data class Loaded(val devices: List<BackendDevice>) : SessionsUiState
        data class Failed(val message: String) : SessionsUiState

        /** No backend session to manage (demo mode, or signed out of the bridge). */
        data class Unavailable(val message: String) : SessionsUiState
    }

    data class UiState(
        val user: AuthUser? = null,
        val isMock: Boolean = false,
        val storage: ProfileAnalytics.StorageSummary? = null,
        val transfers: ProfileAnalytics.TransferSummary? = null,
        val range: AnalyticsRange = AnalyticsRange.WEEK,
        val customStartMs: Long? = null,
        val customEndMs: Long? = null,
        val loadingAnalytics: Boolean = true,
        val analyticsError: String? = null,
        val backendProfile: BackendAccountProfile? = null,
        val sessions: SessionsUiState = SessionsUiState.Loading,
        val sessionsBusy: Boolean = false,
        val biometricEnabled: Boolean = true,
        /** Packed ARGB accent override; 0 = follow the theme palette. */
        val accentColorArgb: Int = 0,
        /** Human-readable master-key recovery status; null until checked. */
        val recoveryStatus: String? = null,
        /** App Lock (separate optional entry gate) state, mirrored for the UI. */
        val appLockConfigured: Boolean = false,
        val appLockInviteShown: Boolean = false,
        val appLockBiometricFingerprint: Boolean = false,
        val appLockBiometricFace: Boolean = false,
        val appLockTimeoutSeconds: Int = 30,
        /** Session-only dismissal of the non-intrusive Profile reminder. */
        val appLockReminderDismissed: Boolean = false,
        /** Non-null while the App Lock setup/manage dialog is open. */
        val appLockDialogMode: AppLockDialogMode? = null,
        val nameBusy: Boolean = false,
        val passwordBusy: Boolean = false,
        val actionMessage: String? = null,
        val actionError: String? = null,
    ) {
        /** True while the gentle Profile reminder should show (invited via the
         * one-time sheet, not set up yet, not dismissed this session). */
        val appLockReminderVisible: Boolean
            get() = !appLockConfigured && appLockInviteShown && !appLockReminderDismissed
    }

    private val _state = MutableStateFlow(
        UiState(
            user = container.authViewModel.state.value.user,
            isMock = container.authViewModel.state.value.isMock,
            range = ProfileAnalytics.rangeFromName(container.settings.state.value.analyticsRange),
            biometricEnabled = container.settings.state.value.biometricUnlock,
            accentColorArgb = container.settings.state.value.accentColorArgb,
            appLockConfigured = container.settings.state.value.appLockConfigured,
            appLockInviteShown = container.settings.state.value.appLockInviteShown,
            appLockBiometricFingerprint = container.settings.state.value.appLockBiometricFingerprint,
            appLockBiometricFace = container.settings.state.value.appLockBiometricFace,
            appLockTimeoutSeconds = container.settings.state.value.appLockTimeoutSeconds,
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val zone: ZoneId = ZoneId.systemDefault()
    private val dao get() = container.database.vaultDao()

    init {
        viewModelScope.launch {
            container.authViewModel.state.collect { auth ->
                _state.update { it.copy(user = auth.user, isMock = auth.isMock) }
            }
        }
        viewModelScope.launch {
            container.settings.state.collect { settings ->
                _state.update {
                    it.copy(
                        biometricEnabled = settings.biometricUnlock,
                        accentColorArgb = settings.accentColorArgb,
                        appLockConfigured = settings.appLockConfigured,
                        appLockInviteShown = settings.appLockInviteShown,
                        appLockBiometricFingerprint = settings.appLockBiometricFingerprint,
                        appLockBiometricFace = settings.appLockBiometricFace,
                        appLockTimeoutSeconds = settings.appLockTimeoutSeconds,
                    )
                }
            }
        }
        loadAnalytics()
        refreshProfileFromProvider()
        refreshSessions()
        loadRecoveryStatus()
    }

    // --- App Lock -----------------------------------------------------------

    /** Opens the first-time setup wizard (from the reminder or the row). */
    fun openAppLockSetup() {
        _state.update { it.copy(appLockDialogMode = AppLockDialogMode.SETUP) }
    }

    /** Opens the manage wizard for an already-configured App Lock. */
    fun openAppLockManage() {
        _state.update { it.copy(appLockDialogMode = AppLockDialogMode.MANAGE) }
    }

    fun dismissAppLockDialog() {
        _state.update { it.copy(appLockDialogMode = null) }
    }

    /** Hides the Profile reminder for this session only (setup stays one tap away). */
    fun dismissAppLockReminder() {
        _state.update { it.copy(appLockReminderDismissed = true) }
    }

    // --- analytics ---------------------------------------------------------

    fun setRange(range: AnalyticsRange, customStartMs: Long? = null, customEndMs: Long? = null) {
        if (range != AnalyticsRange.CUSTOM) container.settings.setAnalyticsRange(range.name)
        _state.update {
            it.copy(
                range = range,
                customStartMs = customStartMs ?: it.customStartMs,
                customEndMs = customEndMs ?: it.customEndMs,
            )
        }
        loadTransfers()
    }

    fun refresh() {
        loadAnalytics()
        refreshProfileFromProvider()
        refreshSessions()
        loadRecoveryStatus()
    }

    private fun loadAnalytics() {
        viewModelScope.launch {
            try {
                val items = dao.analyticsItems()
                val folderNames = dao.getAllFolders().associate { it.id to it.name }
                val storage = ProfileAnalytics.summarizeStorage(items, folderNames)
                _state.update { it.copy(storage = storage, loadingAnalytics = false, analyticsError = null) }
                loadTransfers(
                    items.associate { it.id to VaultCategory.fromWire(it.category) },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        loadingAnalytics = false,
                        analyticsError = "Couldn't summarise your vault. Pull to retry.",
                    )
                }
            }
        }
    }

    private fun loadTransfers(categoryByItemId: Map<String, VaultCategory>? = null) {
        viewModelScope.launch {
            try {
                val current = _state.value
                val (startMs, endMs) = ProfileAnalytics.rangeBounds(
                    range = current.range,
                    nowMs = System.currentTimeMillis(),
                    zone = zone,
                    customStartMs = current.customStartMs,
                    customEndMs = current.customEndMs,
                )
                val categories = categoryByItemId
                    ?: dao.analyticsItems().associate { it.id to VaultCategory.fromWire(it.category) }
                val summary = ProfileAnalytics.summarizeTransfers(
                    history = dao.transferHistorySince(startMs),
                    intents = dao.transferIntentsAll(),
                    categoryByItemId = categories,
                    rangeStartMs = startMs,
                    rangeEndExclusiveMs = endMs,
                    zone = zone,
                )
                _state.update { it.copy(transfers = summary) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(analyticsError = "Couldn't load transfer history.") }
            }
        }
    }

    /** Privacy control: wipes measured transfer history (rows only, not files). */
    fun clearTransferHistory() {
        viewModelScope.launch {
            runCatching { dao.clearTransferHistory() }
                .onSuccess {
                    loadTransfers()
                    _state.update {
                        it.copy(actionMessage = "Transfer history cleared on this device.")
                    }
                }
                .onFailure {
                    _state.update { it.copy(actionError = "Couldn't clear transfer history.") }
                }
        }
    }

    // --- identity ------------------------------------------------------------

    private fun refreshProfileFromProvider() {
        viewModelScope.launch {
            val result = runCatching { container.authProvider.reloadCurrentUser() }.getOrNull()
            if (result is AuthResult.Success) {
                container.authViewModel.syncCurrentUser(result.user)
            }
        }
    }

    fun updateDisplayName(name: String) {
        val clean = name.trim().take(80)
        if (clean.isEmpty()) {
            _state.update { it.copy(actionError = "Display name can't be empty.") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(nameBusy = true, actionError = null, actionMessage = null) }
            when (val result = container.authProvider.updateDisplayName(clean)) {
                is AuthResult.Success -> {
                    container.authViewModel.syncCurrentUser(result.user)
                    _state.update {
                        it.copy(nameBusy = false, actionMessage = "Display name updated.")
                    }
                }
                is AuthResult.Error ->
                    _state.update { it.copy(nameBusy = false, actionError = result.message) }
                else ->
                    _state.update {
                        it.copy(nameBusy = false, actionError = "Couldn't update your name. Try again.")
                    }
            }
        }
    }

    fun changePassword(currentPassword: String, newPassword: String) {
        viewModelScope.launch {
            _state.update { it.copy(passwordBusy = true, actionError = null, actionMessage = null) }
            when (val result = container.authProvider.changePassword(currentPassword, newPassword)) {
                is AuthResult.Success -> {
                    container.authViewModel.syncCurrentUser(result.user)
                    _state.update {
                        it.copy(passwordBusy = false, actionMessage = "Password changed.")
                    }
                }
                is AuthResult.Error ->
                    _state.update { it.copy(passwordBusy = false, actionError = result.message) }
                else ->
                    _state.update {
                        it.copy(passwordBusy = false, actionError = "Couldn't change your password. Try again.")
                    }
            }
        }
    }

    fun dismissActionFeedback() = _state.update { it.copy(actionMessage = null, actionError = null) }

    fun setBiometric(enabled: Boolean) {
        container.settings.setBiometricUnlock(enabled)
    }

    /** Sets (0 clears) the accent-color override; applies app-wide at once. */
    fun setAccentColor(argb: Int) {
        container.settings.setAccentColorArgb(argb)
    }

    // --- backend profile + devices --------------------------------------------

    fun refreshSessions() {
        val current = _state.value
        if (current.isMock) {
            _state.update {
                it.copy(
                    sessions = SessionsUiState.Unavailable(
                        "Demo mode — device sessions are managed by your real sign-in.",
                    ),
                )
            }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(sessions = SessionsUiState.Loading) }
            // freshAccessToken renews single-flight when the stored token
            // has expired instead of stranding the dashboard; a transient
            // bridge outage surfaces as unreachable, never as expired.
            val token = container.authViewModel.freshAccessToken()
            if (token == null) {
                _state.update {
                    it.copy(
                        sessions = SessionsUiState.Unavailable(
                            "No active bridge session on this device.",
                        ),
                    )
                }
                return@launch
            }
            try {
                val profile = container.authBackend.me(token)
                val devices = container.authBackend.devices(token)
                _state.update {
                    it.copy(backendProfile = profile, sessions = SessionsUiState.Loaded(devices))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: BackendAuthException) {
                _state.update { it.copy(sessions = SessionsUiState.Failed(friendlyError(e))) }
            } catch (e: Exception) {
                _state.update {
                    it.copy(sessions = SessionsUiState.Failed("Couldn't reach the server."))
                }
            }
        }
    }

    fun revokeDevice(deviceId: String) {
        viewModelScope.launch {
            val token = container.authViewModel.freshAccessToken() ?: return@launch
            _state.update { it.copy(sessionsBusy = true, actionError = null) }
            try {
                container.authBackend.revokeDevice(token, deviceId)
                _state.update {
                    it.copy(sessionsBusy = false, actionMessage = "Device signed out.")
                }
                refreshSessions()
            } catch (e: CancellationException) {
                throw e
            } catch (e: BackendAuthException) {
                _state.update { it.copy(sessionsBusy = false, actionError = friendlyError(e)) }
            }
        }
    }

    fun revokeOtherDevices() {
        viewModelScope.launch {
            val token = container.authViewModel.freshAccessToken() ?: return@launch
            _state.update { it.copy(sessionsBusy = true, actionError = null) }
            try {
                val count = container.authBackend.revokeOtherDevices(token)
                _state.update {
                    it.copy(
                        sessionsBusy = false,
                        actionMessage = if (count == 0) {
                            "No other devices were signed in."
                        } else {
                            "Signed out $count other device(s)."
                        },
                    )
                }
                refreshSessions()
            } catch (e: CancellationException) {
                throw e
            } catch (e: BackendAuthException) {
                _state.update { it.copy(sessionsBusy = false, actionError = friendlyError(e)) }
            }
        }
    }

    private fun friendlyError(e: BackendAuthException): String = when {
        // Connectivity/availability problems are not session problems: the
        // stored session is untouched and the next attempt renews it.
        e.isTransient -> "Couldn't reach the server. Check your connection and try again."
        e.httpStatus == 401 -> "Your session expired. Sign in again to manage devices."
        else -> "Server rejected the request (${e.httpStatus}). Try again."
    }

    // --- master-key recovery ----------------------------------------------------

    private fun loadRecoveryStatus() {
        viewModelScope.launch {
            val status = try {
                when (val result = container.masterKeyBackup.latestInfo()) {
                    is ApiResult.Success ->
                        if (result.isNoBackup()) {
                            "No recovery envelope stored yet — set one up in Settings."
                        } else {
                            "Recovery envelope stored on the server."
                        }
                    is ApiResult.Failure ->
                        "Couldn't check recovery status right now (Settings has details)."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Couldn't check recovery status right now (Settings has details)."
            }
            _state.update { it.copy(recoveryStatus = status) }
        }
    }

}
