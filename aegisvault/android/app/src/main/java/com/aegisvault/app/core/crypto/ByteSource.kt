package com.aegisvault.app.core.crypto

import java.io.Closeable
import java.io.File

/**
 * Random-access byte source used by [AesCtrEngine].
 *
 * AES-CTR is seekable: the keystream block for byte N is
 * `AES(IV + N / 16)` XOR'd with the 16-byte counter block, so a decryptor can
 * start anywhere as long as the starting block offset is known. That is what
 * makes HTTP byte-range video streaming possible without downloading the whole
 * file.
 */
interface ByteSource : Closeable {
    val size: Long

    /** Reads up to [length] bytes at [position] into [buffer] at [offset]; returns -1 at EOF. */
    fun readAt(position: Long, buffer: ByteArray, offset: Int = 0, length: Int = buffer.size): Int

    /** Reads exactly [length] bytes at [position] or throws [java.io.EOFException]. */
    fun readFully(position: Long, length: Int): ByteArray {
        val out = ByteArray(length)
        var offset = 0
        while (offset < length) {
            // readAt() returns -1 when position is at/after EOF.
            if (position + offset >= size) {
                throw java.io.EOFException("Requested $length bytes at $position, EOF after $offset")
            }
            val n = readAt(position + offset, out, offset, length - offset)
            if (n <= 0) {
                throw java.io.EOFException("Requested $length bytes at $position, EOF after $offset")
            }
            offset += n
        }
        return out
    }

    companion object {
        fun of(bytes: ByteArray): ByteSource = ByteArraySource(bytes)
        fun of(file: File): ByteSource = FileByteSource(file)
    }
}

/** In-memory source: used for thumbnails and small decrypted previews. */
class ByteArraySource(private val bytes: ByteArray) : ByteSource {
    override val size: Long get() = bytes.size.toLong()

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position < 0 || position >= bytes.size) return -1
        val available = bytes.size - position.toInt()
        val count = minOf(available, length)
        System.arraycopy(bytes, position.toInt(), buffer, offset, count)
        return count
    }

    override fun close() = Unit
}

/** Random-access file source. Safe for concurrent reads within one thread. */
class FileByteSource(private val file: File) : ByteSource {
    private val raf = java.io.RandomAccessFile(file, "r")

    override val size: Long get() = raf.length()

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position < 0 || position >= size) return -1
        raf.seek(position)
        return raf.read(buffer, offset, length)
    }

    override fun close() {
        runCatching { raf.close() }
    }
}
