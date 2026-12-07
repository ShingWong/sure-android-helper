// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import java.io.ByteArrayInputStream
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLParameters
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class TcpTlsPolicyTest {
    @Test
    fun hostAndPortValidationFailsClosed() {
        assertEquals("example.com", TcpTlsPolicy.validateHost("example.com"))
        for (bad in listOf("", " ", "a b", "https://example.com", "user@example.com", "a..b")) {
            try {
                TcpTlsPolicy.validateHost(bad)
                fail("accepted $bad")
            } catch (_: BridgeException) {
                // expected
            }
        }
        TcpTlsPolicy.validatePort(993)
        for (bad in listOf(0, -1, 65_536)) {
            try {
                TcpTlsPolicy.validatePort(bad)
                fail("accepted port $bad")
            } catch (_: BridgeException) {
                // expected
            }
        }
    }

    @Test
    fun literalAddressesSkipSniButKeepEndpointIdentification() {
        val literal = SSLParameters()
        TcpTlsPolicy.applyVerification(literal, "::1")
        assertEquals("HTTPS", literal.endpointIdentificationAlgorithm)
        assertNull(literal.serverNames)

        val name = SSLParameters()
        TcpTlsPolicy.applyVerification(name, "example.com")
        assertEquals("HTTPS", name.endpointIdentificationAlgorithm)
        assertEquals("example.com", (name.serverNames.single() as SNIHostName).asciiName)
    }

    @Test
    fun prefixStreamReturnsBufferedBytesBeforeDelegate() {
        val prefix = byteArrayOf(1, 2, 3)
        val input = PrefixInputStream(prefix, ByteArrayInputStream(byteArrayOf(4, 5)))
        assertEquals(3, input.bufferedBytes)
        val out = ByteArray(8)
        var total = 0
        while (total < out.size) {
            val read = input.read(out, total, out.size - total)
            if (read < 0) break
            total += read
        }
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), out.copyOf(total))
        assertEquals(0, input.bufferedBytes)
        assertEquals(-1, input.read())
    }

    @Test
    fun chunkingEnforcesTheFrameCap() {
        assertEquals(listOf(3, 3, 1), Chunking.split(7, 3))
        Chunking.requireFrame(64 * 1024, 64 * 1024, BridgeErrors.FRAME_TOO_LARGE)
        try {
            Chunking.requireFrame(64 * 1024 + 1, 64 * 1024, BridgeErrors.FRAME_TOO_LARGE)
            fail("accepted oversized frame")
        } catch (error: BridgeException) {
            assertEquals(BridgeErrors.FRAME_TOO_LARGE, error.code)
        }
    }

    @Test
    fun startTlsPortsAreExplicitAndEmptyByDefault() {
        assertTrue(TcpTlsConfig().startTlsPorts.isEmpty())
        val configured = TcpTlsConfig(startTlsPorts = setOf(587, 143))
        assertTrue(587 in configured.startTlsPorts)
        assertFalse(993 in configured.startTlsPorts)
    }

    @Test
    fun configRejectsACreditWindowSmallerThanAChunk() {
        try {
            TcpTlsConfig(maxChunkBytes = 64 * 1024, creditWindowBytes = 1024)
            fail("accepted an undersized credit window")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
