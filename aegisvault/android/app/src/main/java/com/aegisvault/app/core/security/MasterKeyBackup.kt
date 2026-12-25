package com.aegisvault.app.core.security

import com.aegisvault.app.core.crypto.VaultCryptoEngine
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.time.Instant

/**
 * Versioned, encrypted backup of the vault master key.
 *
 * ## Why this exists
 *
 * The master (vault) key is stored on-device only as a PIN-wrapped blob in
 * EncryptedSharedPreferences, whose own master key lives in the Android
 * Keystore. Uninstalling the app destroys both. A reinstall therefore used to
 * mint a brand-new vault key, and every file already in Telegram — payload
 * CTR blobs and GCM-wrapped filenames alike — became permanently
 * undecryptable: present on the server, unreadable forever.
 *
 * This envelope is a *second* wrap of the SAME master key, designed to be
 * stored remotely (see the `/key-backup` bridge route, which keeps it as an
 * opaque blob in the primary Telegram channel, exactly like the index
 * backup). After a reinstall the user authenticates with their vault
 * password (or recovery key), the envelope is downloaded and unwrapped
 * locally, and the ORIGINAL key is restored into local storage. Existing
 * files need no migration and are never re-encrypted.
 *
 * ## Envelope (format v1)
 *
 * ```json
 * {
 *   "format": "aegisvault-key-backup",
 *   "version": 1,
 *   "key_id": "<first 16 hex of SHA-256(master key)>",
 *   "created_at": "2026-12-25T…Z",
 *   "kdf":  { "algo": "argon2id", "salt": "<b64>", "mem_kib": 65536, "iter": 3, "par": 1, "len": 32 },
 *   "pw":   { "nonce": "<b64>", "ct": "<b64>" },
 *   "rec":  { "nonce": "<b64>", "ct": "<b64>" }
 * }
 * ```
 *
 *  - `pw`  — master key wrapped with AES-256-GCM under a key derived from the
 *    vault password by **Argon2id** (fresh random salt per envelope).
 *  - `rec` — the same master key wrapped under a key derived from a
 *    high-entropy (256-bit) recovery key the user saves offline. Either wrap
 *    alone recovers the vault; `rec` may be absent, `pw` may be absent (a
 *    recovery-only envelope created from Settings before the next PIN unlock
 *    has added the password wrap).
 *  - `key_id` — a non-secret fingerprint of the wrapped key, so the client can
 *    tell which key an envelope belongs to (_PIN changes re-wrap the same key
 *    and keep the id; a wipe-and-recreate produces a different id, and stale
 *    envelopes are never silently applied to the wrong key lineage).
 *
 * Both wraps carry purpose-bound AAD (`aegisvault:keybackup:v1:pw` /
 * `:rec`), so ciphertext cannot be transplanted between wraps, into a file
 * payload, or into the index backup.
 *
 * ## Security notes
 *
 *  - Nothing secret is in the envelope: wraps are AES-GCM ciphertexts under
 *    keys the server cannot derive; KDF parameters and `key_id` are public by
 *    design. Passwords, recovery keys and master keys are never uploaded.
 *  - The password wrap's strength is bounded by password entropy. PINs in
 *    this app are short digits, so Argon2id's memory/time cost is the only
 *    brake on offline guessing against a stolen envelope — the recovery-key
 *    wrap (256-bit) has no such weakness, which is why users are shown one at
 *    setup. This is inherent to password-based recovery and is documented,
 *    not hidden.
 *  - The local Android-Keystore-wrapped copy stays the day-to-day unlock
 *    path (PBKDF2). Keystore protects against local extraction; this backup
 *    protects against *loss of the device storage itself*. Neither replaces
 *    the other.
 *
 * ## Backward compatibility
 *
 * Local storage, the payload/metadata encryption, and the on-server file
 * formats are unchanged. An install that has never uploaded an envelope
 * behaves exactly as before; the first PIN unlock after updating creates and
 * uploads one (migration), and PIN changes re-wrap `pw` in place.
 */
object MasterKeyBackup {

    const val FORMAT = "aegisvault-key-backup"
    const val VERSION = 1

    /** Argon2id cost parameters. Stored in the envelope; raise freely later. */
    data class Params(
        val memoryKiB: Int = 65_536,
        val iterations: Int = 3,
        val parallelism: Int = 1,
        val outputBytes: Int = 32,
        val saltBytes: Int = 16,
    )

    private val gson = Gson()

    private val pwAad = "aegisvault:keybackup:v1:pw".toByteArray(Charsets.UTF_8)
    private val recAad = "aegisvault:keybackup:v1:rec".toByteArray(Charsets.UTF_8)

    // ------------------------------------------------------------------ DTOs

    private data class KdfDto(
        @SerializedName("algo") val algo: String = "argon2id",
        @SerializedName("salt") val salt: String = "",
        @SerializedName("mem_kib") val memoryKiB: Int = 65_536,
        @SerializedName("iter") val iterations: Int = 3,
        @SerializedName("par") val parallelism: Int = 1,
        @SerializedName("len") val outputBytes: Int = 32,
    )

    private data class WrapDto(
        @SerializedName("nonce") val nonce: String = "",
        @SerializedName("ct") val ct: String = "",
    )

    private data class EnvelopeDto(
        @SerializedName("format") val format: String = FORMAT,
        @SerializedName("version") val version: Int = VERSION,
        @SerializedName("key_id") val keyId: String = "",
        @SerializedName("created_at") val createdAt: String = "",
        @SerializedName("kdf") val kdf: KdfDto? = null,
        @SerializedName("pw") val pw: WrapDto? = null,
        @SerializedName("rec") val rec: WrapDto? = null,
    )

    // ------------------------------------------------------------------ keys

    /** Non-secret fingerprint identifying which master key an envelope wraps. */
    fun keyId(vaultKey: ByteArray): String =
        VaultCryptoEngine.toHex(VaultCryptoEngine.sha256(vaultKey)).substring(0, 16)

    /** A fresh 256-bit recovery key and its display form (save it offline). */
    fun generateRecoveryKey(): Pair<ByteArray, String> {
        val raw = VaultCryptoEngine.newVaultKey()
        return raw to formatRecoveryKey(raw)
    }

    /**
     * Display form: space-grouped base64url so it survives being written down.
     * The separator must stay OUTSIDE the base64url alphabet ('-' is a data
     * character there); parseRecoveryKey strips spaces before decoding.
     */
    fun formatRecoveryKey(raw: ByteArray): String =
        VaultCryptoEngine.toBase64(raw).chunked(4).joinToString(" ")

    /**
     * Parses a user-entered recovery key (grouping/spaces optional).
     * Returns null for anything that is not a well-formed 32-byte key.
     */
    fun parseRecoveryKey(text: String): ByteArray? {
        val cleaned = text.replace(Regex("[^A-Za-z0-9+/=_-]"), "")
        if (cleaned.isEmpty()) return null
        return runCatching { VaultCryptoEngine.fromBase64(cleaned) }
            .getOrNull()
            ?.takeIf { it.size == 32 }
    }

    // ------------------------------------------------------------------ KDF

    /**
     * Argon2id(password, salt, params) → wrapping key.
     *
     * BouncyCastle's generator is used directly (no JCA provider registration),
     * so the same code runs on-device and in JVM unit tests. The password
     * byte copy is wiped after derivation; the caller's CharArray is wiped by
     * its owner.
     */
    fun derivePasswordKey(password: CharArray, salt: ByteArray, params: Params): ByteArray {
        val passwordBytes = String(password).toByteArray(Charsets.UTF_8)
        try {
            val generator = Argon2BytesGenerator()
            generator.init(
                Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                    .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                    .withIterations(params.iterations)
                    .withMemoryAsKB(params.memoryKiB)
                    .withParallelism(params.parallelism)
                    .build(),
            )
            val out = ByteArray(params.outputBytes)
            generator.generateBytes(passwordBytes, out)
            return out
        } finally {
            passwordBytes.fill(0)
        }
    }

    /** Recovery-key wrapping key: HKDF over the 256-bit recovery secret. */
    private fun recoveryKey(rawRecoveryKey: ByteArray): ByteArray =
        VaultCryptoEngine.hkdf(rawRecoveryKey, "aegisvault:keybackup:rec:v1")

    // ------------------------------------------------------------------ create

    /**
     * Builds a fresh envelope wrapping [vaultKey] under the given secrets.
     * At least one of [password] / [recoveryKey] is required.
     */
    fun createEnvelope(
        vaultKey: ByteArray,
        password: CharArray? = null,
        recoveryKey: ByteArray? = null,
        params: Params = Params(),
    ): String {
        require(password != null || recoveryKey != null) { "A backup needs a password and/or recovery wrap" }
        val kdf = if (password != null) {
            val salt = ByteArray(params.saltBytes).also { java.security.SecureRandom().nextBytes(it) }
            KdfDto(
                salt = VaultCryptoEngine.toBase64(salt),
                memoryKiB = params.memoryKiB,
                iterations = params.iterations,
                parallelism = params.parallelism,
                outputBytes = params.outputBytes,
            )
        } else {
            null
        }

        val envelope = EnvelopeDto(
            keyId = keyId(vaultKey),
            createdAt = Instant.now().toString(),
            kdf = kdf,
            pw = password?.let { wrapPassword(vaultKey, it, kdf!!, params) },
            rec = recoveryKey?.let { wrap(vaultKey, recoveryKey(it), recAad) },
        )
        return gson.toJson(envelope)
    }

    /**
     * Returns a new envelope for the SAME master key with the password wrap
     * replaced (PIN change) and any recovery wrap preserved byte-for-byte.
     * Throws AEADBadTagException if [oldPassword] does not unwrap it.
     */
    fun rewrapPassword(
        envelopeJson: String,
        oldPassword: CharArray,
        newPassword: CharArray,
        params: Params = Params(),
    ): String {
        val vaultKey = unwrapWithPassword(envelopeJson, oldPassword)
        try {
            val existing = parse(envelopeJson)
            val salt = ByteArray(params.saltBytes).also { java.security.SecureRandom().nextBytes(it) }
            val kdf = KdfDto(
                salt = VaultCryptoEngine.toBase64(salt),
                memoryKiB = params.memoryKiB,
                iterations = params.iterations,
                parallelism = params.parallelism,
                outputBytes = params.outputBytes,
            )
            val fresh = EnvelopeDto(
                keyId = existing.keyId,
                createdAt = Instant.now().toString(),
                kdf = kdf,
                pw = wrapPassword(vaultKey, newPassword, kdf, params),
                rec = existing.rec,
            )
            return gson.toJson(fresh)
        } finally {
            vaultKey.fill(0)
        }
    }

    /**
     * Returns [envelopeJson] (or a fresh envelope when null) with its recovery
     * wrap replaced by one under [recoveryKey]. The password wrap, if any, is
     * preserved unchanged — this is the Settings "new recovery key" path,
     * which has no access to the PIN.
     */
    fun withRecoveryWrap(envelopeJson: String?, vaultKey: ByteArray, recoveryKey: ByteArray): String {
        val rec = wrap(vaultKey, recoveryKey(recoveryKey), recAad)
        val fresh = if (envelopeJson == null) {
            EnvelopeDto(keyId = keyId(vaultKey), createdAt = Instant.now().toString(), rec = rec)
        } else {
            parse(envelopeJson).copy(rec = rec, createdAt = Instant.now().toString())
        }
        return gson.toJson(fresh)
    }

    /**
     * Returns [envelopeJson] (or a fresh envelope when null) with a password
     * wrap for [vaultKey] added/replaced, preserving any recovery wrap. This
     * is the first-unlock-after-update migration: a recovery-only envelope
     * created from Settings gains its password wrap without losing the
     * recovery path.
     */
    fun withPasswordWrap(
        envelopeJson: String?,
        vaultKey: ByteArray,
        password: CharArray,
        params: Params = Params(),
    ): String {
        val salt = ByteArray(params.saltBytes).also { java.security.SecureRandom().nextBytes(it) }
        val kdf = KdfDto(
            salt = VaultCryptoEngine.toBase64(salt),
            memoryKiB = params.memoryKiB,
            iterations = params.iterations,
            parallelism = params.parallelism,
            outputBytes = params.outputBytes,
        )
        val pw = wrapPassword(vaultKey, password, kdf, params)
        val fresh = if (envelopeJson == null) {
            EnvelopeDto(keyId = keyId(vaultKey), createdAt = Instant.now().toString(), kdf = kdf, pw = pw)
        } else {
            parse(envelopeJson).copy(kdf = kdf, pw = pw, createdAt = Instant.now().toString())
        }
        return gson.toJson(fresh)
    }

    // ------------------------------------------------------------------ unwrap

    /**
     * Unwraps the master key with the vault password.
     *
     * @throws AEADBadTagException wrong password or corrupted ciphertext
     * @throws IllegalArgumentException malformed/unsupported envelope
     * @throws IllegalStateException envelope has no password wrap
     */
    fun unwrapWithPassword(envelopeJson: String, password: CharArray): ByteArray {
        val envelope = parse(envelopeJson)
        val wrap = envelope.pw ?: throw IllegalStateException("This backup has no password wrap")
        val kdf = envelope.kdf ?: throw IllegalArgumentException("Password wrap without KDF parameters")
        val params = Params(
            memoryKiB = kdf.memoryKiB,
            iterations = kdf.iterations,
            parallelism = kdf.parallelism,
            outputBytes = kdf.outputBytes,
        )
        val kek = derivePasswordKey(password, VaultCryptoEngine.fromBase64(kdf.salt), params)
        return try {
            unwrap(wrap, kek, pwAad)
        } finally {
            kek.fill(0)
        }
    }

    /**
     * Unwraps the master key with the recovery key.
     * @see unwrapWithPassword for the exception contract.
     */
    fun unwrapWithRecovery(envelopeJson: String, recoveryKey: ByteArray): ByteArray {
        val envelope = parse(envelopeJson)
        val wrap = envelope.rec ?: throw IllegalStateException("This backup has no recovery wrap")
        val kek = recoveryKey(recoveryKey)
        return try {
            unwrap(wrap, kek, recAad)
        } finally {
            kek.fill(0)
        }
    }

    /** The `key_id` an envelope belongs to, or null when it is not one. */
    fun parseKeyId(envelopeJson: String): String? =
        runCatching { parse(envelopeJson).keyId.takeIf { it.isNotBlank() } }.getOrNull()

    /** True when the envelope carries a password wrap. */
    fun hasPasswordWrap(envelopeJson: String): Boolean =
        runCatching { parse(envelopeJson).pw != null }.getOrDefault(false)

    // ------------------------------------------------------------------ internals

    private fun parse(envelopeJson: String): EnvelopeDto {
        val dto = runCatching { gson.fromJson(envelopeJson, EnvelopeDto::class.java) }
            .getOrElse { throw IllegalArgumentException("Not a master-key backup envelope", it) }
            ?: throw IllegalArgumentException("Not a master-key backup envelope")
        require(dto.format == FORMAT) { "Not a master-key backup envelope" }
        require(dto.version == VERSION) { "Unsupported key backup version ${dto.version}" }
        return dto
    }

    private fun wrapPassword(vaultKey: ByteArray, password: CharArray, kdf: KdfDto, params: Params): WrapDto {
        val kek = derivePasswordKey(password, VaultCryptoEngine.fromBase64(kdf.salt), params.copy(
            memoryKiB = kdf.memoryKiB,
            iterations = kdf.iterations,
            parallelism = kdf.parallelism,
            outputBytes = kdf.outputBytes,
        ))
        return try {
            wrap(vaultKey, kek, pwAad)
        } finally {
            kek.fill(0)
        }
    }

    private fun wrap(vaultKey: ByteArray, kek: ByteArray, aad: ByteArray): WrapDto {
        val nonce = VaultCryptoEngine.newGcmIv()
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(kek, "AES"),
            javax.crypto.spec.GCMParameterSpec(VaultCryptoEngine.GCM_TAG_BITS, nonce),
        )
        cipher.updateAAD(aad)
        val ct = cipher.doFinal(vaultKey)
        return WrapDto(
            nonce = VaultCryptoEngine.toBase64(nonce),
            ct = VaultCryptoEngine.toBase64(ct),
        )
    }

    private fun unwrap(dto: WrapDto, kek: ByteArray, aad: ByteArray): ByteArray {
        val nonce = VaultCryptoEngine.fromBase64(dto.nonce)
        val ct = VaultCryptoEngine.fromBase64(dto.ct)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            javax.crypto.Cipher.DECRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(kek, "AES"),
            javax.crypto.spec.GCMParameterSpec(VaultCryptoEngine.GCM_TAG_BITS, nonce),
        )
        cipher.updateAAD(aad)
        return cipher.doFinal(ct)
    }
}
