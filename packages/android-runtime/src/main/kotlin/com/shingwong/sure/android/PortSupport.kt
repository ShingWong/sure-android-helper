// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * Pure helpers shared by the native ports. Nothing here touches the Android
 * framework, so every function is JVM-testable.
 */
object PortNames {
    const val MAX_LENGTH = 128
    private val PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")

    /** Rejects traversal, separators, whitespace, and over-long names. */
    fun requireRecordName(name: String, code: String): String {
        if (!PATTERN.matches(name)) {
            throw BridgeException(code, "name is invalid")
        }
        return name
    }

    /** Plugin names are used as the `plugin:<name>` namespace suffix. */
    private val PLUGIN_PATTERN = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")

    fun requirePluginName(name: String): String {
        if (!PLUGIN_PATTERN.matches(name)) {
            throw BridgeException(BridgeErrors.CAPABILITY_DISABLED, "plugin name is invalid")
        }
        return name
    }
}

/** Lower-case hexadecimal encoding for digests and fingerprints. */
object Hex {
    private const val DIGITS = "0123456789abcdef"

    fun encode(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val value = byte.toInt() and 0xff
            out.append(DIGITS[value ushr 4])
            out.append(DIGITS[value and 0x0f])
        }
        return out.toString()
    }

    /** Normalizes a hex digest: trims, lower-cases, and removes `:`/spaces. */
    fun normalize(value: String): String =
        value.trim().lowercase(Locale.ROOT).replace(":", "").replace(" ", "")

    fun isSha256(value: String): Boolean = normalize(value).matches(Regex("[0-9a-f]{64}"))
}

/** SHA-256 helpers. Verification reads in bounded chunks and never buffers a file. */
object Sha256 {
    fun digest(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    fun hex(bytes: ByteArray): String = Hex.encode(digest(bytes))

    fun ofStream(input: InputStream, maxBytes: Long): Pair<String, Long> {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw BridgeException(BridgeErrors.UPDATE_HASH, "download exceeds the byte cap")
            }
            digest.update(buffer, 0, read)
        }
        return Hex.encode(digest.digest()) to total
    }

    /** Constant-time comparison of two normalized hex digests. */
    fun equalsHex(left: String, right: String): Boolean {
        val a = Hex.normalize(left).toByteArray(Charsets.US_ASCII)
        val b = Hex.normalize(right).toByteArray(Charsets.US_ASCII)
        return MessageDigest.isEqual(a, b)
    }
}

/**
 * Reads from [prefix] first and then from [delegate]. Used to preserve bytes the
 * plaintext reader buffered before a stream was upgraded in place.
 */
class PrefixInputStream(
    prefix: ByteArray,
    private val delegate: InputStream,
) : InputStream() {
    private var index = 0
    private val prefix: ByteArray = prefix.copyOf()

    val bufferedBytes: Int
        get() = prefix.size - index

    override fun read(): Int {
        if (index < prefix.size) return prefix[index++].toInt() and 0xff
        return delegate.read()
    }

    override fun read(target: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (index < prefix.size) {
            val count = minOf(length, prefix.size - index)
            prefix.copyInto(target, destinationOffset = offset, startIndex = index, endIndex = index + count)
            index += count
            return count
        }
        return delegate.read(target, offset, length)
    }

    override fun available(): Int = (prefix.size - index) + delegate.available()

    override fun close() {
        delegate.close()
    }
}

/** Bounded write/read chunking used by streaming ports. */
object Chunking {
    fun split(totalBytes: Int, maxChunkBytes: Int): List<Int> {
        require(totalBytes >= 0) { "totalBytes must not be negative" }
        require(maxChunkBytes > 0) { "maxChunkBytes must be positive" }
        val sizes = ArrayList<Int>()
        var remaining = totalBytes
        while (remaining > 0) {
            val size = minOf(remaining, maxChunkBytes)
            sizes.add(size)
            remaining -= size
        }
        return sizes
    }

    /** Rejects a chunk that exceeds the negotiated frame cap. */
    fun requireFrame(payloadSize: Int, maxChunkBytes: Int, code: String) {
        if (payloadSize > maxChunkBytes) {
            throw BridgeException(code, "chunk exceeds the $maxChunkBytes byte cap")
        }
    }
}
