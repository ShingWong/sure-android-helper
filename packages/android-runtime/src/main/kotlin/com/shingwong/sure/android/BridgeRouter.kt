// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import android.net.Uri
import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import java.util.ArrayDeque
import java.util.Base64

/** Immutable bridge limits and identity. */
data class BridgeConfig(
    val allowedOrigin: String = BridgeOriginPolicy.ASSET_ORIGIN,
    val maxFrameBytes: Int = 64 * 1024,
    val maxChunkBytes: Int = 64 * 1024,
    val creditWindowBytes: Int = 256 * 1024,
    val listenerName: String = "sureBridge",
    val protocolVersion: Int = 1,
    val bridgeVersion: String = "0.1.0",
) {
    init {
        require(maxFrameBytes in 1..(1024 * 1024)) { "maxFrameBytes is out of range" }
        require(maxChunkBytes in 1..maxFrameBytes) { "maxChunkBytes must fit maxFrameBytes" }
        require(creditWindowBytes >= maxChunkBytes) { "creditWindowBytes must fit one chunk" }
        require(listenerName.matches(Regex("[A-Za-z][A-Za-z0-9_]{0,63}"))) { "listenerName is invalid" }
        require(protocolVersion > 0) { "protocolVersion must be positive" }
    }
}

/** A consumer-owned native port. The router never interprets product semantics. */
interface BridgeHandler {
    fun handle(op: String, params: Map<String, Any?>): Any? =
        throw BridgeException(BridgeErrors.CAPABILITY_DISABLED, "unsupported operation $op")

    fun handleChunk(handle: String, seq: Long, payload: ByteArray): Any? =
        throw BridgeException(BridgeErrors.CAPABILITY_DISABLED, "streaming is not supported")

    /** Called when the page returns outbound credit for [handle]. */
    fun onCredit(handle: String, bytes: Int) {}

    fun cancel(requestId: Long) {}

    fun close() {}
}

/** Response surface for a handler that completes work off the page's worker. */
interface BridgeAsyncResponder {
    fun ok(result: Any?)
    fun error(code: String, message: String)

    /** Post an unsolicited event on [port]. */
    fun emit(port: String, event: String, params: Map<String, Any?>)

    /** Queue native-to-page stream bytes under the credit window. */
    fun sendData(port: String, handle: String, data: ByteArray): Boolean
}

/**
 * Opt-in asynchronous dispatch. Returning true means the handler owns the
 * response and will call the responder exactly once; false falls back to the
 * synchronous [BridgeHandler.handle] path.
 */
interface AsyncBridgeHandler {
    fun handleAsync(op: String, params: Map<String, Any?>, responder: BridgeAsyncResponder): Boolean
}

/** The tiny reply surface needed by the pure router and JVM tests. */
interface BridgeSink {
    val isClosed: Boolean
    fun postText(text: String)
    fun postBinary(bytes: ByteArray)
}

/** Hard cap for a stream whose handler ignores the backpressure signal. */
private const val MAX_OUTBOUND_QUEUE_BYTES = 4 * 1024 * 1024

/**
 * Origin-pinned bridge router.
 *
 * The instance is pure Kotlin so framing, credits, origin checks and envelope
 * handling are JVM-testable. [install] is the only Android-specific entry point;
 * it scopes `WebViewCompat.addWebMessageListener` to the asset origin and
 * asserts `sourceOrigin` again for every message.
 */
class BridgeRouter(
    val config: BridgeConfig = BridgeConfig(),
    val handlers: Map<String, BridgeHandler> = emptyMap(),
    val binarySupported: Boolean = false,
    val webViewVersion: String = "unknown",
) {
    @Volatile
    private var closed = false

    private val outbound = HashMap<String, OutboundStream>()

    val isClosed: Boolean
        get() = closed

    /** Install the scoped listener. Returns false when the provider is too old. */
    fun install(webView: WebView): Boolean {
        if (!WebViewSupport.isSupported()) return false
        return try {
            WebViewCompat.addWebMessageListener(
                webView,
                config.listenerName,
                setOf(config.allowedOrigin.trimEnd('/')),
                object : WebViewCompat.WebMessageListener {
                    override fun onPostMessage(
                        view: WebView,
                        message: WebMessageCompat,
                        sourceOrigin: Uri,
                        isMainFrame: Boolean,
                        replyProxy: JavaScriptReplyProxy,
                    ) {
                        val sink = ReplyProxySink(replyProxy)
                        when (message.type) {
                            WebMessageCompat.TYPE_STRING ->
                                handleInbound(sourceOrigin.toString(), isMainFrame, message.data, null, sink)
                            WebMessageCompat.TYPE_ARRAY_BUFFER ->
                                handleInbound(sourceOrigin.toString(), isMainFrame, null, message.arrayBuffer, sink)
                            else -> sendErrorEvent(
                                sink,
                                "bridge",
                                BridgeErrors.BRIDGE_PROTOCOL,
                                "unsupported message type",
                            )
                        }
                    }
                },
            )
            true
        } catch (_: Throwable) {
            // A provider that advertises the feature but rejects the listener
            // still fails closed: the activity shows the unsupported screen.
            false
        }
    }

    fun uninstall(webView: WebView) {
        WebViewCompat.removeWebMessageListener(webView, config.listenerName)
    }

    /**
     * Handle one inbound message. Never throws: failures become error envelopes
     * or unsolicited error events, and are never dispatched to a handler before
     * the origin assertion succeeds.
     */
    fun handleInbound(
        sourceOrigin: String?,
        isMainFrame: Boolean,
        text: String?,
        binary: ByteArray?,
        sink: BridgeSink,
    ) {
        // isMainFrame is intentionally not used for routing; the origin is the
        // security boundary and the same-origin policy covers every frame.
        if (!BridgeOriginPolicy.isAllowed(sourceOrigin, config.allowedOrigin)) {
            rejectOrigin(text, binary, sink)
            return
        }
        if (closed) {
            val id = text?.let(::extractId) ?: binary?.let(::extractBinaryId)
            if (id != null) {
                respondError(sink, id, BridgeErrors.BRIDGE_CLOSED, "bridge is closed")
            } else {
                sendErrorEvent(sink, "bridge", BridgeErrors.BRIDGE_CLOSED, "bridge is closed")
            }
            return
        }
        try {
            when {
                text != null -> handleText(text, sink)
                binary != null -> handleBinary(binary, sink)
                else -> sendErrorEvent(sink, "bridge", BridgeErrors.BRIDGE_PROTOCOL, "empty message")
            }
        } catch (error: BridgeException) {
            sendErrorEvent(sink, "bridge", error.code, error.message)
        } catch (_: Throwable) {
            sendErrorEvent(sink, "bridge", BridgeErrors.UNEXPECTED, "internal error")
        }
    }

    /**
     * Send native-to-JS stream bytes under the per-handle credit window. Returns
     * false when at least one chunk was queued for backpressure.
     */
    @Synchronized
    fun sendData(port: String, handle: String, data: ByteArray, sink: BridgeSink): Boolean {
        if (closed || data.isEmpty() || sink.isClosed) return false
        validateHandle(handle)
        val state = outbound.getOrPut(handle) {
            OutboundStream(port = port, window = CreditWindow(config.creditWindowBytes))
        }
        state.sink = sink
        var offset = 0
        for (size in state.window.chunks(data.size, config.maxChunkBytes)) {
            val chunk = data.copyOfRange(offset, offset + size)
            offset += size
            if (state.window.tryAcquire(size)) {
                emitChunk(state, handle, chunk)
            } else {
                if (state.queuedBytes + size > MAX_OUTBOUND_QUEUE_BYTES) {
                    throw BridgeException(
                        BridgeErrors.FRAME_TOO_LARGE,
                        "outbound queue exceeded its cap",
                    )
                }
                state.queue.addLast(chunk)
                state.queuedBytes += size
            }
        }
        return state.queue.isEmpty()
    }

    @Synchronized
    fun releaseOutbound(handle: String, bytes: Int, sink: BridgeSink) {
        if (closed || bytes <= 0) return
        val state = outbound[handle] ?: return
        state.sink = sink
        state.window.release(bytes)
        while (state.queue.isNotEmpty()) {
            val head = state.queue.first()
            if (!state.window.tryAcquire(head.size)) break
            state.queue.removeFirst()
            state.queuedBytes -= head.size
            emitChunk(state, handle, head)
        }
    }

    /** Drop all outbound state for a closed stream handle. */
    @Synchronized
    fun closeStream(handle: String) {
        outbound.remove(handle)
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        outbound.clear()
        for (handler in handlers.values) {
            runCatching { handler.close() }
        }
    }

    private fun handleText(text: String, sink: BridgeSink) {
        val maxTextBytes = config.maxFrameBytes * 2
        if (text.toByteArray(Charsets.UTF_8).size > maxTextBytes) {
            val id = extractId(text)
            if (id != null) {
                respondError(sink, id, BridgeErrors.FRAME_TOO_LARGE, "control frame is too large")
            } else {
                sendErrorEvent(sink, "bridge", BridgeErrors.FRAME_TOO_LARGE, "control frame is too large")
            }
            return
        }
        val parsed = try {
            BridgeJson.parse(text)
        } catch (_: IllegalArgumentException) {
            sendErrorEvent(sink, "bridge", BridgeErrors.BRIDGE_PROTOCOL, "message is not valid JSON")
            return
        }
        val envelope = BridgeJson.asObject(parsed)
            ?: return sendErrorEvent(sink, "bridge", BridgeErrors.BRIDGE_PROTOCOL, "message must be an object")
        val id = BridgeJson.long(envelope["id"])?.takeIf { it >= 0 }
            ?: return sendErrorEvent(sink, "bridge", BridgeErrors.BRIDGE_PROTOCOL, "message id is invalid")
        val port = BridgeJson.string(envelope["port"])
        val op = BridgeJson.string(envelope["op"])
        if (port == null || op == null || port.isEmpty() || op.isEmpty()) {
            return respondError(sink, id, BridgeErrors.BRIDGE_PROTOCOL, "message port or op is invalid")
        }
        val params = BridgeJson.asObject(envelope["params"]) ?: emptyMap()

        when {
            port == "bridge" -> handleBridgeOp(id, op, params, sink)
            op == "credit" -> handleCreditOp(id, params, sink)
            op == "chunk" -> handleBase64Chunk(id, port, params, sink)
            else -> {
                if (op == "close") {
                    BridgeJson.string(params["handle"])?.let(::closeStream)
                }
                val handler = handlers[port]
                if (handler == null) {
                    respondError(sink, id, BridgeErrors.CAPABILITY_DISABLED, "capability $port is disabled")
                } else {
                    dispatch(id, op, params, handler, sink)
                }
            }
        }
    }

    private fun handleBridgeOp(id: Long, op: String, params: Map<String, Any?>, sink: BridgeSink) {
        when (op) {
            "hello" -> respondOk(sink, id, helloResult())
            "cancel" -> {
                val target = BridgeJson.long(params["target"])
                if (target == null || target < 0) {
                    respondError(sink, id, BridgeErrors.BRIDGE_PROTOCOL, "cancel target is invalid")
                } else {
                    for (handler in handlers.values) runCatching { handler.cancel(target) }
                    respondOk(sink, id, BridgeJson.obj("cancelled" to true))
                }
            }
            "close" -> {
                close()
                respondOk(sink, id, BridgeJson.obj("closed" to true))
            }
            else -> respondError(sink, id, BridgeErrors.CAPABILITY_DISABLED, "unsupported bridge operation")
        }
    }

    private fun handleCreditOp(id: Long, params: Map<String, Any?>, sink: BridgeSink) {
        val handle = BridgeJson.string(params["handle"])
        val bytes = BridgeJson.int(params["bytes"])
        if (handle == null || bytes == null || bytes < 0) {
            respondError(sink, id, BridgeErrors.BRIDGE_PROTOCOL, "credit parameters are invalid")
            return
        }
        releaseOutbound(handle, bytes, sink)
        for (handler in handlers.values) runCatching { handler.onCredit(handle, bytes) }
        respondOk(sink, id, BridgeJson.obj("credit" to bytes))
    }

    private fun handleBase64Chunk(id: Long, port: String, params: Map<String, Any?>, sink: BridgeSink) {
        val handle = BridgeJson.string(params["handle"])
        val seq = BridgeJson.long(params["seq"])
        val data = BridgeJson.string(params["dataBase64"])
        if (handle == null || seq == null || seq < 0 || data == null) {
            respondError(sink, id, BridgeErrors.BRIDGE_PROTOCOL, "chunk parameters are invalid")
            return
        }
        val payload = try {
            Base64.getDecoder().decode(data)
        } catch (_: IllegalArgumentException) {
            respondError(sink, id, BridgeErrors.BRIDGE_PROTOCOL, "chunk is not valid base64")
            return
        }
        if (payload.size > config.maxChunkBytes || payload.size > config.maxFrameBytes) {
            respondError(sink, id, BridgeErrors.FRAME_TOO_LARGE, "chunk exceeds the frame cap")
            return
        }
        val handler = handlers[port]
        if (handler == null) {
            respondError(sink, id, BridgeErrors.CAPABILITY_DISABLED, "capability $port is disabled")
            return
        }
        try {
            handler.handleChunk(handle, seq, payload)
            respondOk(sink, id, BridgeJson.obj("accepted" to payload.size, "credit" to payload.size))
        } catch (error: BridgeException) {
            respondError(sink, id, error.code, error.message)
        } catch (_: Throwable) {
            respondError(sink, id, BridgeErrors.UNEXPECTED, "internal error")
        }
    }

    private fun handleBinary(binary: ByteArray, sink: BridgeSink) {
        val chunk = try {
            BridgeFrame.decode(binary, config.maxFrameBytes)
        } catch (error: BridgeException) {
            sendErrorEvent(sink, "bridge", error.code, error.message)
            return
        }
        val handler = handlers[chunk.port]
        if (handler == null) {
            if (chunk.id != null) {
                respondError(sink, chunk.id, BridgeErrors.CAPABILITY_DISABLED, "capability ${chunk.port} is disabled")
            } else {
                sendErrorEvent(sink, chunk.port, BridgeErrors.CAPABILITY_DISABLED, "capability is disabled")
            }
            return
        }
        try {
            handler.handleChunk(chunk.handle, chunk.seq, chunk.payload)
            if (chunk.id != null) {
                respondOk(
                    sink,
                    chunk.id,
                    BridgeJson.obj("accepted" to chunk.payload.size, "credit" to chunk.payload.size),
                )
            }
        } catch (error: BridgeException) {
            if (chunk.id != null) respondError(sink, chunk.id, error.code, error.message)
            else sendErrorEvent(sink, chunk.port, error.code, error.message)
        } catch (_: Throwable) {
            if (chunk.id != null) respondError(sink, chunk.id, BridgeErrors.UNEXPECTED, "internal error")
            else sendErrorEvent(sink, chunk.port, BridgeErrors.UNEXPECTED, "internal error")
        }
    }

    private fun dispatch(
        id: Long,
        op: String,
        params: Map<String, Any?>,
        handler: BridgeHandler,
        sink: BridgeSink,
    ) {
        val router = this
        val responder = object : BridgeAsyncResponder {
            override fun ok(result: Any?) = respondOk(sink, id, result ?: BridgeJson.obj())

            override fun error(code: String, message: String) = respondError(sink, id, code, message)

            override fun emit(port: String, event: String, params: Map<String, Any?>) =
                emitEvent(port, event, params, sink)

            override fun sendData(port: String, handle: String, data: ByteArray): Boolean =
                router.sendData(port, handle, data, sink)
        }
        if (handler is AsyncBridgeHandler && runCatching { handler.handleAsync(op, params, responder) }.getOrDefault(false)) {
            return
        }
        try {
            val result = handler.handle(op, params)
            respondOk(sink, id, result ?: BridgeJson.obj())
        } catch (error: BridgeException) {
            respondError(sink, id, error.code, error.message)
        } catch (_: Throwable) {
            respondError(sink, id, BridgeErrors.UNEXPECTED, "internal error")
        }
    }

    /** Post an unsolicited event envelope on [port]. */
    fun emitEvent(port: String, event: String, params: Map<String, Any?>, sink: BridgeSink) {
        if (event == "close") {
            (params["handle"] as? String)?.let(::closeStream)
        }
        val envelope = BridgeJson.obj("event" to event, "port" to port, "params" to params)
        postText(sink, BridgeJson.stringify(envelope))
    }

    private fun helloResult(): Map<String, Any?> {
        val capabilities = (listOf("bridge") + handlers.keys).distinct().sorted()
        return BridgeJson.obj(
            "protocol" to config.protocolVersion,
            "bridgeVersion" to config.bridgeVersion,
            "webviewVersion" to webViewVersion,
            "capabilities" to capabilities,
            "binarySupported" to binarySupported,
            "maxFrameBytes" to config.maxFrameBytes,
            "maxChunkBytes" to config.maxChunkBytes,
            "creditWindowBytes" to config.creditWindowBytes,
        )
    }

    private fun emitChunk(state: OutboundStream, handle: String, payload: ByteArray) {
        val sink = state.sink ?: return
        if (sink.isClosed) return
        val seq = state.sequence
        state.sequence += 1
        if (binarySupported) {
            val frame = BridgeFrame.encode(null, state.port, handle, seq, payload)
            runCatching { sink.postBinary(frame) }
        } else {
            val event = BridgeJson.obj(
                "event" to "data",
                "port" to state.port,
                "params" to BridgeJson.obj(
                    "handle" to handle,
                    "seq" to seq,
                    "dataBase64" to Base64.getEncoder().encodeToString(payload),
                ),
            )
            runCatching { sink.postText(BridgeJson.stringify(event)) }
        }
    }

    private fun rejectOrigin(text: String?, binary: ByteArray?, sink: BridgeSink) {
        val id = text?.let(::extractId) ?: binary?.let(::extractBinaryId)
        if (id != null) {
            respondError(sink, id, BridgeErrors.ORIGIN_DENIED, "origin is not allowed")
        } else {
            sendErrorEvent(sink, "bridge", BridgeErrors.ORIGIN_DENIED, "origin is not allowed")
        }
    }

    private fun extractId(text: String): Long? {
        return try {
            val map = BridgeJson.asObject(BridgeJson.parse(text)) ?: return null
            BridgeJson.long(map["id"])?.takeIf { it >= 0 }
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun extractBinaryId(bytes: ByteArray): Long? {
        return try {
            BridgeFrame.decode(bytes, config.maxFrameBytes).id
        } catch (_: BridgeException) {
            null
        }
    }

    private fun respondOk(sink: BridgeSink, id: Long, result: Any?) {
        val envelope = BridgeJson.obj("id" to id, "ok" to true, "result" to result)
        postText(sink, BridgeJson.stringify(envelope))
    }

    private fun respondError(sink: BridgeSink, id: Long, code: String, message: String) {
        val envelope = BridgeJson.obj("id" to id, "ok" to false, "code" to code, "message" to message)
        postText(sink, BridgeJson.stringify(envelope))
    }

    private fun sendErrorEvent(sink: BridgeSink, port: String, code: String, message: String) {
        val envelope = BridgeJson.obj(
            "event" to "error",
            "port" to port,
            "params" to BridgeJson.obj("code" to code, "message" to message),
        )
        postText(sink, BridgeJson.stringify(envelope))
    }

    private fun postText(sink: BridgeSink, text: String) {
        if (sink.isClosed) return
        runCatching { sink.postText(text) }
    }

    private fun validateHandle(handle: String) {
        require(handle.isNotEmpty() && handle.length <= BridgeFrame.MAX_IDENTIFIER_LENGTH) {
            "stream handle is invalid"
        }
    }

    private class OutboundStream(
        val port: String,
        val window: CreditWindow,
    ) {
        val queue = ArrayDeque<ByteArray>()
        var queuedBytes: Int = 0
        var sequence: Long = 0
        var sink: BridgeSink? = null
    }

    private class ReplyProxySink(private val proxy: JavaScriptReplyProxy) : BridgeSink {
        override val isClosed: Boolean = false

        override fun postText(text: String) {
            proxy.postMessage(text)
        }

        override fun postBinary(bytes: ByteArray) {
            proxy.postMessage(bytes)
        }
    }
}
