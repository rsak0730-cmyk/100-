package com.aegisvault.app.core.network

import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink

/**
 * Simple in-memory body used for encrypted thumbnails, `size_bytes`,
 * `iv_hex` and similar small multipart text parts.
 */
class ByteArrayRequestBody(
    private val bytes: ByteArray,
    private val contentType: MediaType = TEXT_PLAIN,
) : RequestBody() {

    override fun contentType(): MediaType = contentType

    override fun contentLength(): Long = bytes.size.toLong()

    override fun writeTo(sink: BufferedSink) {
        sink.write(bytes)
    }

    companion object {
        val TEXT_PLAIN: MediaType = "text/plain; charset=utf-8".toMediaType()
        val OCTET_STREAM: MediaType = "application/octet-stream".toMediaType()

        fun text(value: String): RequestBody = ByteArrayRequestBody(value.toByteArray(Charsets.UTF_8))
    }
}
