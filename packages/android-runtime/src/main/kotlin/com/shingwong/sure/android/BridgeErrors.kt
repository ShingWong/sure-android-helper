// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

/**
 * Stable public `E_ANDROID_*` codes. The M1b ports add their own codes; M1a
 * additions are documented in `docs/design.md`.
 */
object BridgeErrors {
    const val WEBVIEW_UNSUPPORTED = "E_ANDROID_WEBVIEW_UNSUPPORTED"
    const val ORIGIN_DENIED = "E_ANDROID_ORIGIN_DENIED"
    const val CAPABILITY_DISABLED = "E_ANDROID_CAPABILITY_DISABLED"
    const val BRIDGE_CLOSED = "E_ANDROID_BRIDGE_CLOSED"
    const val FRAME_TOO_LARGE = "E_ANDROID_FRAME_TOO_LARGE"
    const val BRIDGE_PROTOCOL = "E_ANDROID_BRIDGE_PROTOCOL"
    const val BRIDGE_TIMEOUT = "E_ANDROID_BRIDGE_TIMEOUT"
    const val BRIDGE_CANCELLED = "E_ANDROID_BRIDGE_CANCELLED"
    const val UNEXPECTED = "E_ANDROID_INTERNAL"
    const val TCP_CONNECT = "E_ANDROID_TCP_CONNECT"
    const val TLS_VERIFY = "E_ANDROID_TLS_VERIFY"
    const val TCP_CLOSED = "E_ANDROID_TCP_CLOSED"
    const val DNS_FAILED = "E_ANDROID_DNS_FAILED"
    const val HTTP_FAILED = "E_ANDROID_HTTP_FAILED"
    const val KEYSTORE = "E_ANDROID_KEYSTORE"
    const val SQLITE = "E_ANDROID_SQLITE"
    const val UPDATE_HASH = "E_ANDROID_UPDATE_HASH"
    const val UPDATE_SIGNER = "E_ANDROID_UPDATE_SIGNER"
    const val UPDATE_VERSION = "E_ANDROID_UPDATE_VERSION"
    const val INSTALL_PERMISSION = "E_ANDROID_INSTALL_PERMISSION"
    const val MANIFEST_INVALID = "E_ANDROID_MANIFEST_INVALID"
    const val FOREGROUND = "E_ANDROID_FOREGROUND"
}

/** Carries a stable public code from a handler or a framing failure. */
class BridgeException(
    val code: String,
    override val message: String,
    cause: Throwable? = null,
) : Exception(message, cause)
