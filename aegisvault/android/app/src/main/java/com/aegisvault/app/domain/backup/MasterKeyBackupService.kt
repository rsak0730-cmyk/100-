package com.aegisvault.app.domain.backup

import com.aegisvault.app.core.crypto.VaultCryptoEngine
import com.aegisvault.app.core.network.ApiResult
import com.aegisvault.app.core.network.toApiResult
import com.aegisvault.app.core.security.MasterKeyBackup
import com.aegisvault.app.data.remote.VaultApi
import com.aegisvault.app.data.remote.dto.KeyBackupInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Moves the encrypted master-key envelope between this device and the bridge.
 *
 * The service is a dumb byte carrier, mirroring [IndexBackupService]: every
 * cryptographic decision (KDF parameters, wraps, AAD) lives in
 * [MasterKeyBackup], and the server only ever sees ciphertext plus public
 * metadata. This class owns upload/download, the digest cross-check against
 * the response header, and the three high-level operations the view models
 * need:
 *
 *  - [createAndUpload] — setup-time backup (password and/or recovery wrap)
 *  - [rewrapAndUpload] — PIN change: same master key, new password wrap
 *  - [replaceRecoveryAndUpload] — Settings: mint a fresh recovery key wrap,
 *    preserving any password wrap already on the server
 *
 * No operation here ever generates a replacement master key: restoration is
 * the caller's job with the unwrapped bytes, and failures are returned, not
 * papered over.
 */
class MasterKeyBackupService(
    private val api: VaultApi,
    private val bearer: () -> String,
) {

    /** Builds a fresh envelope for [vaultKey] and uploads it. */
    suspend fun createAndUpload(
        vaultKey: ByteArray,
        password: CharArray? = null,
        recoveryKey: ByteArray? = null,
        params: MasterKeyBackup.Params = MasterKeyBackup.Params(),
    ): ApiResult<KeyBackupInfo> = withContext(Dispatchers.Default) {
        // Envelope building runs Argon2id (CPU-bound); uploadEnvelope switches
        // to IO for the network call.
        val envelope = MasterKeyBackup.createEnvelope(vaultKey, password, recoveryKey, params)
        uploadEnvelope(envelope)
    }

    /**
     * Re-wraps the password wrap of the server's current envelope under
     * [newPassword] (the recovery wrap, if any, is preserved) and uploads the
     * result. Fails without uploading when [oldPassword] cannot unwrap it.
     */
    suspend fun rewrapAndUpload(
        envelopeJson: String,
        oldPassword: CharArray,
        newPassword: CharArray,
        params: MasterKeyBackup.Params = MasterKeyBackup.Params(),
    ): ApiResult<KeyBackupInfo> = withContext(Dispatchers.Default) {
        val rewrapped = runCatching {
            MasterKeyBackup.rewrapPassword(envelopeJson, oldPassword, newPassword, params)
        }.getOrElse { error ->
            return@withContext ApiResult.Failure(
                message = "Could not re-wrap the key backup with the new PIN.",
                cause = error,
            )
        }
        uploadEnvelope(rewrapped)
    }

    /**
     * Uploads an envelope whose recovery wrap is under [recoveryKey],
     * preserving the password wrap of [existingEnvelopeJson] when given.
     */
    suspend fun replaceRecoveryAndUpload(
        existingEnvelopeJson: String?,
        vaultKey: ByteArray,
        recoveryKey: ByteArray,
    ): ApiResult<KeyBackupInfo> = withContext(Dispatchers.IO) {
        val envelope = MasterKeyBackup.withRecoveryWrap(existingEnvelopeJson, vaultKey, recoveryKey)
        uploadEnvelope(envelope)
    }

    /** Uploads one already-built envelope. */
    suspend fun uploadEnvelope(envelopeJson: String): ApiResult<KeyBackupInfo> =
        withContext(Dispatchers.IO) {
            val bytes = envelopeJson.toByteArray(Charsets.UTF_8)
            val part = MultipartBody.Part.createFormData(
                "blob",
                "vault_key_backup.enc",
                bytes.toRequestBody("application/octet-stream".toMediaType()),
            )
            val response = api.uploadKeyBackup(bearer(), part)
            if (!response.isSuccessful) {
                return@withContext response.toApiResult { it.keyBackup ?: KeyBackupInfo() }
            }
            val info = response.body()?.keyBackup
            if (info == null) {
                return@withContext ApiResult.Failure(
                    "The server accepted the key backup but returned no details.",
                    response.code(),
                )
            }
            ApiResult.Success(info, response.code())
        }

    /** Metadata for the newest backup (404 → Failure with `NO_KEY_BACKUP`). */
    suspend fun latestInfo(): ApiResult<KeyBackupInfo> = withContext(Dispatchers.IO) {
        val response = api.latestKeyBackup(bearer())
        if (!response.isSuccessful) {
            return@withContext response.toApiResult { it.keyBackup ?: KeyBackupInfo() }
        }
        val info = response.body()?.keyBackup
        if (info == null) {
            return@withContext ApiResult.Failure("No key backup details from the server.", response.code())
        }
        ApiResult.Success(info, response.code())
    }

    /**
     * Downloads the newest envelope and verifies its digest against the
     * `X-Vault-Key-Backup-Sha256` header, so a truncated or swapped download
     * fails here with a clear message instead of as a decryption error later.
     */
    suspend fun fetchLatestEnvelope(): ApiResult<String> =
        downloadEnvelope(missingMessage = "No master-key backup is stored on the server yet.") {
            api.latestKeyBackupBlob(bearer())
        }

    /**
     * Downloads the previous-generation envelope (the one rotated out by the
     * newest upload) — the rollback target when the newest envelope won't
     * unwrap. 404s (as a Failure) when no previous generation is retained.
     */
    suspend fun fetchPreviousEnvelope(): ApiResult<String> =
        downloadEnvelope(missingMessage = "No previous master-key backup is retained yet.") {
            api.previousKeyBackupBlob(bearer())
        }

    private suspend fun downloadEnvelope(
        missingMessage: String,
        fetch: suspend () -> retrofit2.Response<okhttp3.ResponseBody>,
    ): ApiResult<String> = withContext(Dispatchers.IO) {
        val response = fetch()
        if (!response.isSuccessful) {
            return@withContext ApiResult.Failure(
                message = if (response.code() == 404) {
                    missingMessage
                } else {
                    "The server returned HTTP ${response.code()}."
                },
                status = response.code(),
            )
        }
        val bytes = response.body()?.bytes()
            ?: return@withContext ApiResult.Failure("The key backup download was empty.")
        val expected = response.headers()["X-Vault-Key-Backup-Sha256"]
        if (!expected.isNullOrBlank()) {
            val actual = VaultCryptoEngine.toHex(VaultCryptoEngine.sha256(bytes))
            if (!actual.equals(expected, ignoreCase = true)) {
                return@withContext ApiResult.Failure(
                    "The downloaded key backup was corrupted (digest mismatch).",
                )
            }
        }
        ApiResult.Success(String(bytes, Charsets.UTF_8))
    }

}

/** True when a failure means "the server has no key backup stored". */
fun ApiResult<*>.isNoBackup(): Boolean =
    this is ApiResult.Failure && (status == 404 || code == "NO_KEY_BACKUP")
