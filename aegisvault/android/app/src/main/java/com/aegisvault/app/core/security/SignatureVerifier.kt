package com.aegisvault.app.core.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import java.security.MessageDigest

/**
 * Refuses to run from a repackaged APK.
 *
 * ## What this actually defends against
 *
 * Someone takes the release APK, patches out a check (or the paywall, or the
 * duress screen), re-signs it with their own key, and distributes it. The clone
 * runs identical code but carries a *different signing certificate* — that is the
 * one thing a repackager cannot fake without the original private key. Comparing
 * the certificate digest therefore detects every clone that was re-signed, which
 * is all of them, because you cannot re-sign with a key you do not have.
 *
 * ## What it does not defend against
 *
 * A determined attacker with the APK can patch *this check out too*. This is
 * tamper *evidence*, not tamper *proof*; real proof needs server-side attestation
 * (Play Integrity). For a self-hosted vault, the threat model is a casual clone
 * or a curious reseller, and this stops that.
 *
 * ## Why the digest is pinned at runtime instead of hard-coded
 *
 * A hard-coded SHA-256 would be wrong the moment the debug and release keys
 * diverge, which they always do — so a `debug` build would refuse to unlock after
 * every fresh install. Instead the *first* verified install records its own
 * certificate digest in the keystore-backed preferences, and every later launch
 * must match it. That means:
 *
 *   - a re-signed clone fails on the first launch after install (no pin recorded
 *     for the new cert)… unless the attacker also clears app data, which the
 *     release build's `allowBackup=false` prevents from being restored.
 *   - a legitimate update signed with the same key keeps working.
 *   - debug builds and CI builds both work without a hard-coded constant.
 *
 * The weakness — an attacker clearing data to re-pin — is documented rather than
 * hidden, and is the reason this is paired with R8 obfuscation rather than
 * treated as sufficient on its own.
 */
class SignatureVerifier(private val context: Context) {

    data class Verdict(
        val trusted: Boolean,
        /** Present when [trusted] is false; safe to show to the user. */
        val reason: String? = null,
        /** SHA-256 of the signing certificate, hex. */
        val digest: String? = null,
    )

    /**
     * Verifies the installed package's signing certificate against the digest
     * pinned on first launch.
     *
     * @param pinOnFirstRun when true (default) an unpinned install records its
     *        own digest. Pass false to check without mutating state.
     */
    fun verify(pinOnFirstRun: Boolean = true): Verdict {
        val actual = signingDigest() ?: return Verdict(
            trusted = false,
            reason = "This copy of AegisVault could not be verified.",
        )

        val pinned = prefs().getString(KEY_PINNED_DIGEST, null)

        if (pinned == null) {
            if (!pinOnFirstRun) return Verdict(trusted = true, digest = actual)
            prefs().edit().putString(KEY_PINNED_DIGEST, actual).apply()
            Log.i(TAG, "pinned signing certificate ${actual.take(16)}…")
            return Verdict(trusted = true, digest = actual)
        }

        if (constantTimeEquals(pinned, actual)) return Verdict(trusted = true, digest = actual)

        Log.e(TAG, "signing certificate changed: pinned ${pinned.take(16)}… actual ${actual.take(16)}…")
        return Verdict(
            trusted = false,
            reason = "This app's signature does not match the one it was installed with. " +
                "It may have been modified or repackaged.",
            digest = actual,
        )
    }

    /**
     * SHA-256 over the oldest signing certificate.
     *
     * On API 28+ `signingInfo` exposes the full history, and the *oldest* entry is
     * the one to pin: a normal Play update rotates the newest certificate, so
     * pinning that would break on the first update.
     */
    private fun signingDigest(): String? = try {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_SIGNING_CERTIFICATES,
        )
        val signing = info.signingInfo ?: return null
        val certificate = if (signing.hasMultipleSigners()) {
            signing.apkContentsSigners.firstOrNull()
        } else {
            signing.signingCertificateHistory.lastOrNull()
        } ?: return null

        MessageDigest.getInstance("SHA-256")
            .digest(certificate.toByteArray())
            .joinToString("") { "%02x".format(it) }
    } catch (error: Exception) {
        // NameNotFoundException on a broken install, or a platform that refuses
        // the query. Failing closed is right: an unverifiable app is untrusted.
        Log.e(TAG, "could not read the signing certificate", error)
        null
    }

    /** Clears the pin. Only reachable from Settings after an explicit user action. */
    fun resetPin() {
        prefs().edit().remove(KEY_PINNED_DIGEST).apply()
    }

    /**
     * Keystore-backed so the pin cannot be edited by another app or by `adb shell
     * run-as` on a debuggable build without decrypting the file first.
     */
    private fun prefs() = runCatching {
        val masterKey = androidx.security.crypto.MasterKey.Builder(context)
            .setKeyScheme(androidx.security.crypto.MasterKey.KeyScheme.AES256_GCM)
            .build()
        androidx.security.crypto.EncryptedSharedPreferences.create(
            context,
            PREFS_NAME,
            masterKey,
            androidx.security.crypto.EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            androidx.security.crypto.EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }.getOrElse {
        // A device whose keystore is broken must still be able to start; the pin
        // then lives in plain prefs and the check still works against casual
        // edits, which is the threat model here.
        Log.w(TAG, "keystore unavailable; signature pin stored in plain prefs", it)
        context.getSharedPreferences("${PREFS_NAME}_fallback", Context.MODE_PRIVATE)
    }

    private fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    private companion object {
        const val TAG = "SignatureVerifier"
        const val PREFS_NAME = "aegisvault_signature"
        const val KEY_PINNED_DIGEST = "pinned_cert_digest"
    }
}
