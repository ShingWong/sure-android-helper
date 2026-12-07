// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Loopback checks for the fail-closed parts of [TcpTlsPort]. No certificate is
 * trusted here; a plaintext peer must never be accepted as TLS.
 */
class TcpTlsPortTest {
    private fun withServer(block: (ServerSocket) -> Unit) {
        ServerSocket(0, 4, InetAddress.getLoopbackAddress()).use { server ->
            block(server)
        }
    }

    @Test
    fun cleartextWithoutAnExplicitUpgradeIsRejectedBeforeConnecting() {
        withServer { server ->
            val port = TcpTlsPort(TcpTlsConfig(), { _, _ -> true }, { _, _, _ -> })
            try {
                port.open("localhost", server.localPort, tls = false, startTls = false, serverName = null, timeoutMs = 1_000)
                fail("accepted a cleartext connection")
            } catch (error: BridgeException) {
                assertEquals(BridgeErrors.TCP_CONNECT, error.code)
            }
            assertTrue(server.isBound)
        }
    }

    @Test
    fun startTlsIsRejectedUnlessThePortIsAllowlisted() {
        withServer { server ->
            val port = TcpTlsPort(TcpTlsConfig(), { _, _ -> true }, { _, _, _ -> })
            try {
                port.open("localhost", server.localPort, tls = false, startTls = true, serverName = null, timeoutMs = 1_000)
                fail("accepted an unlisted STARTTLS port")
            } catch (error: BridgeException) {
                assertEquals(BridgeErrors.TCP_CONNECT, error.code)
            }
        }
    }

    @Test
    fun allowlistedStartTlsOpensAndWritesBeforeTheHandshake() {
        withServer { server ->
            val accepted = AtomicReference<java.net.Socket?>()
            val reader = thread(name = "loopback-accept") {
                accepted.set(server.accept())
            }
            val port = TcpTlsPort(
                TcpTlsConfig(startTlsPorts = setOf(server.localPort)),
                { _, _ -> true },
                { _, _, _ -> },
            )
            val result = port.open(
                "localhost",
                server.localPort,
                tls = false,
                startTls = true,
                serverName = null,
                timeoutMs = 2_000,
            )
            val handle = result["handle"] as String
            port.write(handle, byteArrayOf(1, 2, 3))
            reader.join(2_000)
            accepted.get()?.use { socket ->
                val buffer = ByteArray(3)
                var read = 0
                while (read < buffer.size) {
                    val count = socket.getInputStream().read(buffer, read, buffer.size - read)
                    if (count < 0) break
                    read += count
                }
                assertEquals(3, read)
            }
            assertEquals(true, port.close(handle))
        }
    }

    @Test
    fun implicitTlsToAPlaintextPeerFailsClosed() {
        withServer { server ->
            val reader = thread(name = "loopback-plain") {
                runCatching {
                    server.accept().use { socket ->
                        socket.getOutputStream().write("PLAINTEXT\n".toByteArray())
                        socket.getOutputStream().flush()
                    }
                }
            }
            val port = TcpTlsPort(TcpTlsConfig(), { _, _ -> true }, { _, _, _ -> })
            try {
                port.open("localhost", server.localPort, tls = true, startTls = false, serverName = "localhost", timeoutMs = 2_000)
                fail("accepted a plaintext peer as TLS")
            } catch (error: BridgeException) {
                assertTrue(
                    error.code == BridgeErrors.TLS_VERIFY || error.code == BridgeErrors.TCP_CONNECT,
                )
            }
            reader.join(2_000)
        }
    }
}
