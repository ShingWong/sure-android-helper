// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CreditWindowTest {
    @Test
    fun acquireAndReleaseTrackTheWindow() {
        val window = CreditWindow(8)
        assertEquals(8, window.available)
        assertTrue(window.tryAcquire(4))
        assertEquals(4, window.available)
        assertTrue(window.tryAcquire(4))
        assertEquals(0, window.available)
        assertFalse(window.tryAcquire(1))
        window.release(4)
        assertEquals(4, window.available)
        assertTrue(window.tryAcquire(4))
    }

    @Test
    fun releaseNeverExceedsTheWindow() {
        val window = CreditWindow(8)
        window.release(100)
        assertEquals(8, window.available)
    }

    @Test
    fun chunksSplitOnMaxChunkAndRemainder() {
        val window = CreditWindow(256)
        assertEquals(listOf(64, 64, 10), window.chunks(138, 64))
        assertEquals(emptyList<Int>(), window.chunks(0, 64))
        assertEquals(listOf(1, 1, 1), window.chunks(3, 1))
    }
}
