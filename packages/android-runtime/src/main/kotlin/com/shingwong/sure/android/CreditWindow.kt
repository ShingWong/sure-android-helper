// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

/** Per-handle native-to-JS credit window used for outbound stream data. */
class CreditWindow(val windowBytes: Int) {
    init {
        require(windowBytes > 0) { "credit window must be positive" }
    }

    var available: Int = windowBytes
        private set

    fun tryAcquire(bytes: Int): Boolean {
        require(bytes >= 0) { "bytes must be non-negative" }
        if (bytes > available) return false
        available -= bytes
        return true
    }

    fun release(bytes: Int) {
        require(bytes >= 0) { "bytes must be non-negative" }
        available = minOf(windowBytes, available + bytes)
    }

    /** Split a buffer into chunks no larger than [maxChunkBytes]. */
    fun chunks(totalBytes: Int, maxChunkBytes: Int): List<Int> {
        require(totalBytes >= 0) { "totalBytes must be non-negative" }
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
}
