// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AsyncDispatchTest {
    private val origin = BridgeOriginPolicy.ASSET_ORIGIN

    @Test
    fun asyncHandlerOwnsTheResponseAndNeverCallsSyncHandle() {
        var syncCalls = 0
        val handler = object : BridgeHandler, AsyncBridgeHandler {
            override fun handle(op: String, params: Map<String, Any?>): Any? {
                syncCalls += 1
                return "sync"
            }

            override fun handleAsync(
                op: String,
                params: Map<String, Any?>,
                responder: BridgeAsyncResponder,
            ): Boolean {
                responder.ok(BridgeJson.obj("async" to true))
                return true
            }
        }
        val sink = RecordingSink()
        val router = BridgeRouter(handlers = mapOf("sample" to handler))
        router.handleInbound(origin, true, envelope(1, "sample", "ping"), null, sink)
        assertEquals(0, syncCalls)
        val response = BridgeJson.asObject(BridgeJson.parse(sink.texts.single()))
        assertNotNull(response)
        assertEquals(true, response!!["ok"])
        assertEquals(true, BridgeJson.requireObject(response["result"])["async"])
    }

    @Test
    fun creditReachesEveryHandler() {
        val credits = ArrayList<Pair<String, Int>>()
        val handler = object : BridgeHandler {
            override fun onCredit(handle: String, bytes: Int) {
                credits.add(handle to bytes)
            }
        }
        val router = BridgeRouter(handlers = mapOf("tcp" to handler))
        val sink = RecordingSink()
        router.handleInbound(
            origin,
            true,
            envelope(2, "tcp", "credit", mapOf("handle" to "tcp-1", "bytes" to 4096)),
            null,
            sink,
        )
        assertEquals(listOf("tcp-1" to 4096), credits)
    }

    @Test
    fun emittedEventsUseTheUnsolicitedEnvelope() {
        val router = BridgeRouter(handlers = mapOf("tcp" to object : BridgeHandler {}))
        val sink = RecordingSink()
        router.emitEvent("tcp", "close", mapOf("handle" to "tcp-2"), sink)
        val event = BridgeJson.requireObject(BridgeJson.parse(sink.texts.single()))
        assertEquals("close", event["event"])
        assertEquals("tcp", event["port"])
        assertEquals("tcp-2", BridgeJson.requireObject(event["params"])["handle"])
    }

    @Test
    fun asyncFailureBecomesAnErrorEnvelope() {
        val handler = object : BridgeHandler, AsyncBridgeHandler {
            override fun handleAsync(
                op: String,
                params: Map<String, Any?>,
                responder: BridgeAsyncResponder,
            ): Boolean {
                responder.error(BridgeErrors.TCP_CONNECT, "connection failed")
                return true
            }
        }
        val sink = RecordingSink()
        val router = BridgeRouter(handlers = mapOf("tcp" to handler))
        router.handleInbound(origin, true, envelope(3, "tcp", "open"), null, sink)
        val response = BridgeJson.requireObject(BridgeJson.parse(sink.texts.single()))
        assertEquals(false, response["ok"])
        assertEquals(BridgeErrors.TCP_CONNECT, response["code"])
        assertTrue(BridgeJson.string(response["message"])!!.contains("failed"))
    }

    private fun envelope(id: Long, port: String, op: String, params: Map<String, Any?> = emptyMap()): String =
        BridgeJson.stringify(BridgeJson.obj("id" to id, "port" to port, "op" to op, "params" to params))

    private class RecordingSink : BridgeSink {
        val texts = ArrayList<String>()
        override var isClosed: Boolean = false

        override fun postText(text: String) {
            texts.add(text)
        }

        override fun postBinary(bytes: ByteArray) {
            throw AssertionError("text-only test received a binary frame")
        }
    }
}
