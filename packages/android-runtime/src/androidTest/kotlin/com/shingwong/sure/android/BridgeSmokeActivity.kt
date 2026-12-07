// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import android.webkit.WebView

/** Instrumentation host for the real WebView/asset-loader/bridge smoke test. */
class BridgeSmokeActivity : SureWebViewActivity() {
    @Volatile
    var echoText: String? = null
        private set

    override fun startUrl(): String = ASSET_BASE + "smoke/index.html"

    override fun bridgeHandlers(): Map<String, BridgeHandler> = mapOf(
        "echo" to object : BridgeHandler {
            override fun handle(op: String, params: Map<String, Any?>): Any? {
                if (op != "ping") {
                    throw BridgeException(BridgeErrors.CAPABILITY_DISABLED, "unsupported echo op")
                }
                val text = BridgeJson.string(params["text"]) ?: ""
                echoText = text
                return BridgeJson.obj("text" to text, "length" to text.length)
            }
        },
    )

    fun testWebView(): WebView? = webView

    fun testRouter(): BridgeRouter? = bridgeRouter
}
