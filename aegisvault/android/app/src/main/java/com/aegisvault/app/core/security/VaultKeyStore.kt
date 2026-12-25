package com.aegisvault.app.core.security

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.aegisvault.app.core.crypto.VaultCryptoEngine

/**
 * Persists the *wrapped* vault key (never the key itself) in
 * EncryptedSharedPreferences, whose master key lives in the Android Keystore.
 *
 * Stored fields:
 *  - `salt_b64`         PBKDF2 salt for the PIN
 *  - `wrapped_key_b64`  AES-GCM vault key, encrypted with the PIN-derived key
 *  - `iterations`       PBKDF2 iteration count (allows future upgrades)
 */
class VaultKeyStore(context: Context) {

    private val prefs: SharedPreferences = runCatching {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .setUserAuthenticationRequired(false)
            .build()

        EncryptedSharedPreferences.create(
            context,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.getOrElse { error ->
        Log.e(TAG, "EncryptedSharedPreferences unavailable; refusing to fall back", error)
        throw IllegalStateException("Cannot initialise secure storage", error)
    }

    val isInitialised: Boolean
        get() = prefs.contains(KEY_WRAPPED) && prefs.contains(KEY_SALT)

    /** Result of a definitive vault-presence read (see [vaultPresence]). */
    enum class VaultPresence { PRESENT, ABSENT, UNKNOWN }

    /**
     * Definitive presence read for auth-state resolution. ABSENT means the
     * store was read successfully and holds no vault; UNKNOWN covers both
     * read failures and a half-written vault (wrapped key without its salt,
     * or vice versa), which must never be mistaken for a fresh install.
     */
    fun vaultPresence(): VaultPresence = try {
        val wrapped = prefs.contains(KEY_WRAPPED)
        val salt = prefs.contains(KEY_SALT)
        when {
            wrapped && salt -> VaultPresence.PRESENT
            !wrapped && !salt -> VaultPresence.ABSENT
            else -> VaultPresence.UNKNOWN
        }
    } catch (e: Exception) {
        Log.w(TAG, "vault presence read failed", e)
        VaultPresence.UNKNOWN
    }

    fun saveVault(pin: CharArray, vaultKey: ByteArray) {
        val salt = VaultCryptoEngine.newSalt()
        val wrapped = VaultCryptoEngine.wrapVaultKey(pin, salt, vaultKey)
        // commit(), not apply(): the wrapped key must survive process death
        // the moment setup completes. An async apply() lost to a kill in that
        // window made a just-created vault vanish on the next cold start.
        val saved = prefs.edit()
            .putString(KEY_SALT, encode(salt))
            .putString(KEY_WRAPPED, encode(wrapped))
            .putInt(KEY_ITERATIONS, VaultCryptoEngine.PBKDF2_ITERATIONS)
            .commit()
        check(saved) { "Secure storage refused the wrapped vault key" }
    }

    /** Re-wraps the existing vault key under a new PIN. */
    fun changePin(oldPin: CharArray, newPin: CharArray): Boolean {
        val vaultKey = unlock(oldPin) ?: return false
        return try {
            saveVault(newPin, vaultKey)
            true
        } finally {
            vaultKey.fill(0)
        }
    }

    /** Returns the raw vault key, or null when the PIN is wrong. */
    fun unlock(pin: CharArray): ByteArray? {
        val salt = prefs.getString(KEY_SALT, null)?.let(::decode) ?: return null
        val wrapped = prefs.getString(KEY_WRAPPED, null)?.let(::decode) ?: return null
        return runCatching { VaultCryptoEngine.unwrapVaultKey(pin, salt, wrapped) }
            .onFailure { Log.w(TAG, "PIN rejected") }
            .getOrNull()
    }

    /**
     * Biometric unlock path: after a successful master-PIN unlock the vault key
     * is cached here so BiometricPrompt can gate a keyless session. The cached
     * copy is wiped by [clearBiometricKey] and on auto-lock.
     */
    fun cacheForBiometrics(vaultKey: ByteArray) {
        prefs.edit().putString(KEY_BIOMETRIC_CACHE, encode(vaultKey)).apply()
    }

    fun biometricCachedKey(): ByteArray? =
        prefs.getString(KEY_BIOMETRIC_CACHE, null)?.let(::decode)

    fun clearBiometricKey() {
        prefs.edit().remove(KEY_BIOMETRIC_CACHE).apply()
    }

    fun hasBiometricCache(): Boolean = prefs.contains(KEY_BIOMETRIC_CACHE)

    /**
     * Fingerprint (`MasterKeyBackup.keyId`) of the master key whose remote
     * backup was last uploaded successfully, or null when this install has
     * never confirmed one. Non-secret; used to make the first-unlock-after-
     * update migration idempotent. Cleared by [wipe] with everything else.
     */
    fun backedUpKeyId(): String? = prefs.getString(KEY_KEY_BACKUP_ID, null)

    fun markKeyBackedUp(keyId: String) {
        prefs.edit().putString(KEY_KEY_BACKUP_ID, keyId).apply()
    }

    /** Destroys the vault (wipes wrapped key + salt). Files become unreadable. */
    fun wipe() {
        runCatching { prefs.edit().clear().commit() }
            .onFailure { Log.w(TAG, "vault wipe not persisted synchronously", it) }
    }

    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun decode(value: String): ByteArray = Base64.decode(value, Base64.NO_WRAP)

    private companion object {
        const val TAG = "VaultKeyStore"
        const val PREFS_NAME = "aegisvault_secure_prefs"
        const val KEY_SALT = "salt_b64"
        const val KEY_WRAPPED = "wrapped_key_b64"
        const val KEY_ITERATIONS = "iterations"
        const val KEY_BIOMETRIC_CACHE = "biometric_key_b64"
        const val KEY_KEY_BACKUP_ID = "key_backup_key_id"
    }
}
