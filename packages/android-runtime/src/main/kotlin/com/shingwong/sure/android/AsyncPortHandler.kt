// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs a [BridgeHandler] off the WebView worker so socket, disk, and database
 * calls never block the page. Subclasses keep the pure/synchronous [handle]
 * contract and therefore stay JVM-testable.
 */
abstract class AsyncPortHandler(@Suppress("UNUSED_PARAMETER") label: String) : BridgeHandler, AsyncBridgeHandler {
    private val closed = AtomicBoolean(false)

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()

    final override fun handleAsync(
        op: String,
        params: Map<String, Any?>,
        responder: BridgeAsyncResponder,
    ): Boolean {
        if (closed.get()) {
            responder.error(BridgeErrors.BRIDGE_CLOSED, "port is closed")
            return true
        }
        try {
            executor.execute {
                if (closed.get()) {
                    responder.error(BridgeErrors.BRIDGE_CLOSED, "port is closed")
                    return@execute
                }
                try {
                    responder.ok(handle(op, params))
                } catch (error: BridgeException) {
                    responder.error(error.code, error.message)
                } catch (_: Throwable) {
                    responder.error(BridgeErrors.UNEXPECTED, "internal error")
                }
            }
        } catch (_: RejectedExecutionException) {
            responder.error(BridgeErrors.BRIDGE_CLOSED, "port is closed")
        }
        return true
    }

    final override fun close() {
        if (!closed.compareAndSet(false, true)) return
        executor.shutdownNow()
        onClosed()
    }

    /** Release native handles. Runs once, after the executor is stopped. */
    protected open fun onClosed() {}
}
