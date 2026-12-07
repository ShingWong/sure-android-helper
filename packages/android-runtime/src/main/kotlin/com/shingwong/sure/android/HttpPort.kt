// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import java.io.IOException
import java.io.InputStream
import java.net.MalformedURLException
import java.net.URL
import java.util.Base64
import javax.net.ssl.HttpsURLConnection

/** Immutable bounds for a bounded HTTPS fetch. */
data class HttpConfig(
    val maxResponseBytes: Int = 1024 * 1024,
    val maxRedirects: Int = 5,
    val connectTimeoutMs: Int = 10_000,
    val readTimeoutMs: Int = 20_000,
    val maxRequestBytes: Int = 64 * 1024,
    val maxHeaders: Int = 32,
    val maxHeaderValueLength: Int = 8 * 1024,
) {
    init {
        require(maxResponseBytes in 1..(16 * 1024 * 1024)) { "maxResponseBytes is out of range" }
        require(maxRedirects in 0..20) { "maxRedirects is out of range" }
        require(connectTimeoutMs in 1..120_000) { "connectTimeoutMs is out of range" }
        require(readTimeoutMs in 1..300_000) { "readTimeoutMs is out of range" }
        require(maxRequestBytes in 0..(1024 * 1024)) { "maxRequestBytes is out of range" }
        require(maxHeaders in 1..128) { "maxHeaders is out of range" }
        require(maxHeaderValueLength in 1..(64 * 1024)) { "maxHeaderValueLength is out of range" }
    }
}

/** Pure request policy shared by the JVM tests and the Android port. */
object HttpPolicy {
    private val ALLOWED_METHODS = setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE")
    private val FORBIDDEN_HEADERS = setOf(
        "host",
        "content-length",
        "connection",
        "transfer-encoding",
        "upgrade",
        "proxy-connection",
        "trailer",
    )

    fun requireHttpsUrl(value: String): URL {
        val url = try {
            URL(value)
        } catch (_: MalformedURLException) {
            throw BridgeException(BridgeErrors.HTTP_FAILED, "url is invalid")
        }
        if (url.protocol.lowercase() != "https") {
            throw BridgeException(BridgeErrors.HTTP_FAILED, "only https URLs are supported")
        }
        if (url.userInfo != null || url.host.isNullOrEmpty()) {
            throw BridgeException(BridgeErrors.HTTP_FAILED, "url is not acceptable")
        }
        return url
    }

    fun requireMethod(value: String?): String {
        val method = (value ?: "GET").uppercase()
        if (method !in ALLOWED_METHODS) {
            throw BridgeException(BridgeErrors.HTTP_FAILED, "method is not supported")
        }
        return method
    }

    fun resolveRedirect(current: URL, location: String): URL {
        val next = try {
            URL(current, location)
        } catch (_: MalformedURLException) {
            throw BridgeException(BridgeErrors.HTTP_FAILED, "redirect target is invalid")
        }
        if (next.protocol.lowercase() != "https" || next.userInfo != null) {
            throw BridgeException(BridgeErrors.HTTP_FAILED, "redirect must stay on https")
        }
        return next
    }

    fun sanitizeHeaders(headers: Map<String, String>?, config: HttpConfig): Map<String, String> {
        if (headers == null) return emptyMap()
        if (headers.size > config.maxHeaders) {
            throw BridgeException(BridgeErrors.HTTP_FAILED, "too many request headers")
        }
        val out = LinkedHashMap<String, String>()
        for ((name, value) in headers) {
            val lower = name.lowercase()
            if (lower.isEmpty() || lower in FORBIDDEN_HEADERS) continue
            if (name.any { it == '\r' || it == '\n' || it == ':' } || value.any { it == '\r' || it == '\n' }) {
                throw BridgeException(BridgeErrors.HTTP_FAILED, "request header is invalid")
            }
            if (name.length > 128 || value.length > config.maxHeaderValueLength) {
                throw BridgeException(BridgeErrors.HTTP_FAILED, "request header is too large")
            }
            out[name] = value
        }
        return out
    }

    fun decodeBody(encoded: String?, config: HttpConfig): ByteArray? {
        if (encoded == null) return null
        val bytes = try {
            Base64.getDecoder().decode(encoded)
        } catch (_: IllegalArgumentException) {
            throw BridgeException(BridgeErrors.HTTP_FAILED, "request body is not valid base64")
        }
        if (bytes.size > config.maxRequestBytes) {
            throw BridgeException(BridgeErrors.HTTP_FAILED, "request body exceeds the byte cap")
        }
        return bytes
    }

    /** Reads at most [maxBytes]; the returned flag says whether more remained. */
    fun readBounded(input: InputStream, maxBytes: Int): Pair<ByteArray, Boolean> {
        val buffer = ByteArray(8 * 1024)
        val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 8 * 1024))
        var total = 0
        while (total < maxBytes) {
            val read = input.read(buffer, 0, minOf(buffer.size, maxBytes - total))
            if (read < 0) return out.toByteArray() to false
            out.write(buffer, 0, read)
            total += read
        }
        val extra = input.read()
        return out.toByteArray() to (extra >= 0)
    }
}

/**
 * Bounded HTTPS-only fetch.
 *
 * The port refuses cleartext, userinfo, non-HTTPS redirects, oversized bodies,
 * and oversized request headers. TLS uses the platform trust store with the
 * default hostname verifier; there is no trust-all or error bypass. Credentials
 * and header values are never logged.
 */
class HttpPort(private val config: HttpConfig = HttpConfig()) {
    fun fetch(params: Map<String, Any?>): Map<String, Any?> {
        val initial = HttpPolicy.requireHttpsUrl(
            BridgeJson.string(params["url"])
                ?: throw BridgeException(BridgeErrors.HTTP_FAILED, "url is required"),
        )
        val method = HttpPolicy.requireMethod(BridgeJson.string(params["method"]))
        val headers = HttpPolicy.sanitizeHeaders(
            BridgeJson.asObject(params["headers"])?.mapValues { (_, value) ->
                BridgeJson.string(value) ?: throw BridgeException(BridgeErrors.HTTP_FAILED, "header value is invalid")
            },
            config,
        )
        val body = HttpPolicy.decodeBody(BridgeJson.string(params["bodyBase64"]), config)
        val redirectMode = (BridgeJson.string(params["redirect"]) ?: "follow").lowercase()
        if (redirectMode !in setOf("follow", "manual", "error")) {
            throw BridgeException(BridgeErrors.HTTP_FAILED, "redirect mode is invalid")
        }
        val maxBytes = (BridgeJson.int(params["maxBytes"]) ?: config.maxResponseBytes)
            .coerceIn(1, config.maxResponseBytes)
        val timeout = (BridgeJson.int(params["timeoutMs"]) ?: config.readTimeoutMs)
            .coerceIn(1, 300_000)

        var url = initial
        var redirects = 0
        while (true) {
            val connection = (url.openConnection() as? HttpsURLConnection)
                ?: throw BridgeException(BridgeErrors.HTTP_FAILED, "https connection is unavailable")
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = timeout
                connection.readTimeout = timeout
                connection.requestMethod = method
                connection.hostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
                for ((name, value) in headers) connection.setRequestProperty(name, value)
                if (body != null) {
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(body.size)
                    connection.outputStream.use { it.write(body) }
                }
                val status = connection.responseCode
                if (status in 300..399 && redirectMode == "follow") {
                    val location = connection.getHeaderField("Location")
                        ?: throw BridgeException(BridgeErrors.HTTP_FAILED, "redirect has no location")
                    if (redirects >= config.maxRedirects) {
                        throw BridgeException(BridgeErrors.HTTP_FAILED, "too many redirects")
                    }
                    redirects += 1
                    url = HttpPolicy.resolveRedirect(url, location)
                    continue
                }
                if (status in 300..399 && redirectMode == "error") {
                    throw BridgeException(BridgeErrors.HTTP_FAILED, "redirect is not allowed")
                }
                val stream = if (status >= 400) connection.errorStream else connection.inputStream
                val (responseBody, truncated) = if (stream == null) {
                    ByteArray(0) to false
                } else {
                    stream.use { HttpPolicy.readBounded(it, maxBytes) }
                }
                return BridgeJson.obj(
                    "status" to status,
                    "headers" to responseHeaders(connection),
                    "bodyBase64" to Base64.getEncoder().encodeToString(responseBody),
                    "truncated" to truncated,
                    "url" to url.toString(),
                )
            } catch (error: BridgeException) {
                throw error
            } catch (error: IOException) {
                throw BridgeException(BridgeErrors.HTTP_FAILED, "https request failed", error)
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun responseHeaders(connection: HttpsURLConnection): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var count = 0
        for ((rawName, values) in connection.headerFields) {
            if (rawName == null || values == null || values.isEmpty()) continue
            if (count >= config.maxHeaders) break
            val value = values.first()
            if (value.length > config.maxHeaderValueLength) continue
            out[rawName.lowercase()] = value
            count += 1
        }
        return out
    }
}

/** Bridge adapter for `http` (`fetch`). */
class HttpHandler(private val port: HttpPort = HttpPort()) : AsyncPortHandler("http") {
    override fun handle(op: String, params: Map<String, Any?>): Any? {
        if (op != "fetch") {
            throw BridgeException(BridgeErrors.CAPABILITY_DISABLED, "unsupported http operation")
        }
        return port.fetch(params)
    }
}
