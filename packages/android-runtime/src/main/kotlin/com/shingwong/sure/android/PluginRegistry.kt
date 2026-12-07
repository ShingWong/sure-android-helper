// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import java.util.concurrent.ConcurrentHashMap

/**
 * A consumer-owned native module exposed as `plugin:<name>`.
 *
 * The runtime deliberately knows nothing about what a plugin does. A product
 * (for example, a terminal or a mail app) owns the module, its parameters, and
 * its lifetime; this registry only enforces namespacing and duplicate rules.
 */
interface SurePlugin {
    val name: String

    fun handle(op: String, params: Map<String, Any?>): Any? =
        throw BridgeException(BridgeErrors.CAPABILITY_DISABLED, "unsupported plugin operation")

    fun close() {}
}

/** Typed, namespaced registry for consumer-owned native extensions. */
class PluginRegistry {
    private val plugins = ConcurrentHashMap<String, SurePlugin>()

    /** Registers a plugin. Returns false when the name is already in use. */
    fun register(plugin: SurePlugin): Boolean {
        val name = PortNames.requirePluginName(plugin.name)
        return plugins.putIfAbsent(name, plugin) == null
    }

    fun unregister(name: String): Boolean {
        val key = PortNames.requirePluginName(name)
        val removed = plugins.remove(key) ?: return false
        runCatching { removed.close() }
        return true
    }

    /** Port name used by the bridge: `plugin:<name>`. */
    fun portName(name: String): String = "plugin:${PortNames.requirePluginName(name)}"

    /** Bridge handlers for every registered plugin, keyed by port name. */
    fun handlers(): Map<String, BridgeHandler> =
        plugins.entries.associate { (name, plugin) -> "plugin:$name" to PluginBridgeHandler(plugin) }

    fun names(): Set<String> = plugins.keys.toSet()

    fun close() {
        for (plugin in plugins.values) runCatching { plugin.close() }
        plugins.clear()
    }

    private class PluginBridgeHandler(private val plugin: SurePlugin) : BridgeHandler {
        override fun handle(op: String, params: Map<String, Any?>): Any? = plugin.handle(op, params)

        override fun close() {
            runCatching { plugin.close() }
        }
    }
}
