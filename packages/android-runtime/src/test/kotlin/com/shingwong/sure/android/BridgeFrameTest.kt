// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeFrameTest {
    private val payload = ByteArray(37) { (it * 7).toByte() }

    @Test
    fun roundTripsAFrameWithAndWithoutId() {
        val withId = BridgeFrame.encode(9L, "tcp", "handle-1", 4L, payload)
        val decoded = BridgeFrame.decode(withId, 1024)
        assertEquals(9L, decoded.id)
        assertEquals("tcp", decoded.port)
        assertEquals("handle-1", decoded.handle)
        assertEquals(4L, decoded.seq)
        assertArrayEquals(payload, decoded.payload)

        val withoutId = BridgeFrame.encode(null, "tcp", "handle-1", 0L, payload)
        val decodedWithout = BridgeFrame.decode(withoutId, 1024)
        assertNull(decodedWithout.id)
    }

    @Test
    fun rejectsWrongMagicAndTruncation() {
        val frame = BridgeFrame.encode(null, "tcp", "h", 0, payload)
        frame[0] = 0
        assertFrameError(BridgeErrors.BRIDGE_PROTOCOL) { BridgeFrame.decode(frame, 1024) }

        val truncated = BridgeFrame.encode(null, "tcp", "h", 0, payload).copyOf(4)
        assertFrameError(BridgeErrors.BRIDGE_PROTOCOL) { BridgeFrame.decode(truncated, 1024) }
    }

    @Test
    fun rejectsOversizedPayload() {
        val frame = BridgeFrame.encode(null, "tcp", "h", 0, ByteArray(65))
        assertFrameError(BridgeErrors.FRAME_TOO_LARGE) { BridgeFrame.decode(frame, 64) }
    }

    @Test
    fun rejectsInvalidHeaderLengthAndJson() {
        val frame = BridgeFrame.encode(null, "tcp", "h", 0, payload)
        frame[4] = 0x7f
        frame[5] = 0x7f.toByte()
        assertFrameError(BridgeErrors.BRIDGE_PROTOCOL) { BridgeFrame.decode(frame, 1024) }

        val content = "not json".toByteArray(Charsets.UTF_8)
        val malformed = ByteArray(BridgeFrame.PREFIX_BYTES + content.size + payload.size)
        malformed[0] = BridgeFrame.MAGIC_0
        malformed[1] = BridgeFrame.MAGIC_1
        malformed[2] = BridgeFrame.VERSION
        malformed[3] = BridgeFrame.TYPE_CHUNK
        malformed[4] = 0
        malformed[5] = content.size.toByte()
        content.copyInto(malformed, BridgeFrame.PREFIX_BYTES)
        assertFrameError(BridgeErrors.BRIDGE_PROTOCOL) { BridgeFrame.decode(malformed, 1024) }
    }

    @Test
    fun rejectsEmptyIdentifiers() {
        assertFrameError(BridgeErrors.BRIDGE_PROTOCOL) {
            BridgeFrame.encode(null, "", "h", 0, ByteArray(0))
        }
        assertFrameError(BridgeErrors.BRIDGE_PROTOCOL) {
            BridgeFrame.encode(null, "tcp", "", 0, ByteArray(0))
        }
    }

    @Test
    fun emptyPayloadIsValid() {
        val frame = BridgeFrame.encode(1, "tcp", "h", 0, ByteArray(0))
        assertTrue(frame.size > BridgeFrame.PREFIX_BYTES)
        assertArrayEquals(ByteArray(0), BridgeFrame.decode(frame, 1024).payload)
    }

    private fun assertFrameError(expectedCode: String, block: () -> Unit) {
        try {
            block()
        } catch (error: BridgeException) {
            assertEquals(expectedCode, error.code)
            return
        }
        throw AssertionError("expected $expectedCode")
    }
}
