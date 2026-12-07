// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PluginRegistryTest {
    private class EchoPlugin(override val name: String) : SurePlugin {
        var closed = false
        var calls = 0

        override fun handle(op: String, params: Map<String, Any?>): Any? {
            calls += 1
            if (op != "echo") {
                throw BridgeException(BridgeErrors.CAPABILITY_DISABLED, "unsupported plugin operation")
            }
            return params["value"]
        }

        override fun close() {
            closed = true
        }
    }

    @Test
    fun registersNamespacedPluginsAndRejectsDuplicates() {
        val registry = PluginRegistry()
        val plugin = EchoPlugin("sample-extra-keys")
        assertTrue(registry.register(plugin))
        assertFalse(registry.register(EchoPlugin("sample-extra-keys")))
        assertEquals(setOf("sample-extra-keys"), registry.names())
        assertEquals("plugin:sample-extra-keys", registry.portName("sample-extra-keys"))
        assertTrue(registry.handlers().containsKey("plugin:sample-extra-keys"))
    }

    @Test
    fun pluginNamesAreStrict() {
        val registry = PluginRegistry()
        for (bad in listOf("", "../x", "a/b", "a b", "x".repeat(65))) {
            try {
                registry.register(EchoPlugin(bad))
                fail("accepted plugin name $bad")
            } catch (error: BridgeException) {
                assertEquals(BridgeErrors.CAPABILITY_DISABLED, error.code)
            }
        }
    }

    @Test
    fun handlerDelegatesAndUnknownOperationsFailClosed() {
        val registry = PluginRegistry()
        registry.register(EchoPlugin("sample"))
        val handler = registry.handlers().getValue("plugin:sample")
        assertEquals("hi", handler.handle("echo", mapOf("value" to "hi")))
        try {
            handler.handle("other", emptyMap())
            fail("accepted an unknown plugin operation")
        } catch (error: BridgeException) {
            assertEquals(BridgeErrors.CAPABILITY_DISABLED, error.code)
        }
    }

    @Test
    fun closeClosesEveryPluginAndClearsTheRegistry() {
        val registry = PluginRegistry()
        val first = EchoPlugin("one")
        val second = EchoPlugin("two")
        registry.register(first)
        registry.register(second)
        registry.close()
        assertTrue(first.closed)
        assertTrue(second.closed)
        assertTrue(registry.names().isEmpty())
    }

    @Test
    fun unregisterClosesThePlugin() {
        val registry = PluginRegistry()
        val plugin = EchoPlugin("gone")
        registry.register(plugin)
        assertTrue(registry.unregister("gone"))
        assertTrue(plugin.closed)
        assertFalse(registry.unregister("gone"))
    }
}
