// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import android.content.Context
import android.net.ConnectivityManager
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.xbill.DNS.AAAARecord
import org.xbill.DNS.ARecord
import org.xbill.DNS.Cache
import org.xbill.DNS.DClass
import org.xbill.DNS.ExtendedResolver
import org.xbill.DNS.Lookup
import org.xbill.DNS.MXRecord
import org.xbill.DNS.Record
import org.xbill.DNS.SRVRecord
import org.xbill.DNS.SimpleResolver
import org.xbill.DNS.TXTRecord
import org.xbill.DNS.Type
import org.xbill.DNS.Resolver

/** Immutable bounds for DNS lookups. */
data class DnsConfig(
    val maxRecords: Int = 32,
    val defaultTimeoutMs: Int = 5_000,
    val maxTimeoutMs: Int = 15_000,
    val maxNameLength: Int = 253,
    val cacheSeconds: Long = 600,
    val negativeCacheSeconds: Long = 300,
) {
    init {
        require(maxRecords in 1..256) { "maxRecords is out of range" }
        require(defaultTimeoutMs in 1..60_000) { "defaultTimeoutMs is out of range" }
        require(maxTimeoutMs in defaultTimeoutMs..60_000) { "maxTimeoutMs is out of range" }
        require(maxNameLength in 1..253) { "maxNameLength is out of range" }
        require(cacheSeconds in 0..86_400) { "cacheSeconds is out of range" }
        require(negativeCacheSeconds in 0..86_400) { "negativeCacheSeconds is out of range" }
    }
}

/** A neutral DNS answer. */
data class DnsAnswer(
    val type: String,
    val value: String,
    val ttl: Long?,
    val priority: Int? = null,
    val weight: Int? = null,
    val port: Int? = null,
) {
    fun toJson(): Map<String, Any?> = BridgeJson.obj(
        "type" to type,
        "value" to value,
        "ttl" to ttl,
        "priority" to priority,
        "weight" to weight,
        "port" to port,
    )
}

/** Pure DNS input validation and record mapping. */
object DnsPolicy {
    val SUPPORTED_TYPES = listOf("A", "AAAA", "MX", "SRV", "TXT")

    fun requireName(name: String, maxLength: Int = 253): String {
        val trimmed = name.removeSuffix(".")
        if (trimmed.isEmpty() || trimmed.length > maxLength) {
            throw BridgeException(BridgeErrors.DNS_FAILED, "name is invalid")
        }
        val labels = trimmed.split('.')
        if (labels.any { it.isEmpty() || it.length > 63 }) {
            throw BridgeException(BridgeErrors.DNS_FAILED, "name is invalid")
        }
        for (label in labels) {
            for (char in label) {
                if (!(char.isLetterOrDigit() || char == '-' || char == '_')) {
                    throw BridgeException(BridgeErrors.DNS_FAILED, "name is invalid")
                }
            }
        }
        return trimmed
    }

    fun requireType(type: String?): Pair<String, Int> {
        val normalized = (type ?: "A").uppercase()
        val code = when (normalized) {
            "A" -> Type.A
            "AAAA" -> Type.AAAA
            "MX" -> Type.MX
            "SRV" -> Type.SRV
            "TXT" -> Type.TXT
            else -> throw BridgeException(BridgeErrors.DNS_FAILED, "record type is not supported")
        }
        return normalized to code
    }

    fun map(records: List<Record>, maxRecords: Int): Pair<List<DnsAnswer>, Boolean> {
        val answers = ArrayList<DnsAnswer>()
        for (record in records) {
            if (answers.size >= maxRecords) break
            val answer = when (record) {
                is ARecord -> DnsAnswer("A", record.address.hostAddress, record.ttl)
                is AAAARecord -> DnsAnswer("AAAA", record.address.hostAddress, record.ttl)
                is MXRecord -> DnsAnswer(
                    "MX",
                    record.target.toString().removeSuffix("."),
                    record.ttl,
                    priority = record.priority,
                )
                is SRVRecord -> DnsAnswer(
                    "SRV",
                    record.target.toString().removeSuffix("."),
                    record.ttl,
                    priority = record.priority,
                    weight = record.weight,
                    port = record.port,
                )
                is TXTRecord -> DnsAnswer("TXT", record.strings.joinToString(""), record.ttl)
                else -> null
            }
            if (answer != null) answers.add(answer)
        }
        return answers to (records.size > maxRecords)
    }
}

/**
 * Bounded DNS port.
 *
 * Android exposes only A/AAAA through `InetAddress`; MX/SRV/TXT come from the
 * pinned BSD-2-Clause `dnsjava` resolver. Queries use the active network's
 * configured servers, a small bounded cache, a per-server timeout, and an outer
 * deadline. Answers are capped at [DnsConfig.maxRecords].
 */
class DnsPort(
    context: Context,
    private val config: DnsConfig = DnsConfig(),
) {
    private val appContext = context.applicationContext
    private val cache = Cache(DClass.IN).apply {
        setMaxCache(config.cacheSeconds.toInt())
        setMaxNCache(config.negativeCacheSeconds.toInt())
    }
    private val executor: ExecutorService = Executors.newCachedThreadPool()

    fun lookup(name: String, type: String?, timeoutMs: Int?): Map<String, Any?> {
        val queryName = DnsPolicy.requireName(name, config.maxNameLength)
        val (typeName, typeCode) = DnsPolicy.requireType(type)
        val timeout = (timeoutMs ?: config.defaultTimeoutMs).coerceIn(1, config.maxTimeoutMs)
        val lookup = Lookup(queryName, typeCode, DClass.IN).apply {
            setCache(cache)
            resolverFor(timeout)?.let { setResolver(it) }
        }
        val future = executor.submit<Array<Record>?> { lookup.run() }
        val records = try {
            future.get(timeout.toLong() + 250, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            future.cancel(true)
            throw BridgeException(BridgeErrors.DNS_FAILED, "DNS lookup timed out")
        } catch (_: InterruptedException) {
            future.cancel(true)
            throw BridgeException(BridgeErrors.DNS_FAILED, "DNS lookup was cancelled")
        } catch (_: Exception) {
            throw BridgeException(BridgeErrors.DNS_FAILED, "DNS lookup failed")
        }
        if (lookup.result != Lookup.SUCCESSFUL) {
            throw BridgeException(BridgeErrors.DNS_FAILED, "DNS lookup failed")
        }
        val (answers, truncated) = DnsPolicy.map(records?.toList() ?: emptyList(), config.maxRecords)
        return BridgeJson.obj(
            "name" to queryName,
            "type" to typeName,
            "records" to answers.map { it.toJson() },
            "truncated" to truncated,
        )
    }

    private fun resolverFor(timeoutMs: Int): Resolver? {
        val servers = systemServers()
        if (servers.isEmpty()) {
            // Fall back to dnsjava's platform discovery. The outer future still
            // bounds the call if the discovered configuration is unusable.
            return runCatching { ExtendedResolver() }.getOrNull()
        }
        val resolvers = servers.map { address ->
            SimpleResolver(address).apply { setTimeout(Duration.ofMillis(timeoutMs.toLong())) }
        }
        return ExtendedResolver(resolvers.toTypedArray()).apply {
            setTimeout(Duration.ofMillis(timeoutMs.toLong()))
        }
    }

    private fun systemServers(): List<InetSocketAddress> {
        return try {
            val manager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return emptyList()
            val network = manager.activeNetwork ?: return emptyList()
            val properties = manager.getLinkProperties(network) ?: return emptyList()
            properties.dnsServers.map { InetSocketAddress(it, 53) }
        } catch (_: SecurityException) {
            emptyList()
        } catch (_: RuntimeException) {
            emptyList()
        }
    }

    fun close() {
        executor.shutdownNow()
    }
}

/** Bridge adapter for `dns` (`lookup`). */
class DnsHandler(private val port: DnsPort) : AsyncPortHandler("dns") {
    override fun handle(op: String, params: Map<String, Any?>): Any? {
        if (op != "lookup") {
            throw BridgeException(BridgeErrors.CAPABILITY_DISABLED, "unsupported dns operation")
        }
        val name = BridgeJson.string(params["name"])
            ?: throw BridgeException(BridgeErrors.DNS_FAILED, "name is required")
        return port.lookup(name, BridgeJson.string(params["type"]), BridgeJson.int(params["timeoutMs"]))
    }

    override fun onClosed() {
        port.close()
    }
}
