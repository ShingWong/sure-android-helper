// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class BridgeRouterTest {
    private val origin = BridgeOriginPolicy.ASSET_ORIGIN

    @Test
    fun helloReportsProtocolLimitsAndCapabilities() {
        val handler = RecordingHandler()
        val router = BridgeRouter(
            config = BridgeConfig(),
            handlers = mapOf("echo" to handler),
            binarySupported = true,
            webViewVersion = "133.0.6943.137",
        )
        val sink = RecordingSink()
        router.handleInbound(origin, true, envelope(1, "bridge", "hello"), null, sink)
        val response = last(sink)
        assertEquals(1L, response["id"])
        assertEquals(true, response["ok"])
        val result = BridgeJson.requireObject(response["result"])
        assertEquals(1L, result["protocol"])
        assertEquals("133.0.6943.137", result["webviewVersion"])
        assertEquals(true, result["binarySupported"])
        assertEquals(65_536L, result["maxFrameBytes"])
        assertEquals(65_536L, result["maxChunkBytes"])
        assertEquals(262_144L, result["creditWindowBytes"])
        val capabilities = BridgeJson.asArray(result["capabilities"]) ?: emptyList()
        assertTrue(capabilities.contains("bridge"))
        assertTrue(capabilities.contains("echo"))
        assertEquals(0, handler.calls)
    }

    @Test
    fun originDenialHappensBeforeDispatch() {
        val handler = RecordingHandler()
        val router = BridgeRouter(handlers = mapOf("echo" to handler))
        val sink = RecordingSink()
        router.handleInbound("https://evil.example", true, envelope(2, "echo", "ping"), null, sink)
        assertEquals(0, handler.calls)
        val response = last(sink)
        assertEquals(false, response["ok"])
        assertEquals(BridgeErrors.ORIGIN_DENIED, response["code"])
    }

    @Test
    fun trailingSlashAndCaseAreAcceptedButSubdomainsAreNot() {
        val handler = RecordingHandler()
        val router = BridgeRouter(handlers = mapOf("echo" to handler))
        router.handleInbound("$origin/", true, envelope(3, "echo", "ping"), null, RecordingSink())
        assertEquals(1, handler.calls)
        router.handleInbound(
            "https://appassets.androidplatform.net.evil.example",
            true,
            envelope(4, "echo", "ping"),
            null,
            RecordingSink(),
        )
        assertEquals(1, handler.calls)
    }

    @Test
    fun base64ChunksReachTheHandlerAndReturnCredit() {
        val handler = RecordingHandler()
        val router = BridgeRouter(handlers = mapOf("tcp" to handler))
        val sink = RecordingSink()
        val payload = byteArrayOf(1, 2, 3, 4)
        val params = mapOf(
            "handle" to "h-1",
            "seq" to 0L,
            "dataBase64" to Base64.getEncoder().encodeToString(payload),
        )
        router.handleInbound(origin, true, envelope(5, "tcp", "chunk", params), null, sink)
        assertArrayEquals(payload, handler.lastChunk)
        assertEquals("h-1", handler.lastHandle)
        val response = last(sink)
        assertEquals(true, response["ok"])
        val result = BridgeJson.requireObject(response["result"])
        assertEquals(4L, result["accepted"])
        assertEquals(4L, result["credit"])
    }

    @Test
    fun binaryChunksReachTheHandler() {
        val handler = RecordingHandler()
        val router = BridgeRouter(handlers = mapOf("tcp" to handler))
        val sink = RecordingSink()
        val payload = byteArrayOf(9, 8, 7)
        val frame = BridgeFrame.encode(6L, "tcp", "h-2", 2L, payload)
        router.handleInbound(origin, true, null, frame, sink)
        assertArrayEquals(payload, handler.lastChunk)
        assertEquals("h-2", handler.lastHandle)
        assertEquals(2L, handler.lastSeq)
        val response = last(sink)
        assertEquals(6L, response["id"])
        assertEquals(true, response["ok"])
    }

    @Test
    fun oversizedChunksAreRejectedBeforeDispatch() {
        val handler = RecordingHandler()
        val router = BridgeRouter(
            config = BridgeConfig(maxFrameBytes = 1024, maxChunkBytes = 64, creditWindowBytes = 1024),
            handlers = mapOf("tcp" to handler),
        )
        val sink = RecordingSink()
        val params = mapOf(
            "handle" to "h",
            "seq" to 0L,
            "dataBase64" to Base64.getEncoder().encodeToString(ByteArray(65)),
        )
        router.handleInbound(origin, true, envelope(7, "tcp", "chunk", params), null, sink)
        assertEquals(0, handler.chunks)
        assertEquals(BridgeErrors.FRAME_TOO_LARGE, last(sink)["code"])
    }

    @Test
    fun oversizedControlFramesAreRejected() {
        val router = BridgeRouter(
            config = BridgeConfig(maxFrameBytes = 64, maxChunkBytes = 64, creditWindowBytes = 256),
        )
        val sink = RecordingSink()
        val text = envelope(8, "echo", "big", mapOf("value" to "x".repeat(400)))
        router.handleInbound(origin, true, text, null, sink)
        assertEquals(BridgeErrors.FRAME_TOO_LARGE, last(sink)["code"])
    }

    @Test
    fun unknownCapabilityAndHandlerFailuresUseStableCodes() {
        val sink = RecordingSink()
        val router = BridgeRouter()
        router.handleInbound(origin, true, envelope(9, "missing", "op"), null, sink)
        assertEquals(BridgeErrors.CAPABILITY_DISABLED, last(sink)["code"])

        val failing = object : BridgeHandler {
            override fun handle(op: String, params: Map<String, Any?>): Any? {
                throw BridgeException(BridgeErrors.DNS_FAILED, "resolver rejected")
            }
        }
        val failingRouter = BridgeRouter(handlers = mapOf("dns" to failing))
        val failingSink = RecordingSink()
        failingRouter.handleInbound(origin, true, envelope(10, "dns", "lookup"), null, failingSink)
        assertEquals(BridgeErrors.DNS_FAILED, last(failingSink)["code"])
        assertEquals("resolver rejected", last(failingSink)["message"])

        val throwing = object : BridgeHandler {
            override fun handle(op: String, params: Map<String, Any?>): Any? {
                throw IllegalStateException("secret detail")
            }
        }
        val throwingRouter = BridgeRouter(handlers = mapOf("dns" to throwing))
        val throwingSink = RecordingSink()
        throwingRouter.handleInbound(origin, true, envelope(11, "dns", "lookup"), null, throwingSink)
        assertEquals(BridgeErrors.UNEXPECTED, last(throwingSink)["code"])
        assertEquals("internal error", last(throwingSink)["message"])
    }

    @Test
    fun cancelAndCloseAreExplicit() {
        val handler = RecordingHandler()
        val router = BridgeRouter(handlers = mapOf("tcp" to handler))
        val sink = RecordingSink()
        router.handleInbound(origin, true, envelope(12, "bridge", "cancel", mapOf("target" to 99L)), null, sink)
        assertEquals(99L, handler.cancelled)
        assertEquals(true, last(sink)["ok"])

        router.close()
        assertTrue(handler.closed)
        val closedSink = RecordingSink()
        router.handleInbound(origin, true, envelope(13, "tcp", "open"), null, closedSink)
        assertEquals(BridgeErrors.BRIDGE_CLOSED, last(closedSink)["code"])
    }

    @Test
    fun malformedEnvelopesBecomeErrorEvents() {
        val router = BridgeRouter()
        val sink = RecordingSink()
        router.handleInbound(origin, true, "{", null, sink)
        assertErrorEvent(sink, BridgeErrors.BRIDGE_PROTOCOL)
        router.handleInbound(origin, true, null, null, sink)
        assertErrorEvent(sink, BridgeErrors.BRIDGE_PROTOCOL)
        router.handleInbound(origin, true, BridgeJson.stringify(BridgeJson.obj("port" to "echo", "op" to "x")), null, sink)
        assertErrorEvent(sink, BridgeErrors.BRIDGE_PROTOCOL)
    }

    @Test
    fun creditOpReleasesOutboundBackpressureByBase64() {
        val config = BridgeConfig(maxFrameBytes = 64, maxChunkBytes = 4, creditWindowBytes = 8)
        val router = BridgeRouter(config = config, binarySupported = false)
        val sink = RecordingSink()
        val data = ByteArray(16) { it.toByte() }
        assertFalse(router.sendData("tcp", "h", data, sink))
        val initial = dataEvents(sink)
        assertEquals(2, initial.size)
        assertArrayEquals(data.copyOfRange(0, 8), initial.reduce { acc, bytes -> acc + bytes })

        router.handleInbound(
            origin,
            true,
            envelope(14, "tcp", "credit", mapOf("handle" to "h", "bytes" to 4L)),
            null,
            sink,
        )
        assertEquals(3, dataEvents(sink).size)
        assertEquals(true, last(sink)["ok"])
        router.releaseOutbound("h", 4, sink)
        assertEquals(4, dataEvents(sink).size)
        router.releaseOutbound("h", 4, sink)
        assertEquals(4, dataEvents(sink).size)
    }

    @Test
    fun closeStreamDropsQueuedOutboundState() {
        val config = BridgeConfig(maxFrameBytes = 64, maxChunkBytes = 4, creditWindowBytes = 8)
        val router = BridgeRouter(config = config, binarySupported = false)
        val sink = RecordingSink()
        assertFalse(router.sendData("tcp", "h", ByteArray(16) { it.toByte() }, sink))
        val initial = dataEvents(sink).size
        router.closeStream("h")
        router.releaseOutbound("h", 8, sink)
        assertEquals("closed streams must not retain or emit queued data", initial, dataEvents(sink).size)
    }

    @Test
    fun outboundBinaryFramesCarryPortHandleAndSequence() {
        val config = BridgeConfig(maxFrameBytes = 64, maxChunkBytes = 4, creditWindowBytes = 8)
        val router = BridgeRouter(config = config, binarySupported = true)
        val sink = RecordingSink()
        val data = ByteArray(16) { (it + 1).toByte() }
        assertFalse(router.sendData("tcp", "h", data, sink))
        assertEquals(2, sink.binaries.size)
        val first = BridgeFrame.decode(sink.binaries[0], 64)
        val second = BridgeFrame.decode(sink.binaries[1], 64)
        assertEquals("tcp", first.port)
        assertEquals("h", first.handle)
        assertEquals(0L, first.seq)
        assertEquals(1L, second.seq)
        assertArrayEquals(data.copyOfRange(0, 4), first.payload)
        assertArrayEquals(data.copyOfRange(4, 8), second.payload)
        router.releaseOutbound("h", 4, sink)
        router.releaseOutbound("h", 4, sink)
        assertEquals(4, sink.binaries.size)
    }

    private fun envelope(
        id: Long,
        port: String,
        op: String,
        params: Map<String, Any?> = emptyMap(),
    ): String = BridgeJson.stringify(
        BridgeJson.obj(
            "id" to id,
            "port" to port,
            "op" to op,
            "params" to params,
        ),
    )

    private fun last(sink: RecordingSink): Map<String, Any?> {
        assertTrue("expected a message", sink.texts.isNotEmpty())
        return BridgeJson.requireObject(BridgeJson.parse(sink.texts.last()))
    }

    private fun assertErrorEvent(sink: RecordingSink, code: String) {
        val message = last(sink)
        assertEquals("error", message["event"])
        val params = BridgeJson.requireObject(message["params"])
        assertEquals(code, params["code"])
    }

    private fun dataEvents(sink: RecordingSink): List<ByteArray> =
        sink.texts.mapNotNull { text ->
            val message = BridgeJson.requireObject(BridgeJson.parse(text))
            if (message["event"] == "data") {
                val params = BridgeJson.requireObject(message["params"])
                Base64.getDecoder().decode(BridgeJson.string(params["dataBase64"]))
            } else {
                null
            }
        }

    private class RecordingSink : BridgeSink {
        val texts = ArrayList<String>()
        val binaries = ArrayList<ByteArray>()
        override var isClosed: Boolean = false

        override fun postText(text: String) {
            texts.add(text)
        }

        override fun postBinary(bytes: ByteArray) {
            binaries.add(bytes.copyOf())
        }
    }

    private class RecordingHandler : BridgeHandler {
        var calls = 0
        var chunks = 0
        var lastHandle: String? = null
        var lastSeq: Long = -1
        var lastChunk: ByteArray? = null
        var cancelled: Long = -1
        var closed = false

        override fun handle(op: String, params: Map<String, Any?>): Any? {
            calls += 1
            return BridgeJson.obj("echo" to op)
        }

        override fun handleChunk(handle: String, seq: Long, payload: ByteArray): Any? {
            chunks += 1
            lastHandle = handle
            lastSeq = seq
            lastChunk = payload.copyOf()
            return null
        }

        override fun cancel(requestId: Long) {
            cancelled = requestId
        }

        override fun close() {
            closed = true
        }
    }
}
