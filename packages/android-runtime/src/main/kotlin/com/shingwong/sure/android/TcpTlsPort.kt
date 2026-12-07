// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.GeneralSecurityException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import kotlin.concurrent.withLock

/** Immutable limits for one TCP/TLS port instance. */
data class TcpTlsConfig(
    val maxChunkBytes: Int = 64 * 1024,
    val creditWindowBytes: Int = 256 * 1024,
    val connectTimeoutMs: Int = 15_000,
    val handshakeTimeoutMs: Int = 15_000,
    val readTimeoutMs: Int = 30_000,
    val maxHandles: Int = 32,
    /**
     * Ports on which a caller may request the explicit STARTTLS upgrade. It is
     * empty by default: a generic runtime never guesses a product's ports.
     */
    val startTlsPorts: Set<Int> = emptySet(),
) {
    init {
        require(maxChunkBytes in 1..(1024 * 1024)) { "maxChunkBytes is out of range" }
        require(creditWindowBytes >= maxChunkBytes) { "creditWindowBytes must fit one chunk" }
        require(connectTimeoutMs in 1..120_000) { "connectTimeoutMs is out of range" }
        require(handshakeTimeoutMs in 1..120_000) { "handshakeTimeoutMs is out of range" }
        require(readTimeoutMs in 1..300_000) { "readTimeoutMs is out of range" }
        require(maxHandles in 1..256) { "maxHandles is out of range" }
        require(startTlsPorts.all { it in 1..65535 }) { "startTlsPorts contains an invalid port" }
    }
}

/**
 * Pure TLS and host policy. The Android calls stay in [TcpTlsPort]; everything
 * here can be exercised by a JVM test.
 */
object TcpTlsPolicy {
    fun validateHost(host: String): String {
        if (host.isEmpty() || host.length > 253) {
            throw BridgeException(BridgeErrors.TCP_CONNECT, "host is invalid")
        }
        for (char in host) {
            if (char.isWhitespace() || char in "/\\@#?") {
                throw BridgeException(BridgeErrors.TCP_CONNECT, "host is invalid")
            }
        }
        if (host == "." || host.contains("..")) {
            throw BridgeException(BridgeErrors.TCP_CONNECT, "host is invalid")
        }
        return host
    }

    fun validatePort(port: Int) {
        if (port !in 1..65535) {
            throw BridgeException(BridgeErrors.TCP_CONNECT, "port must be between 1 and 65535")
        }
    }

    fun validateServerName(serverName: String): String {
        if (serverName.isEmpty() || serverName.length > 253) {
            throw BridgeException(BridgeErrors.TLS_VERIFY, "server name is invalid")
        }
        if (serverName.any { it.isWhitespace() || it in "/\\@#?[]" }) {
            throw BridgeException(BridgeErrors.TLS_VERIFY, "server name is invalid")
        }
        return serverName
    }

    /** A conservative literal check; SNI must be omitted for literal addresses. */
    fun isIpLiteral(host: String): Boolean {
        if (host.contains(':')) return true
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.all(Char::isDigit) && part.toIntOrNull()?.let { it in 0..255 } == true
        }
    }

    /**
     * Applies HTTPS endpoint identification and, for DNS names, SNI. Never
     * returns parameters that disable verification.
     */
    fun applyVerification(parameters: SSLParameters, serverName: String): SSLParameters {
        parameters.endpointIdentificationAlgorithm = "HTTPS"
        if (!isIpLiteral(serverName)) {
            try {
                parameters.serverNames = listOf(SNIHostName(serverName))
            } catch (error: IllegalArgumentException) {
                throw BridgeException(BridgeErrors.TLS_VERIFY, "server name is not a valid SNI name", error)
            }
        } else {
            parameters.serverNames = null
        }
        return parameters
    }
}

/**
 * TLS-only stream port.
 *
 * A plaintext socket is opened only when the caller explicitly requests the
 * STARTTLS upgrade on a port allowed by [TcpTlsConfig.startTlsPorts]. There is
 * no cleartext fallback, no trust-all manager, and no hostname-verification
 * bypass. Reads are chunked at [TcpTlsConfig.maxChunkBytes] and paused when the
 * page's outbound credit is exhausted.
 */
class TcpTlsPort(
    private val config: TcpTlsConfig = TcpTlsConfig(),
    private val onData: (handle: String, data: ByteArray) -> Boolean,
    private val onClose: (handle: String, code: String?, message: String?) -> Unit,
) {
    private val handles = ConcurrentHashMap<String, Handle>()
    private val nextId = AtomicInteger(1)

    fun open(
        host: String,
        port: Int,
        tls: Boolean,
        startTls: Boolean,
        serverName: String?,
        timeoutMs: Int?,
        autoStartReader: Boolean = true,
    ): Map<String, Any?> {
        TcpTlsPolicy.validateHost(host)
        TcpTlsPolicy.validatePort(port)
        if (tls && startTls) {
            throw BridgeException(BridgeErrors.TCP_CONNECT, "choose implicit TLS or STARTTLS, not both")
        }
        if (!tls && !startTls) {
            throw BridgeException(BridgeErrors.TCP_CONNECT, "cleartext connections are not allowed")
        }
        if (startTls && port !in config.startTlsPorts) {
            throw BridgeException(BridgeErrors.TCP_CONNECT, "STARTTLS is not allowed on this port")
        }
        if (handles.size >= config.maxHandles) {
            throw BridgeException(BridgeErrors.TCP_CONNECT, "too many open streams")
        }
        val name = serverName ?: host
        TcpTlsPolicy.validateServerName(name)
        val connectTimeout = timeoutMs?.coerceIn(1, 120_000) ?: config.connectTimeoutMs
        val server = InetSocketAddress(host, port)
        val raw = Socket()
        val handle = Handle(id = "tcp-${nextId.getAndIncrement()}", host = host, port = port, serverName = name)
        try {
            raw.connect(server, connectTimeout)
            raw.tcpNoDelay = true
            raw.soTimeout = if (tls) config.handshakeTimeoutMs else config.readTimeoutMs
            if (tls) {
                val ssl = upgradeSocket(raw, name, port)
                handle.socket = ssl
                handle.input = ssl.inputStream
                handle.output = ssl.outputStream
                handle.tls = true
                ssl.soTimeout = config.readTimeoutMs
            } else {
                handle.socket = raw
                handle.input = raw.getInputStream()
                handle.output = raw.getOutputStream()
                handle.tls = false
            }
            handles[handle.id] = handle
            if (autoStartReader) begin(handle.id)
            return BridgeJson.obj(
                "handle" to handle.id,
                "tls" to handle.tls,
                "creditWindowBytes" to config.creditWindowBytes,
                "maxChunkBytes" to config.maxChunkBytes,
            )
        } catch (error: BridgeException) {
            runCatching { raw.close() }
            throw error
        } catch (error: SSLHandshakeException) {
            runCatching { raw.close() }
            throw BridgeException(BridgeErrors.TLS_VERIFY, "TLS certificate or hostname verification failed", error)
        } catch (error: SSLException) {
            runCatching { raw.close() }
            throw BridgeException(BridgeErrors.TLS_VERIFY, "TLS handshake failed", error)
        } catch (error: SocketTimeoutException) {
            runCatching { raw.close() }
            throw BridgeException(BridgeErrors.TCP_CONNECT, "connection timed out", error)
        } catch (error: IOException) {
            runCatching { raw.close() }
            throw BridgeException(BridgeErrors.TCP_CONNECT, "connection failed", error)
        } catch (error: GeneralSecurityException) {
            runCatching { raw.close() }
            throw BridgeException(BridgeErrors.TLS_VERIFY, "TLS is unavailable", error)
        }
    }

    fun startTls(handleId: String, serverName: String?, timeoutMs: Int?): Map<String, Any?> {
        val handle = requireHandle(handleId)
        if (handle.tls) {
            throw BridgeException(BridgeErrors.TCP_CONNECT, "stream is already encrypted")
        }
        if (handle.port !in config.startTlsPorts) {
            throw BridgeException(BridgeErrors.TCP_CONNECT, "STARTTLS is not allowed on this port")
        }
        val name = serverName ?: handle.serverName
        TcpTlsPolicy.validateServerName(name)
        val timeout = timeoutMs?.coerceIn(1, 120_000) ?: config.handshakeTimeoutMs
        handle.stateLock.withLock {
            handle.upgrading = true
            val deadline = System.nanoTime() + timeout * 1_000_000L
            while (handle.readerReading && !handle.closed) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) break
                handle.stateChanged.awaitNanos(remaining)
            }
            if (handle.readerReading) {
                handle.upgrading = false
                handle.stateChanged.signalAll()
                throw BridgeException(BridgeErrors.TCP_CONNECT, "stream reader did not pause for the upgrade")
            }
        }
        try {
            val rawSocket = handle.socket
                ?: throw BridgeException(BridgeErrors.TCP_CLOSED, "stream is closed")
            val ssl = upgradeSocket(rawSocket, name, handle.port, timeout)
            val prefix = handle.stateLock.withLock { handle.pending.toByteArray() }
            handle.socket = ssl
            handle.input = PrefixInputStream(prefix, ssl.inputStream)
            handle.output = ssl.outputStream
            handle.serverName = name
            handle.tls = true
            ssl.soTimeout = config.readTimeoutMs
            handle.stateLock.withLock {
                handle.pending.reset()
                handle.upgrading = false
                handle.stateChanged.signalAll()
            }
            return BridgeJson.obj("tls" to true, "bufferedBytes" to prefix.size)
        } catch (error: BridgeException) {
            failUpgrade(handle)
            throw error
        } catch (error: SSLHandshakeException) {
            failUpgrade(handle)
            throw BridgeException(BridgeErrors.TLS_VERIFY, "TLS certificate or hostname verification failed", error)
        } catch (error: SSLException) {
            failUpgrade(handle)
            throw BridgeException(BridgeErrors.TLS_VERIFY, "TLS handshake failed", error)
        } catch (error: SocketTimeoutException) {
            failUpgrade(handle)
            throw BridgeException(BridgeErrors.TCP_CONNECT, "TLS handshake timed out", error)
        } catch (error: IOException) {
            failUpgrade(handle)
            throw BridgeException(BridgeErrors.TCP_CONNECT, "TLS upgrade failed", error)
        } catch (error: GeneralSecurityException) {
            failUpgrade(handle)
            throw BridgeException(BridgeErrors.TLS_VERIFY, "TLS is unavailable", error)
        }
    }

    fun write(handleId: String, payload: ByteArray) {
        val handle = requireHandle(handleId)
        Chunking.requireFrame(payload.size, config.maxChunkBytes, BridgeErrors.FRAME_TOO_LARGE)
        if (handle.closed) throw BridgeException(BridgeErrors.TCP_CLOSED, "stream is closed")
        synchronized(handle.writeLock) {
            try {
                handle.output.write(payload)
                handle.output.flush()
            } catch (error: IOException) {
                close(handle.id)
                throw BridgeException(BridgeErrors.TCP_CLOSED, "stream write failed", error)
            }
        }
    }

    /** Start the read loop after the caller has registered its data sink. */
    @Synchronized
    fun begin(handleId: String) {
        val handle = requireHandle(handleId)
        if (handle.readerExecutor != null) return
        startReader(handle)
    }

    fun credit(handleId: String, bytes: Int) {
        if (bytes <= 0) return
        val handle = handles[handleId] ?: return
        handle.creditLock.withLock {
            val updated = (handle.creditAvailable.get().toLong() + bytes)
                .coerceAtMost(config.creditWindowBytes.toLong())
                .toInt()
            handle.creditAvailable.set(updated)
            handle.creditChanged.signalAll()
        }
    }

    fun close(handleId: String): Boolean {
        val handle = handles.remove(handleId) ?: return false
        closeHandle(handle)
        return true
    }

    fun closeAll() {
        for (id in handles.keys.toList()) close(id)
    }

    fun openHandleCount(): Int = handles.size

    private fun startReader(handle: Handle) {
        val runnable = Runnable {
            val buffer = ByteArray(config.maxChunkBytes)
            var closeCode: String? = null
            var closeMessage: String? = null
            try {
                readerLoop@ while (!handle.closed) {
                    val canRead = handle.stateLock.withLock {
                        while (handle.upgrading && !handle.closed) handle.stateChanged.await()
                        if (handle.closed) {
                            false
                        } else {
                            handle.readerReading = true
                            true
                        }
                    }
                    if (!canRead) break@readerLoop
                    val allowed = awaitCreditForRead(handle)
                    if (allowed <= 0) break@readerLoop
                    val read = try {
                        handle.input.read(buffer, 0, allowed)
                    } catch (error: SocketTimeoutException) {
                        // A read timeout is not a close: the socket stays open and
                        // the next read may still succeed.
                        handle.stateLock.withLock {
                            handle.readerReading = false
                            handle.stateChanged.signalAll()
                        }
                        continue@readerLoop
                    } catch (error: SSLException) {
                        closeCode = BridgeErrors.TLS_VERIFY
                        closeMessage = "TLS stream failed"
                        -1
                    } catch (error: IOException) {
                        closeCode = BridgeErrors.TCP_CLOSED
                        closeMessage = "stream closed"
                        -1
                    }
                    val paused = handle.stateLock.withLock {
                        handle.readerReading = false
                        handle.stateChanged.signalAll()
                        if (handle.upgrading && read > 0) {
                            handle.pending.write(buffer, 0, read)
                            true
                        } else {
                            false
                        }
                    }
                    if (paused) {
                        spendCredit(handle, read)
                        continue@readerLoop
                    }
                    if (read < 0) break@readerLoop
                    if (read == 0) continue@readerLoop
                    spendCredit(handle, read)
                    val chunk = buffer.copyOf(read)
                    onData(handle.id, chunk)
                }
            } finally {
                if (!handle.closed) {
                    closeHandle(handle)
                    onClose(handle.id, closeCode ?: BridgeErrors.TCP_CLOSED, closeMessage ?: "stream closed")
                }
            }
        }
        val readerExecutor = Executors.newSingleThreadExecutor()
        handle.readerExecutor = readerExecutor
        readerExecutor.execute(runnable)
    }

    /**
     * Wait until the page has granted at least one byte of read credit and
     * return the maximum number of bytes this read may consume. Credit is
     * byte-based: a 64 KiB grant admits at most 64 KiB, not 64 KiB chunks.
     */
    private fun awaitCreditForRead(handle: Handle): Int {
        handle.creditLock.withLock {
            while (!handle.closed && handle.creditAvailable.get() <= 0) {
                handle.creditChanged.await()
            }
            if (handle.closed) return -1
            return minOf(config.maxChunkBytes, handle.creditAvailable.get())
        }
    }

    /** Spend the bytes actually read; unused credit stays available. */
    private fun spendCredit(handle: Handle, bytes: Int) {
        if (bytes <= 0) return
        handle.creditLock.withLock {
            handle.creditAvailable.addAndGet(-bytes)
            handle.creditChanged.signalAll()
        }
    }

    private fun closeHandle(handle: Handle) {
        if (handle.closed) return
        handle.closed = true
        handle.stateLock.withLock { handle.stateChanged.signalAll() }
        handle.creditLock.withLock { handle.creditChanged.signalAll() }
        runCatching { handle.socket?.close() }
        handle.readerExecutor?.shutdownNow()
    }

    private fun failUpgrade(handle: Handle) {
        handles.remove(handle.id)
        closeHandle(handle)
        onClose(handle.id, BridgeErrors.TLS_VERIFY, "TLS upgrade failed")
    }

    private fun requireHandle(handleId: String): Handle {
        if (handleId.isEmpty() || handleId.length > BridgeFrame.MAX_IDENTIFIER_LENGTH) {
            throw BridgeException(BridgeErrors.TCP_CLOSED, "stream handle is invalid")
        }
        return handles[handleId] ?: throw BridgeException(BridgeErrors.TCP_CLOSED, "stream is closed")
    }

    private fun upgradeSocket(socket: Socket, serverName: String, port: Int, timeoutMs: Int = config.handshakeTimeoutMs): SSLSocket {
        val factory = SSLContext.getDefault().socketFactory
        val ssl = factory.createSocket(socket, serverName, port, true) as SSLSocket
        val parameters: SSLParameters = TcpTlsPolicy.applyVerification(ssl.sslParameters, serverName)
        ssl.sslParameters = parameters
        ssl.soTimeout = timeoutMs
        ssl.startHandshake()
        return ssl
    }

    private object NullOutputStream : OutputStream() {
        override fun write(value: Int) {}
        override fun write(buffer: ByteArray, offset: Int, length: Int) {}
    }

    private class Handle(
        val id: String,
        val host: String,
        val port: Int,
        @Volatile var serverName: String,
    ) {
        @Volatile var socket: Socket? = null
        @Volatile var input: InputStream = java.io.ByteArrayInputStream(ByteArray(0))
        @Volatile var output: OutputStream = NullOutputStream
        @Volatile var tls: Boolean = false
        @Volatile var closed: Boolean = false
        @Volatile var readerExecutor: java.util.concurrent.ExecutorService? = null
        val writeLock = Any()
        val stateLock = ReentrantLock()
        val stateChanged = stateLock.newCondition()
        val creditLock = ReentrantLock()
        val creditChanged = creditLock.newCondition()
        val pending = ByteArrayOutputStream()
        val creditAvailable = AtomicInteger(0)
        var readerReading = false
        var upgrading = false
    }
}

/**
 * Bridge adapter for `tcp` (`open`, `startTls`, `chunk`/write, `credit`,
 * `close`). Connect and upgrade work is offloaded; incoming data always uses
 * the router's binary/base64 negotiation.
 */
class TcpTlsHandler(private val config: TcpTlsConfig = TcpTlsConfig()) : BridgeHandler, AsyncBridgeHandler {
    private val responders = ConcurrentHashMap<String, BridgeAsyncResponder>()
    // Connects and STARTTLS upgrades must not serialize with writes on other
    // sockets: one slow handshake would otherwise stall every open stream.
    private val connectExecutor = Executors.newFixedThreadPool(4)
    // One ordered writer per open handle. This preserves write order for a
    // stream without letting a slow socket block writes on other handles.
    private val writeExecutors = ConcurrentHashMap<String, java.util.concurrent.ExecutorService>()
    private val closed = AtomicBoolean(false)

    private val port = TcpTlsPort(
        config = config,
        onData = { handle, data ->
            val responder = responders[handle] ?: return@TcpTlsPort false
            responder.sendData(PORT, handle, data)
        },
        onClose = { handle, code, message ->
            val responder = responders.remove(handle)
            writeExecutors.remove(handle)?.shutdownNow()
            responder?.emit(
                PORT,
                "close",
                BridgeJson.obj(
                    "handle" to handle,
                    "code" to (code ?: BridgeErrors.TCP_CLOSED),
                    "message" to (message ?: "stream closed"),
                ),
            )
        },
    )

    override fun handleAsync(op: String, params: Map<String, Any?>, responder: BridgeAsyncResponder): Boolean {
        return when (op) {
            "open" -> {
                submit(connectExecutor, responder) {
                    val result = port.open(
                        host = requireString(params, "host"),
                        port = requireInt(params, "port"),
                        tls = BridgeJson.bool(params["tls"]) == true,
                        startTls = BridgeJson.bool(params["startTls"]) == true,
                        serverName = BridgeJson.string(params["serverName"]),
                        timeoutMs = BridgeJson.int(params["timeoutMs"]),
                        autoStartReader = false,
                    )
                    val handle = result["handle"] as String
                    responders[handle] = responder
                    writeExecutors[handle] = Executors.newSingleThreadExecutor()
                    // Answer the open request before the first data event so the
                    // page has already registered the handle and its credit.
                    responder.ok(result)
                    port.begin(handle)
                }
                true
            }
            "startTls" -> {
                submit(connectExecutor, responder) {
                    val handle = requireString(params, "handle")
                    val result = port.startTls(
                        handle,
                        BridgeJson.string(params["serverName"]),
                        BridgeJson.int(params["timeoutMs"]),
                    )
                    responder.ok(result)
                }
                true
            }
            else -> false
        }
    }

    override fun handle(op: String, params: Map<String, Any?>): Any? {
        return when (op) {
            "close" -> {
                val handle = requireString(params, "handle")
                responders.remove(handle)
                writeExecutors.remove(handle)?.shutdownNow()
                BridgeJson.obj("closed" to port.close(handle))
            }
            "credit" -> {
                // The router consumes the request itself and calls onCredit.
                BridgeJson.obj("credit" to BridgeJson.int(params["bytes"]))
            }
            else -> throw BridgeException(BridgeErrors.CAPABILITY_DISABLED, "unsupported tcp operation")
        }
    }

    override fun handleChunk(handle: String, seq: Long, payload: ByteArray): Any? {
        Chunking.requireFrame(payload.size, config.maxChunkBytes, BridgeErrors.FRAME_TOO_LARGE)
        val responder = responders[handle]
            ?: throw BridgeException(BridgeErrors.TCP_CLOSED, "stream is closed")
        if (closed.get()) throw BridgeException(BridgeErrors.BRIDGE_CLOSED, "port is closed")
        val executor = writeExecutors[handle]
            ?: throw BridgeException(BridgeErrors.TCP_CLOSED, "stream is closed")
        try {
            executor.execute {
                try {
                    port.write(handle, payload)
                } catch (error: BridgeException) {
                    responder.emit(
                        PORT,
                        "error",
                        BridgeJson.obj("code" to error.code, "message" to error.message),
                    )
                } catch (_: Throwable) {
                    responder.emit(
                        PORT,
                        "error",
                        BridgeJson.obj("code" to BridgeErrors.TCP_CLOSED, "message" to "stream write failed"),
                    )
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            throw BridgeException(BridgeErrors.BRIDGE_CLOSED, "port is closed")
        }
        return BridgeJson.obj("accepted" to payload.size)
    }

    override fun onCredit(handle: String, bytes: Int) {
        port.credit(handle, bytes)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        port.closeAll()
        responders.clear()
        for (executor in writeExecutors.values) executor.shutdownNow()
        writeExecutors.clear()
        connectExecutor.shutdownNow()
    }

    private fun submit(
        executor: java.util.concurrent.ExecutorService,
        responder: BridgeAsyncResponder,
        block: () -> Unit,
    ) {
        if (closed.get()) {
            responder.error(BridgeErrors.BRIDGE_CLOSED, "port is closed")
            return
        }
        try {
            executor.execute {
                try {
                    block()
                } catch (error: BridgeException) {
                    responder.error(error.code, error.message)
                } catch (_: Throwable) {
                    responder.error(BridgeErrors.UNEXPECTED, "internal error")
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            responder.error(BridgeErrors.BRIDGE_CLOSED, "port is closed")
        }
    }

    private fun requireString(params: Map<String, Any?>, key: String): String =
        BridgeJson.string(params[key]) ?: throw BridgeException(BridgeErrors.TCP_CONNECT, "$key is required")

    private fun requireInt(params: Map<String, Any?>, key: String): Int =
        BridgeJson.int(params[key]) ?: throw BridgeException(BridgeErrors.TCP_CONNECT, "$key is required")

    private companion object {
        const val PORT = "tcp"
    }
}
