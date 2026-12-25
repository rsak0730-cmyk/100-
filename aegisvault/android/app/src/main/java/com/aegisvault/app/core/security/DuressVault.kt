package com.aegisvault.app.core.security

import android.content.Context
import android.util.Log
import com.aegisvault.app.core.crypto.VaultCryptoEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * A second, isolated vault opened by a duress PIN.
 *
 * ## The threat this addresses
 *
 * Someone with physical control of the phone demands the PIN. Refusing gets you
 * hurt; giving the real one exposes everything. A duress PIN opens a *different*
 * vault that looks identical and contains plausible, harmless files, so the
 * demand can be satisfied without revealing that the real vault exists.
 *
 * ## Isolation, concretely
 *
 * The decoy must not share **anything** with the real vault, or the illusion
 * fails at the first inspection:
 *
 *  - separate prefs file, so the real wrapped key is never touched
 *  - separate encryption keys, so a decoy item can never decrypt a real one
 *  - a read path that never exposes the real library (see below)
 *  - separate API credentials, so the decoy can point at a different channel (or
 *    at nothing at all)
 *
 * This class owns the first two. The third is `VaultRepository.bindDecoy`: the
 * decoy's metadata key decrypts none of the real rows, so the repository is told
 * to present an empty library rather than the undecryptable ciphertext, and to
 * skip sync while the decoy is open.
 *
 * There is deliberately **no second database**. An earlier design wrote a
 * fabricated decoy library to `noBackupFilesDir/decoy/`; it was removed because
 * nothing ever opened that file, so the decoy actually ran against the real
 * index. A decoy-only database would also mean a second schema, migration set
 * and DAO to keep in step, and a decoy that is empty by construction is just as
 * convincing as one seeded with fake rows — provided it is genuinely empty and
 * not a wall of mojibake.
 *
 * The fourth item matters for a realistic decoy — a decoy that shows "Connection
 * error" for every action is obviously a decoy — but pointing it at a second
 * Telegram channel is a deployment decision, so the decoy inherits the server
 * settings unless the user configures otherwise.
 *
 * ## What this does NOT do
 *
 * It cannot defeat forensic analysis. A decoy vault that shares an app sandbox is
 * discoverable by someone who knows to look for a second database file. The
 * defence is against a coercive *person*, not against a lab.
 */
class DuressVault(private val context: Context) {

    /** Whether a duress PIN has been configured. */
    fun isConfigured(): Boolean = prefs(context).contains(KEY_DURESS_WRAP)

    /**
     * Configures the duress PIN.
     *
     * The real PIN is required first. That is not decoration: without it, an
     * attacker who steals an unlocked phone could set their own duress PIN and
     * later walk the owner into the decoy.
     */
    suspend fun configure(
        realPin: CharArray,
        duressPin: CharArray,
        keyStore: VaultKeyStore,
    ): Result<Unit> = withContext(Dispatchers.Default) {
        // Prove the caller knows the real PIN before allowing a second one.
        val realKey = keyStore.unlock(realPin.copyOf())
            ?: return@withContext Result.failure(
                IllegalArgumentException("The current PIN is wrong"),
            )
        realKey.fill(0)

        val decoyKey = VaultCryptoEngine.newVaultKey()
        return@withContext try {
            writeWrapped(decoyKey, duressPin)
            Result.success(Unit)
        } catch (error: Exception) {
            Log.e(TAG, "could not configure the duress vault", error)
            Result.failure(error)
        } finally {
            decoyKey.fill(0)
        }
    }

    /**
     * Returns the decoy key when [pin] matches the duress PIN, else null.
     *
     * Called on the unlock path before the real check, because a user entering
     * the duress PIN must not open the real vault even transiently — and must not
     * generate a "wrong PIN" counter increment that would trigger the intruder
     * selfie.
     */
    fun unlock(pin: CharArray): ByteArray? {
        val wrapped = prefs(context).getString(KEY_DURESS_WRAP, null) ?: return null
        val salt = prefs(context).getString(KEY_DURESS_SALT, null) ?: return null
        val iv = prefs(context).getString(KEY_DURESS_IV, null) ?: return null

        return runCatching {
            val candidate = VaultCryptoEngine.deriveKeyFromPin(
                pin,
                VaultCryptoEngine.fromHex(salt),
            )
            // The stored blob is iv ‖ ciphertext ‖ tag, which is exactly what
            // aesGcmDecrypt expects, so the two hex halves are concatenated once.
            val blob = VaultCryptoEngine.fromHex(iv) + VaultCryptoEngine.fromHex(wrapped)
            VaultCryptoEngine.aesGcmDecrypt(candidate, blob, AAD).also { candidate.fill(0) }
        }.getOrNull()
    }

    /** Removes the duress vault. Its files are destroyed. */
    fun wipe() {
        prefs(context).edit().clear().apply()
        // Reserved in earlier builds for a fabricated decoy library; no file is
        // written there now, but a vault upgraded from such a build may still
        // have one on disk, so clear it.
        runCatching { File(context.noBackupFilesDir, "decoy").deleteRecursively() }
    }

    private fun writeWrapped(decoyKey: ByteArray, duressPin: CharArray) {
        val salt = VaultCryptoEngine.newSalt()
        val kek = VaultCryptoEngine.deriveKeyFromPin(duressPin, salt)
        try {
            // aesGcmEncrypt returns iv ‖ ciphertext ‖ tag.
            val sealed = VaultCryptoEngine.aesGcmEncrypt(kek, decoyKey, AAD)
            val iv = sealed.copyOfRange(0, 12)
            val body = sealed.copyOfRange(12, sealed.size)
            prefs(context).edit()
                .putString(KEY_DURESS_SALT, VaultCryptoEngine.toHex(salt))
                .putString(KEY_DURESS_IV, VaultCryptoEngine.toHex(iv))
                .putString(KEY_DURESS_WRAP, VaultCryptoEngine.toHex(body))
                .putBoolean(KEY_DECOY, true)
                .apply()
        } finally {
            kek.fill(0)
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private companion object {
        const val TAG = "DuressVault"
        const val PREFS = "aegisvault_duress"
        const val KEY_DURESS_WRAP = "duress_wrap"
        const val KEY_DURESS_SALT = "duress_salt"
        const val KEY_DURESS_IV = "duress_iv"
        const val KEY_DECOY = "decoy_enabled"

        /** Binds the wrapped key to its purpose so it cannot be replayed. */
        val AAD = "aegisvault:duress:v1".toByteArray()
    }
}
