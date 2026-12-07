// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import android.content.Context

/**
 * Builds the generic bridge handler map for a declared capability set.
 *
 * The activity and the router stay generic: a consumer (or the generated
 * template) decides which capabilities are enabled. Product plugins are
 * supplied separately and merged by the caller.
 *
 * This object deliberately owns no product semantics. `tcp-tls` maps to the
 * `tcp` bridge port, `foreground-service` maps to `lifecycle`, and every other
 * capability keeps its manifest name as the bridge port name.
 */
object GenericPorts {
    private val PORT_NAMES = mapOf(
        "keystore" to "keystore",
        "sqlite" to "sqlite",
        "tcp-tls" to "tcp",
        "dns" to "dns",
        "http" to "http",
        "foreground-service" to "lifecycle",
        "updater" to "updater",
    )

    /** Bridge port names enabled by [capabilities], in a stable order. */
    fun portNames(capabilities: Set<String>): Set<String> =
        capabilities.mapNotNull { PORT_NAMES[it] }.toSet()

    /**
     * Create handlers for the enabled capabilities. [tcpConfig] lets a consumer
     * supply its explicit STARTTLS ports; the generic default allows none.
     */
    fun handlers(
        context: Context,
        capabilities: Set<String>,
        tcpConfig: TcpTlsConfig = TcpTlsConfig(),
        plugins: PluginRegistry = PluginRegistry(),
    ): Map<String, BridgeHandler> {
        val app = context.applicationContext
        val handlers = LinkedHashMap<String, BridgeHandler>()
        if ("keystore" in capabilities) handlers["keystore"] = KeystoreHandler(KeystorePort(app))
        if ("sqlite" in capabilities) handlers["sqlite"] = SqliteHandler(SqlitePort(app))
        if ("tcp-tls" in capabilities) handlers["tcp"] = TcpTlsHandler(tcpConfig)
        if ("dns" in capabilities) handlers["dns"] = DnsHandler(DnsPort(app))
        if ("http" in capabilities) handlers["http"] = HttpHandler()
        if ("foreground-service" in capabilities) handlers["lifecycle"] = ForegroundHandler(app)
        if ("updater" in capabilities) handlers["updater"] = UpdaterHandler(app)
        handlers.putAll(plugins.handlers())
        return handlers
    }
}
