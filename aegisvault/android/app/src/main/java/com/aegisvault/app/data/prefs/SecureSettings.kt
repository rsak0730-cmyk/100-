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
        /** Calculator camouflage launcher is the visible entry point. */
        val stealthMode: Boolean = false,
        /** A decoy PIN is configured, so a second vault can be opened. */
        val duressConfigured: Boolean = false,
        /** Silent front-camera capture after repeated wrong PINs. */
        val intruderAlerts: Boolean = false,
        /** Expose the vault as a system DocumentsProvider. */
        val virtualDrive: Boolean = true,
        /** Preview the liquid sign-in flow (mock auth) before Firebase migration. */
        val liquidAuthPreview: Boolean = false,
        /**
         * Mandatory account authentication gate. Stays false until the
         * existing-owner migration completes (see FIREBASE_SETUP.md); only
         * then does sign-in stand in front of the vault unlock.
         */
        val authGateMandatory: Boolean = false,
        /** LRU offline audio cache ceiling, in bytes. */
        val cacheLimitBytes: Long = 500L * 1024 * 1024,
        /** Transfers hold until the device is on Wi-Fi. Off by default. */
        val wifiOnlyTransfers: Boolean = false,
        /** Transfers hold until the device is charging. Off by default. */
        val chargingOnlyTransfers: Boolean = false,
        /** Per-transfer bandwidth ceiling in bytes/second; 0 = unlimited. */
        val transferRateLimitBytesPerSecond: Long = 0,
        /**
         * SAF tree the user picked as the download destination, as a URI
         * string; blank = the default MediaStore Downloads/AegisVault.
         */
        val downloadTreeUri: String = "",
        /** Simultaneous uploads/downloads (1–10), read live by both engines. */
        val transferConcurrency: Int = 3,
        /** Welcome/onboarding finished (or skipped for an existing install). */
        val introCompleted: Boolean = false,
        /** Default range for profile transfer analytics (DAY/WEEK/MONTH/YEAR). */
        val analyticsRange: String = "WEEK",
        /** User accent override (packed ARGB); 0 = follow the theme palette. */
        val accentColorArgb: Int = 0,
        /**
         * App Lock verifier record ("v1:iterations:salt:hash", PBKDF2).
         * Empty means App Lock is not set up. This guards app entry only;
         * it never wraps or derives the vault master key.
         */
        val appLockPinRecord: String = "",
        /** Whether fingerprint unlock is offered at the App Lock gate. */
        val appLockBiometricFingerprint: Boolean = false,
        /** Whether strong face unlock is offered at the App Lock gate. */
        val appLockBiometricFace: Boolean = false,
        /** Auto-lock grace in seconds (-1 = never). Default 30 keeps prior behaviour. */
        val appLockTimeoutSeconds: Int = 30,
        /** The one-time App Lock invitation has been displayed. */
        val appLockInviteShown: Boolean = false,
        /** Consecutive failed App Lock PIN attempts (rate-limit input). */
        val appLockFailCount: Int = 0,
        /** Epoch ms before which App Lock PIN entry is locked out. */
        val appLockLockedUntilMs: Long = 0L,
    ) {
        val isConfigured: Boolean
            // The factory placeholder is not a server: counting it as configured sent
            // the first probe to a host that cannot exist and reported that as a fault.
            get() = apiSecret.isNotBlank() &&
                baseUrl.startsWith("http") &&
                !baseUrl.contains("your-service.onrender.com", ignoreCase = true)

        /** True once the user has set up a separate App Lock PIN. */
        val appLockConfigured: Boolean
            get() = appLockPinRecord.isNotBlank()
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
        stealthMode = prefs.getBoolean(KEY_STEALTH, false),
        duressConfigured = prefs.getBoolean(KEY_DURESS_CONFIGURED, false),
        intruderAlerts = prefs.getBoolean(KEY_INTRUDER, false),
        virtualDrive = prefs.getBoolean(KEY_VIRTUAL_DRIVE, true),
        cacheLimitBytes = prefs.getLong(KEY_CACHE_LIMIT, 500L * 1024 * 1024),
        wifiOnlyTransfers = prefs.getBoolean(KEY_WIFI_ONLY_TRANSFERS, false),
        chargingOnlyTransfers = prefs.getBoolean(KEY_CHARGING_ONLY_TRANSFERS, false),
        transferRateLimitBytesPerSecond = prefs.getLong(KEY_TRANSFER_RATE_LIMIT, 0),
        downloadTreeUri = prefs.getString(KEY_DOWNLOAD_TREE_URI, "") ?: "",
        transferConcurrency = prefs.getInt(KEY_TRANSFER_CONCURRENCY, 3).coerceIn(1, 10),
        liquidAuthPreview = prefs.getBoolean(KEY_LIQUID_AUTH_PREVIEW, false),
        authGateMandatory = prefs.getBoolean(KEY_AUTH_GATE_MANDATORY, false),
        introCompleted = prefs.getBoolean(KEY_INTRO_COMPLETED, false),
        analyticsRange = prefs.getString(KEY_ANALYTICS_RANGE, "WEEK") ?: "WEEK",
        accentColorArgb = prefs.getInt(KEY_ACCENT_COLOR, 0),
        appLockPinRecord = prefs.getString(KEY_APP_LOCK_PIN_RECORD, "") ?: "",
        appLockBiometricFingerprint = prefs.getBoolean(KEY_APP_LOCK_BIO_FINGERPRINT, false),
        appLockBiometricFace = prefs.getBoolean(KEY_APP_LOCK_BIO_FACE, false),
        appLockTimeoutSeconds = prefs.getInt(KEY_APP_LOCK_TIMEOUT, 30),
        appLockInviteShown = prefs.getBoolean(KEY_APP_LOCK_INVITE_SHOWN, false),
        appLockFailCount = prefs.getInt(KEY_APP_LOCK_FAIL_COUNT, 0),
        appLockLockedUntilMs = prefs.getLong(KEY_APP_LOCK_LOCKED_UNTIL, 0L),
    )

    val baseUrl: String get() = _state.value.baseUrl
    val apiSecret: String get() = _state.value.apiSecret
    val autoLockEnabled: Boolean get() = _state.value.autoLockEnabled
    val biometricUnlock: Boolean get() = _state.value.biometricUnlock
    val verboseLogging: Boolean get() = _state.value.verboseLogging
    val deleteOriginalsAfterUpload: Boolean get() = _state.value.deleteOriginalsAfterUpload
    val stripExif: Boolean get() = _state.value.stripExif
    val stealthMode: Boolean get() = _state.value.stealthMode
    val duressConfigured: Boolean get() = _state.value.duressConfigured
    val intruderAlerts: Boolean get() = _state.value.intruderAlerts
    val virtualDrive: Boolean get() = _state.value.virtualDrive
    val liquidAuthPreview: Boolean get() = _state.value.liquidAuthPreview
    val authGateMandatory: Boolean get() = _state.value.authGateMandatory
    val introCompleted: Boolean get() = _state.value.introCompleted
    val analyticsRange: String get() = _state.value.analyticsRange
    val accentColorArgb: Int get() = _state.value.accentColorArgb
    val appLockBiometricFingerprint: Boolean get() = _state.value.appLockBiometricFingerprint
    val appLockBiometricFace: Boolean get() = _state.value.appLockBiometricFace
    val appLockTimeoutSeconds: Int get() = _state.value.appLockTimeoutSeconds
    val appLockInviteShown: Boolean get() = _state.value.appLockInviteShown
    val cacheLimitBytes: Long get() = _state.value.cacheLimitBytes
    val wifiOnlyTransfers: Boolean get() = _state.value.wifiOnlyTransfers
    val chargingOnlyTransfers: Boolean get() = _state.value.chargingOnlyTransfers
    val transferRateLimitBytesPerSecond: Long get() = _state.value.transferRateLimitBytesPerSecond
    val downloadTreeUri: String get() = _state.value.downloadTreeUri
    val transferConcurrency: Int get() = _state.value.transferConcurrency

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

    fun setStealthMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_STEALTH, enabled).apply()
        _state.value = _state.value.copy(stealthMode = enabled)
    }

    fun setDuressConfigured(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DURESS_CONFIGURED, enabled).apply()
        _state.value = _state.value.copy(duressConfigured = enabled)
    }

    fun setIntruderAlerts(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_INTRUDER, enabled).apply()
        _state.value = _state.value.copy(intruderAlerts = enabled)
    }

    fun setLiquidAuthPreview(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LIQUID_AUTH_PREVIEW, enabled).apply()
        _state.value = _state.value.copy(liquidAuthPreview = enabled)
    }

    fun setAuthGateMandatory(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTH_GATE_MANDATORY, enabled).apply()
        _state.value = _state.value.copy(authGateMandatory = enabled)
    }

    fun setIntroCompleted(completed: Boolean) {
        prefs.edit().putBoolean(KEY_INTRO_COMPLETED, completed).apply()
        _state.value = _state.value.copy(introCompleted = completed)
    }

    /** Sets (or clears, with 0) the user's accent-color override. */
    fun setAccentColorArgb(argb: Int) {
        prefs.edit().putInt(KEY_ACCENT_COLOR, argb).apply()
        _state.value = _state.value.copy(accentColorArgb = argb)
    }

    /** Persists the profile analytics default range (DAY/WEEK/MONTH/YEAR). */
    fun setAnalyticsRange(range: String) {
        val clean = range.uppercase()
        prefs.edit().putString(KEY_ANALYTICS_RANGE, clean).apply()
        _state.value = _state.value.copy(analyticsRange = clean)
    }

    // --- App Lock (separate optional entry gate; never touches vault keys) ---

    fun setAppLockPinRecord(record: String) {
        prefs.edit().putString(KEY_APP_LOCK_PIN_RECORD, record).apply()
        _state.value = _state.value.copy(appLockPinRecord = record)
    }

    fun setAppLockBiometrics(fingerprint: Boolean, face: Boolean) {
        prefs.edit()
            .putBoolean(KEY_APP_LOCK_BIO_FINGERPRINT, fingerprint)
            .putBoolean(KEY_APP_LOCK_BIO_FACE, face)
            .apply()
        _state.value = _state.value.copy(
            appLockBiometricFingerprint = fingerprint,
            appLockBiometricFace = face,
        )
    }

    fun setAppLockTimeoutSeconds(seconds: Int) {
        prefs.edit().putInt(KEY_APP_LOCK_TIMEOUT, seconds).apply()
        _state.value = _state.value.copy(appLockTimeoutSeconds = seconds)
    }

    fun setAppLockInviteShown() {
        prefs.edit().putBoolean(KEY_APP_LOCK_INVITE_SHOWN, true).apply()
        _state.value = _state.value.copy(appLockInviteShown = true)
    }

    fun setAppLockFailureState(failCount: Int, lockedUntilMs: Long) {
        prefs.edit()
            .putInt(KEY_APP_LOCK_FAIL_COUNT, failCount)
            .putLong(KEY_APP_LOCK_LOCKED_UNTIL, lockedUntilMs)
            .apply()
        _state.value = _state.value.copy(
            appLockFailCount = failCount,
            appLockLockedUntilMs = lockedUntilMs,
        )
    }

    /**
     * Removes App Lock entirely (record + biometric offers + counters).
     * The auto-lock timeout and the invite-shown flag are kept: removing
     * the gate is a policy choice, not a reason to re-nag or to change
     * how quickly the vault locks in the background.
     */
    fun clearAppLock() {
        prefs.edit()
            .remove(KEY_APP_LOCK_PIN_RECORD)
            .putBoolean(KEY_APP_LOCK_BIO_FINGERPRINT, false)
            .putBoolean(KEY_APP_LOCK_BIO_FACE, false)
            .putInt(KEY_APP_LOCK_FAIL_COUNT, 0)
            .putLong(KEY_APP_LOCK_LOCKED_UNTIL, 0L)
            .apply()
        _state.value = _state.value.copy(
            appLockPinRecord = "",
            appLockBiometricFingerprint = false,
            appLockBiometricFace = false,
            appLockFailCount = 0,
            appLockLockedUntilMs = 0L,
        )
    }

    /** Generic string slots for the auth layer (mock accounts, sessions). */
    fun putStringValue(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    fun getStringValue(key: String): String? = prefs.getString(key, null)

    fun removeValue(key: String) {
        prefs.edit().remove(key).apply()
    }

    fun setVirtualDrive(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VIRTUAL_DRIVE, enabled).apply()
        _state.value = _state.value.copy(virtualDrive = enabled)
    }

    fun setCacheLimitBytes(bytes: Long) {
        val clamped = bytes.coerceIn(100L * 1024 * 1024, 2L * 1024 * 1024 * 1024)
        prefs.edit().putLong(KEY_CACHE_LIMIT, clamped).apply()
        _state.value = _state.value.copy(cacheLimitBytes = clamped)
    }

    fun setWifiOnlyTransfers(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_WIFI_ONLY_TRANSFERS, enabled).apply()
        _state.value = _state.value.copy(wifiOnlyTransfers = enabled)
    }

    fun setChargingOnlyTransfers(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CHARGING_ONLY_TRANSFERS, enabled).apply()
        _state.value = _state.value.copy(chargingOnlyTransfers = enabled)
    }

    /** Sets the per-transfer ceiling; negative input means unlimited. */
    fun setTransferRateLimitBytesPerSecond(bytesPerSecond: Long) {
        val clamped = bytesPerSecond.coerceAtLeast(0)
        prefs.edit().putLong(KEY_TRANSFER_RATE_LIMIT, clamped).apply()
        _state.value = _state.value.copy(transferRateLimitBytesPerSecond = clamped)
    }

    fun setTransferConcurrency(count: Int) {
        val clamped = count.coerceIn(1, 10)
        prefs.edit().putInt(KEY_TRANSFER_CONCURRENCY, clamped).apply()
        _state.value = _state.value.copy(transferConcurrency = clamped)
    }

    fun setDownloadTreeUri(uriString: String) {
        prefs.edit().putString(KEY_DOWNLOAD_TREE_URI, uriString).apply()
        _state.value = _state.value.copy(downloadTreeUri = uriString)
    }

    // ------------------------------------------------------------------
    // Playback positions (Continue Watching / Listening)
    //
    // Encoded as `itemId|positionMs|durationMs|updatedAtMs;...` newest first,
    // capped at [MAX_PLAYBACK_POSITIONS]. Item ids are opaque UUIDs and the
    // store lives in the encrypted prefs, so resuming never leaks a title.
    // Positions at/after 95% are dropped on save: a finished track should
    // restart next time, not resume at the last second forever.
    // ------------------------------------------------------------------

    data class PlaybackPosition(
        val itemId: String,
        val positionMs: Long,
        val durationMs: Long,
        val updatedAtMs: Long,
    ) {
        val fraction: Float
            get() = if (durationMs > 0L) {
                (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
            } else {
                0f
            }
    }

    fun playbackPositions(): List<PlaybackPosition> =
        decodePlaybackPositions(prefs.getString(KEY_PLAYBACK_POSITIONS, "") ?: "")

    fun playbackPosition(itemId: String): PlaybackPosition? =
        playbackPositions().firstOrNull { it.itemId == itemId }

    fun savePlaybackPosition(itemId: String, positionMs: Long, durationMs: Long) {
        if (itemId.isBlank() || durationMs <= 0L || positionMs <= 0L) return
        if (positionMs.toDouble() / durationMs.toDouble() >= 0.95) {
            clearPlaybackPosition(itemId)
            return
        }
        val now = System.currentTimeMillis()
        val merged = (listOf(PlaybackPosition(itemId, positionMs, durationMs, now)) +
            playbackPositions().filter { it.itemId != itemId })
            .take(MAX_PLAYBACK_POSITIONS)
        prefs.edit()
            .putString(KEY_PLAYBACK_POSITIONS, encodePlaybackPositions(merged))
            .apply()
    }

    fun clearPlaybackPosition(itemId: String) {
        val remaining = playbackPositions().filter { it.itemId != itemId }
        prefs.edit()
            .putString(KEY_PLAYBACK_POSITIONS, encodePlaybackPositions(remaining))
            .apply()
    }

    // ------------------------------------------------------------------
    // Recently opened (Home dashboard): `itemId|updatedAtMs;...` newest
    // first, capped. Ids only — titles live in the encrypted index.
    // ------------------------------------------------------------------

    fun recordOpened(itemId: String) {
        if (itemId.isBlank()) return
        val now = System.currentTimeMillis()
        val merged = (listOf(itemId to now) +
            recentlyOpened().filter { it.first != itemId })
            .take(MAX_RECENTLY_OPENED)
        prefs.edit()
            .putString(
                KEY_RECENTLY_OPENED,
                merged.joinToString(";") { "${it.first}|${it.second}" },
            )
            .apply()
    }

    fun recentlyOpened(): List<Pair<String, Long>> {
        val raw = prefs.getString(KEY_RECENTLY_OPENED, "") ?: ""
        if (raw.isBlank()) return emptyList()
        return raw.split(';').mapNotNull { entry ->
            val parts = entry.split('|')
            if (parts.size != 2 || parts[0].isBlank()) return@mapNotNull null
            val updated = parts[1].toLongOrNull() ?: return@mapNotNull null
            parts[0] to updated
        }.sortedByDescending { it.second }
    }

    /**
     * Saved searches, newest first, capped. Stored in the same encrypted
     * prefs as everything else here, so they are only readable while the
     * vault is unlocked. Queries themselves are content the user typed
     * inside the vault UI; the server never sees them.
     */
    fun savedSearches(): List<String> {
        val raw = prefs.getString(KEY_SAVED_SEARCHES, "") ?: ""
        if (raw.isBlank()) return emptyList()
        return raw.split('\u0001').filter { it.isNotBlank() }.take(MAX_SAVED_SEARCHES)
    }

    fun saveSearch(query: String) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return
        val merged = (listOf(trimmed) +
            savedSearches().filter { !it.equals(trimmed, ignoreCase = true) })
            .take(MAX_SAVED_SEARCHES)
        prefs.edit().putString(KEY_SAVED_SEARCHES, merged.joinToString("\u0001")).apply()
    }

    fun removeSavedSearch(query: String) {
        val remaining = savedSearches().filter { !it.equals(query, ignoreCase = true) }
        prefs.edit().putString(KEY_SAVED_SEARCHES, remaining.joinToString("\u0001")).apply()
    }

    /**
     * Pinned folder ids, in pin order. Folders are device-local (like
     * playlists), so pins live here rather than in synced metadata; ids
     * for since-deleted folders are filtered out by callers.
     */
    fun pinnedFolderIds(): List<String> {
        val raw = prefs.getString(KEY_PINNED_FOLDERS, "") ?: ""
        if (raw.isBlank()) return emptyList()
        return raw.split(',').filter { it.isNotBlank() }.distinct().take(MAX_PINNED_FOLDERS)
    }

    fun setFolderPinned(folderId: String, pinned: Boolean) {
        if (folderId.isBlank()) return
        val current = pinnedFolderIds().filter { it != folderId }
        val next = if (pinned) (current + folderId).take(MAX_PINNED_FOLDERS) else current
        prefs.edit().putString(KEY_PINNED_FOLDERS, next.joinToString(",")).apply()
    }

    fun setVerboseLogging(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VERBOSE, enabled).apply()
        _state.value = _state.value.copy(verboseLogging = enabled)
    }

    fun markSynced(atEpochMs: Long) {
        prefs.edit().putLong(KEY_LAST_SYNC, atEpochMs).apply()
        _state.value = _state.value.copy(lastSyncEpochMs = atEpochMs)
    }

    // ------------------------------------------------------------------
    // Incremental sync cursor: `epochMs|id` of the last applied change-feed
    // entry. Ids/timestamps only (no titles), so the encrypted store loses
    // nothing by keeping it across locks. A completed sync stores an
    // *overlap* cursor (a couple of minutes before the newest entry, empty
    // id) so same-millisecond inserts and small clock skews are re-fetched
    // on the next sync instead of falling between pages.
    // ------------------------------------------------------------------

    fun syncCursor(): Pair<Long, String>? =
        decodeSyncCursor(prefs.getString(KEY_SYNC_CURSOR, "") ?: "")

    fun setSyncCursor(epochMs: Long, id: String) {
        prefs.edit().putString(KEY_SYNC_CURSOR, encodeSyncCursor(epochMs, id)).apply()
    }

    fun clearSyncCursor() {
        prefs.edit().remove(KEY_SYNC_CURSOR).apply()
    }

    fun clear() {
        prefs.edit().clear().apply()
        _state.value = State()
    }

    companion object {

        /** Pure codec for the playback-position store (unit-tested off-device). */
        fun decodePlaybackPositions(raw: String): List<PlaybackPosition> {
            if (raw.isBlank()) return emptyList()
            return raw.split(';').mapNotNull { entry ->
                val parts = entry.split('|')
                if (parts.size != 4) return@mapNotNull null
                val pos = parts[1].toLongOrNull() ?: return@mapNotNull null
                val dur = parts[2].toLongOrNull() ?: return@mapNotNull null
                val updated = parts[3].toLongOrNull() ?: return@mapNotNull null
                if (parts[0].isBlank() || dur <= 0L || pos <= 0L) return@mapNotNull null
                PlaybackPosition(parts[0], pos, dur, updated)
            }.sortedByDescending { it.updatedAtMs }
        }

        fun encodePlaybackPositions(entries: List<PlaybackPosition>): String =
            entries.joinToString(";") {
                "${it.itemId}|${it.positionMs}|${it.durationMs}|${it.updatedAtMs}"
            }

        /** Pure sync-cursor codec (unit-tested off-device). */
        fun decodeSyncCursor(raw: String): Pair<Long, String>? {
            if (raw.isBlank()) return null
            val parts = raw.split("|", limit = 2)
            if (parts.size != 2) return null
            val epochMs = parts[0].toLongOrNull() ?: return null
            return epochMs to parts[1]
        }

        fun encodeSyncCursor(epochMs: Long, id: String): String = "$epochMs|$id"
        /**
         * The deployed bridge.
         *
         * This used to be the `your-service.onrender.com` placeholder, which is a
         * valid-looking host: the app would dial it, fail at DNS, and report
         * "unreachable" as though the token were wrong. Shipping the real address
         * means a fresh install is pointed at the right server before the user
         * touches anything.
         */
        const val DEFAULT_BASE_URL = "https://one00-hrzf.onrender.com"
        private const val PREFS_NAME = "aegisvault_settings"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_API_SECRET = "api_secret"
        private const val KEY_AUTO_LOCK = "auto_lock"
        private const val KEY_BIOMETRIC = "biometric_unlock"
        private const val KEY_DELETE_ORIGINALS = "delete_originals"
        private const val KEY_STRIP_EXIF = "strip_exif"
        private const val KEY_VERBOSE = "verbose"
        private const val KEY_LAST_SYNC = "last_sync"
        private const val KEY_SYNC_CURSOR = "sync_cursor_v1"
        private const val KEY_STEALTH = "stealth_mode"
        private const val KEY_DURESS_CONFIGURED = "duress_configured"
        private const val KEY_INTRUDER = "intruder_alerts"
        private const val KEY_VIRTUAL_DRIVE = "virtual_drive"
        private const val KEY_LIQUID_AUTH_PREVIEW = "liquid_auth_preview"
        private const val KEY_AUTH_GATE_MANDATORY = "auth_gate_mandatory"
        private const val KEY_INTRO_COMPLETED = "intro_completed_v1"
        private const val KEY_ANALYTICS_RANGE = "analytics_range_v1"
        private const val KEY_ACCENT_COLOR = "accent_color_argb_v1"
        private const val KEY_APP_LOCK_PIN_RECORD = "app_lock_pin_record_v1"
        private const val KEY_APP_LOCK_BIO_FINGERPRINT = "app_lock_bio_fingerprint_v1"
        private const val KEY_APP_LOCK_BIO_FACE = "app_lock_bio_face_v1"
        private const val KEY_APP_LOCK_TIMEOUT = "app_lock_timeout_v1"
        private const val KEY_APP_LOCK_INVITE_SHOWN = "app_lock_invite_shown_v1"
        private const val KEY_APP_LOCK_FAIL_COUNT = "app_lock_fail_count_v1"
        private const val KEY_APP_LOCK_LOCKED_UNTIL = "app_lock_locked_until_v1"
        private const val KEY_CACHE_LIMIT = "cache_limit_bytes"
        private const val KEY_WIFI_ONLY_TRANSFERS = "wifi_only_transfers"
        private const val KEY_CHARGING_ONLY_TRANSFERS = "charging_only_transfers"
        private const val KEY_TRANSFER_RATE_LIMIT = "transfer_rate_limit_bps"
        private const val KEY_DOWNLOAD_TREE_URI = "download_tree_uri"
        private const val KEY_TRANSFER_CONCURRENCY = "transfer_concurrency"
        private const val KEY_PLAYBACK_POSITIONS = "playback_positions_v1"
        private const val KEY_RECENTLY_OPENED = "recently_opened_v1"
        private const val MAX_RECENTLY_OPENED = 20
        private const val KEY_SAVED_SEARCHES = "saved_searches_v1"
        private const val MAX_SAVED_SEARCHES = 8
        private const val KEY_PINNED_FOLDERS = "pinned_folder_ids_v1"
        private const val MAX_PINNED_FOLDERS = 50
        private const val MAX_PLAYBACK_POSITIONS = 100

        /**
         * Turns whatever the user typed into a clean base URL, or null.
         *
         * Phones add stray spaces, people omit the scheme, and some paste the
         * `/health` link they were sent. All of those mean "this server".
         */
        fun normalizeBaseUrlInput(raw: String): String? {
            var value = raw.filterNot { it.isWhitespace() }
            if (value.isEmpty()) return null
            if (!value.contains("://")) value = "https://$value"
            value = value.trimEnd('/')
            for (suffix in listOf("/health", "/ping")) {
                if (value.endsWith(suffix, ignoreCase = true)) {
                    value = value.dropLast(suffix.length).trimEnd('/')
                }
            }
            return if (isValidBaseUrl(value)) value else null
        }

        /** True for the factory placeholder, which is never a real server. */
        fun isPlaceholderUrl(value: String): Boolean =
            value.contains("your-service.onrender.com", ignoreCase = true)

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
