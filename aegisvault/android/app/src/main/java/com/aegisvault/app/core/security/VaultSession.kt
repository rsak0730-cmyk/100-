package com.aegisvault.app.core.security

import com.aegisvault.app.core.crypto.MetadataCodec
import com.aegisvault.app.core.crypto.VaultCryptoEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.jvm.Volatile

/**
 * In-memory session state: the vault key lives here only while unlocked.
 *
 * Keys are split by purpose (HKDF) so a bug in the viewer path cannot decrypt
 * filenames:
 *  - `aesKey`  payload encryption (AES-256-CTR)
 *  - `metaKey` filename/tag encryption (AES-256-GCM)
 *  - `macKey`  integrity tags
 */
class VaultSession {

    enum class State { UNINITIALISED, LOCKED, UNLOCKING, UNLOCKED }

    data class Keys(
        val aesKey: ByteArray,
        val metaKey: ByteArray,
        val macKey: ByteArray,
        val vaultKey: ByteArray,
    ) {
        fun wipe() {
            aesKey.fill(0)
            metaKey.fill(0)
            macKey.fill(0)
            vaultKey.fill(0)
        }
    }

    private val _state = MutableStateFlow(State.LOCKED)
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    private var keys: Keys? = null

    val isUnlocked: Boolean get() = keys != null && _state.value == State.UNLOCKED

    fun keysOrNull(): Keys? = keys

    fun requireKeys(): Keys = keys ?: error("Vault is locked")

    fun metadataCodec(): MetadataCodec? = keys?.let { MetadataCodec(it.metaKey) }

    fun unlock(vaultKey: ByteArray) {
        wipe()
        val derived = Keys(
            aesKey = VaultCryptoEngine.aesKey(vaultKey),
            metaKey = VaultCryptoEngine.hkdf(vaultKey, "aegisvault:meta:v1"),
            macKey = VaultCryptoEngine.macKey(vaultKey),
            vaultKey = vaultKey.copyOf(),
        )
        keys = derived
        _state.value = State.UNLOCKED
    }

    fun markUnlocking() {
        _state.value = State.UNLOCKING
    }

    fun lock() {
        wipe()
        _state.value = State.LOCKED
    }

    private fun wipe() {
        keys?.wipe()
        keys = null
    }
}
