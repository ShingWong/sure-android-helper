// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import java.net.URI

/**
 * Strict origin and URL policy. Pure JVM code so the security rules can be
 * tested without an emulator.
 */
object BridgeOriginPolicy {
    const val ASSET_HOST = "appassets.androidplatform.net"
    const val ASSET_ORIGIN = "https://$ASSET_HOST"

    private val blockedSchemes = setOf("javascript", "file", "content", "intent", "data", "blob")

    fun isAllowed(origin: String?, allowedOrigin: String = ASSET_ORIGIN): Boolean {
        if (origin == null) return false
        val parsed = parseOrigin(origin) ?: return false
        val allowed = parseOrigin(allowedOrigin) ?: return false
        return parsed.scheme.lowercase() == allowed.scheme.lowercase() &&
            parsed.host.lowercase() == allowed.host.lowercase() &&
            parsed.port == allowed.port
    }

    fun isAllowedAssetUrl(url: String?): Boolean {
        if (url == null) return false
        val parsed = parse(url) ?: return false
        return parsed.scheme.equals("https", ignoreCase = true) &&
            parsed.host.equals(ASSET_HOST, ignoreCase = true) &&
            parsed.port == -1
    }

    fun isExternalHttpUrl(url: String?): Boolean {
        if (url == null) return false
        val parsed = parse(url) ?: return false
        return (parsed.scheme == "http" || parsed.scheme == "https") &&
            !parsed.host.isNullOrEmpty() &&
            parsed.userInfo.isNullOrEmpty()
    }

    fun isBlockedScheme(url: String?): Boolean {
        if (url == null) return false
        val scheme = url.substringBefore(':', missingDelimiterValue = "").lowercase()
        return scheme in blockedSchemes
    }

    private fun parse(value: String): URI? {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return null
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return null
        }
        if (uri.scheme == null || uri.host == null) return null
        return uri
    }

    private fun parseOrigin(value: String): URI? {
        val uri = parse(value) ?: return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        if (!uri.rawPath.isNullOrEmpty() && uri.rawPath != "/") return null
        if (uri.rawQuery != null || uri.rawFragment != null) return null
        return uri
    }
}
