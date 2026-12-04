package com.aegisvault.app.core.network

import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import java.io.File

/**
 * OkHttp request body that encrypts a file *while* it is being written to the
 * socket.
 *
 * Two reasons this beats `encrypt-to-file-then-upload`:
 *  - the ciphertext never exists on disk (a stolen device cannot find it)
 *  - peak disk usage is one plaintext file instead of two
 *
 * AES-CTR is a stream cipher, so the ciphertext length always equals the
 * plaintext length: `contentLength()` can be answered exactly, which keeps
 * multipart uploads and Render's size limits predictable.
 */
class EncryptingRequestBody(
    private val file: File,
    private val aesKey: ByteArray,
    private val iv: ByteArray,
    private val contentType: MediaType = OCTET_STREAM,
    private val onProgress: ((bytesWritten: Long) -> Unit)? = null,
) : RequestBody() {

    override fun contentType(): MediaType = contentType

    override fun contentLength(): Long = file.length()

    override fun isOneShot(): Boolean = true

    override fun writeTo(sink: BufferedSink) {
        val cipher = javax.crypto.Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(aesKey, "AES"),
            javax.crypto.spec.IvParameterSpec(iv),
        )

        val buffer = ByteArray(BUFFER_SIZE)
        var total = 0L
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                val encrypted = cipher.update(buffer, 0, read) ?: continue
                if (encrypted.isEmpty()) continue
                sink.write(encrypted)
                total += read
                onProgress?.invoke(total)
            }
            val tail = cipher.doFinal() ?: ByteArray(0)
            if (tail.isNotEmpty()) sink.write(tail)
            sink.flush()
        }
        onProgress?.invoke(total)
    }

    companion object {
        private const val BUFFER_SIZE = 64 * 1024
        private val OCTET_STREAM: MediaType = "application/octet-stream".toMediaType()
    }
}
