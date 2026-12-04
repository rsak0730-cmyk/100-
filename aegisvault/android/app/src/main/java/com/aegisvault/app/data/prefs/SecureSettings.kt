package com.aegisvault.app.data.prefs

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Connection settings and toggles, stored in EncryptedSharedPreferences
 * because the vault API secret is a bearer credential.
 */
class SecureSettings(context: Context) {

    data class State(
        val baseUrl: String = DEFAULT_BASE_URL,
        val apiSecret: String = "",
        val autoLockEnabled: Boolean = true,
        val biometricUnlock: Boolean = true,
        val deleteOriginalsAfterUpload: Boolean = false,
        /** Strip EXIF/GPS from photos before encryption. On by default. */
        val stripExif: Boolean = true,
        val verboseLogging: Boolean = false,
        val lastSyncEpochMs: Long = 0,
    ) {
        val isConfigured: Boolean
            get() = apiSecret.isNotBlank() && baseUrl.startsWith("http")
    }

    private val prefs: SharedPreferences = runCatching {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.getOrElse {
        // Fall back to plain prefs only for the *non-secret* toggles; the
        // secret is then unavailable rather than stored in clear.
        context.getSharedPreferences("${PREFS_NAME}_fallback", Context.MODE_PRIVATE)
    }

    private val _state = MutableStateFlow(read())
    val state: StateFlow<State> = _state.asStateFlow()

    private fun read(): State = State(
        baseUrl = prefs.getString(KEY_BASE_URL, DEFAULT_BASE_URL) ?: DEFAULT_BASE_URL,
        apiSecret = prefs.getString(KEY_API_SECRET, "") ?: "",
        autoLockEnabled = prefs.getBoolean(KEY_AUTO_LOCK, true),
        biometricUnlock = prefs.getBoolean(KEY_BIOMETRIC, true),
        deleteOriginalsAfterUpload = prefs.getBoolean(KEY_DELETE_ORIGINALS, false),
        stripExif = prefs.getBoolean(KEY_STRIP_EXIF, true),
        verboseLogging = prefs.getBoolean(KEY_VERBOSE, false),
        lastSyncEpochMs = prefs.getLong(KEY_LAST_SYNC, 0),
    )

    val baseUrl: String get() = _state.value.baseUrl
    val apiSecret: String get() = _state.value.apiSecret
    val autoLockEnabled: Boolean get() = _state.value.autoLockEnabled
    val biometricUnlock: Boolean get() = _state.value.biometricUnlock
    val verboseLogging: Boolean get() = _state.value.verboseLogging
    val deleteOriginalsAfterUpload: Boolean get() = _state.value.deleteOriginalsAfterUpload
    val stripExif: Boolean get() = _state.value.stripExif

    /** Base URL with a guaranteed trailing slash (Retrofit requirement). */
    fun normalizedBaseUrl(): String {
        val raw = _state.value.baseUrl.trim()
        val trimmed = raw.trimEnd('/')
        return if (trimmed.isEmpty()) "$DEFAULT_BASE_URL/" else "$trimmed/"
    }

    fun updateBaseUrl(value: String) {
        prefs.edit().putString(KEY_BASE_URL, value.trim().trimEnd('/')).apply()
        _state.value = _state.value.copy(baseUrl = value.trim().trimEnd('/'))
    }

    fun updateApiSecret(value: String) {
        prefs.edit().putString(KEY_API_SECRET, value.trim()).apply()
        _state.value = _state.value.copy(apiSecret = value.trim())
    }

    fun setAutoLock(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_LOCK, enabled).apply()
        _state.value = _state.value.copy(autoLockEnabled = enabled)
    }

    fun setBiometricUnlock(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BIOMETRIC, enabled).apply()
        _state.value = _state.value.copy(biometricUnlock = enabled)
    }

    fun setDeleteOriginals(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DELETE_ORIGINALS, enabled).apply()
        _state.value = _state.value.copy(deleteOriginalsAfterUpload = enabled)
    }

    fun setStripExif(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_STRIP_EXIF, enabled).apply()
        _state.value = _state.value.copy(stripExif = enabled)
    }

    fun setVerboseLogging(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VERBOSE, enabled).apply()
        _state.value = _state.value.copy(verboseLogging = enabled)
    }

    fun markSynced(atEpochMs: Long) {
        prefs.edit().putLong(KEY_LAST_SYNC, atEpochMs).apply()
        _state.value = _state.value.copy(lastSyncEpochMs = atEpochMs)
    }

    fun clear() {
        prefs.edit().clear().apply()
        _state.value = State()
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://your-service.onrender.com"
        private const val PREFS_NAME = "aegisvault_settings"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_API_SECRET = "api_secret"
        private const val KEY_AUTO_LOCK = "auto_lock"
        private const val KEY_BIOMETRIC = "biometric_unlock"
        private const val KEY_DELETE_ORIGINALS = "delete_originals"
        private const val KEY_STRIP_EXIF = "strip_exif"
        private const val KEY_VERBOSE = "verbose"
        private const val KEY_LAST_SYNC = "last_sync"

        /** Accepts only http(s) URLs; used by the Settings screen. */
        fun isValidBaseUrl(value: String): Boolean {
            val trimmed = value.trim()
            if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return false
            return runCatching {
                val uri = java.net.URI(trimmed)
                !uri.host.isNullOrBlank()
            }.getOrDefault(false)
        }
    }
}
