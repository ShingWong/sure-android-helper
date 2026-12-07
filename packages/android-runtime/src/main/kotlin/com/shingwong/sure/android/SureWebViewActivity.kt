// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewAssetLoader
import java.io.ByteArrayInputStream

/**
 * Hardened, generic WebView shell. A consumer supplies bundled assets under
 * `assets/` and extends this activity only to register generic bridge handlers.
 *
 * Security posture (fail closed):
 * - assets are served only through [WebViewAssetLoader] on the asset origin;
 * - file/content access, mixed content, remote navigation and debugging in
 *   release builds are disabled;
 * - every response carries a strict CSP and security headers;
 * - TLS errors always cancel; non-asset requests are blocked;
 * - renderer death tears the dead WebView down and shows an explicit reload UI.
 */
open class SureWebViewActivity : Activity() {
    companion object {
        const val ASSET_HOST = BridgeOriginPolicy.ASSET_HOST
        const val ASSET_ORIGIN = BridgeOriginPolicy.ASSET_ORIGIN
        const val ASSET_BASE = "$ASSET_ORIGIN/assets/"
        const val DEFAULT_START_URL = ASSET_BASE + "index.html"

        private const val TAG = "SureWebView"

        private const val CONTENT_SECURITY_POLICY =
            "default-src 'self' 'wasm-unsafe-eval'; " +
                "script-src 'self' 'wasm-unsafe-eval'; " +
                "style-src 'self' 'unsafe-inline'; " +
                "img-src 'self' data: blob:; " +
                "font-src 'self' data:; " +
                "media-src 'self' blob:; " +
                "connect-src 'self'; " +
                "worker-src 'self' blob:; " +
                "child-src 'none'; " +
                "object-src 'none'; " +
                "base-uri 'none'; " +
                "form-action 'none'; " +
                "frame-ancestors 'none'"

        private val SECURITY_HEADERS = mapOf(
            "Content-Security-Policy" to CONTENT_SECURITY_POLICY,
            "X-Content-Type-Options" to "nosniff",
            "Referrer-Policy" to "no-referrer",
            "Cross-Origin-Opener-Policy" to "same-origin",
            "Cross-Origin-Embedder-Policy" to "require-corp",
            "Cross-Origin-Resource-Policy" to "same-origin",
            "Permissions-Policy" to "geolocation=(), camera=(), microphone=(), usb=(), payment=()",
            "Cache-Control" to "no-store",
        )
    }

    private lateinit var root: FrameLayout
    private var recoveryBanner: View? = null
    private var backCallback: Any? = null

    protected var webView: WebView? = null
        private set

    protected var bridgeRouter: BridgeRouter? = null
        private set

    var rendererRecoveryCount: Int = 0
        private set

    var lastRendererGoneCrashed: Boolean? = null
        private set

    /** Override to serve a different asset entry point. */
    protected open fun startUrl(): String = DEFAULT_START_URL

    /** The asset-loader prefix. Assets live under the APK's `assets/` directory. */
    protected open fun assetPath(): String = "/assets/"

    /** Override to change bridge limits or listener name. */
    protected open fun bridgeConfig(): BridgeConfig = BridgeConfig()

    /** Override to register generic ports or consumer plugins. */
    protected open fun bridgeHandlers(): Map<String, BridgeHandler> = emptyMap()

    /** Debug builds may attach WebView inspection; release builds never do. */
    protected open fun allowWebViewDebugging(): Boolean =
        (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        root = FrameLayout(this)
        setContentView(root)
        applyWindowInsets()

        val support = WebViewSupport.probe(this)
        if (!support.supported) {
            WebViewSupport.showUnsupported(this, support)
            return
        }
        registerBackHandling()
        showWebView()
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }
    }

    private fun showWebView() {
        if (webView != null) return
        WebView.setWebContentsDebuggingEnabled(allowWebViewDebugging())
        val web = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        harden(web)
        val loader = createAssetLoader()
        web.webViewClient = createWebViewClient(loader)
        web.webChromeClient = createWebChromeClient()
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
        root.addView(web)
        webView = web

        val support = WebViewSupport.probe(this)
        val router = BridgeRouter(
            config = bridgeConfig(),
            handlers = bridgeHandlers(),
            binarySupported = support.binarySupported,
            webViewVersion = support.webViewVersion ?: "unknown",
        )
        if (!router.install(web)) {
            teardownWebView()
            WebViewSupport.showUnsupported(this, support)
            return
        }
        bridgeRouter = router
        web.loadUrl(startUrl())
    }

    private fun harden(web: WebView) {
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            mediaPlaybackRequiresUserGesture = true
            setGeolocationEnabled(false)
            cacheMode = WebSettings.LOAD_NO_CACHE
            safeBrowsingEnabled = true
            builtInZoomControls = false
            displayZoomControls = false
            setSupportZoom(false)
        }
    }

    private fun createAssetLoader(): WebViewAssetLoader {
        val assets = WebViewAssetLoader.AssetsPathHandler(this)
        val secured = object : WebViewAssetLoader.PathHandler {
            override fun handle(path: String): WebResourceResponse? {
                val response = assets.handle(path) ?: return null
                return withSecurityHeaders(response)
            }
        }
        return WebViewAssetLoader.Builder()
            .setDomain(ASSET_HOST)
            .addPathHandler(assetPath(), secured)
            .build()
    }

    private fun withSecurityHeaders(response: WebResourceResponse): WebResourceResponse {
        val status = if (response.statusCode in 100..599) response.statusCode else 200
        val headers = response.responseHeaders.orEmpty() + SECURITY_HEADERS
        return WebResourceResponse(
            response.mimeType ?: "application/octet-stream",
            response.encoding,
            status,
            response.reasonPhrase?.takeIf { it.isNotBlank() } ?: "OK",
            headers,
            response.data ?: ByteArrayInputStream(ByteArray(0)),
        )
    }

    private fun createWebViewClient(loader: WebViewAssetLoader): WebViewClient =
        object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                val url = request.url.toString()
                if (!BridgeOriginPolicy.isAllowedAssetUrl(url)) return blockedResponse()
                return loader.shouldInterceptRequest(request.url) ?: notFoundResponse()
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                val text = url.toString()
                if (BridgeOriginPolicy.isAllowedAssetUrl(text)) return false
                if (BridgeOriginPolicy.isExternalHttpUrl(text)) {
                    openExternal(url)
                    return true
                }
                // javascript:, file:, content:, intent:, data:, blob: and any
                // other scheme never load in the privileged WebView.
                return true
            }

            override fun onReceivedSslError(
                view: WebView,
                handler: SslErrorHandler,
                error: android.net.http.SslError,
            ) {
                handler.cancel()
            }

            override fun onRenderProcessGone(
                view: WebView,
                detail: android.webkit.RenderProcessGoneDetail,
            ): Boolean {
                if (view !== webView) return true
                rendererRecoveryCount += 1
                lastRendererGoneCrashed = detail.didCrash()
                Log.w(TAG, "WebView renderer exited (crashed=${detail.didCrash()})")
                teardownWebView()
                showRecoveryBanner()
                return true
            }
        }

    private fun createWebChromeClient(): WebChromeClient =
        object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                request.deny()
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?,
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                return true
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: android.webkit.GeolocationPermissions.Callback,
            ) {
                callback.invoke(origin, false, false)
            }

            override fun onConsoleMessage(consoleMessage: android.webkit.ConsoleMessage): Boolean {
                if (allowWebViewDebugging()) {
                    // Deliberately never log the message text: it may contain
                    // product content.
                    Log.d(TAG, "console ${consoleMessage.messageLevel()} at line ${consoleMessage.lineNumber()}")
                }
                return true
            }
        }

    private fun blockedResponse(): WebResourceResponse =
        WebResourceResponse(
            "text/plain",
            "utf-8",
            403,
            "Forbidden",
            SECURITY_HEADERS,
            ByteArrayInputStream(ByteArray(0)),
        )

    private fun notFoundResponse(): WebResourceResponse =
        WebResourceResponse(
            "text/plain",
            "utf-8",
            404,
            "Not Found",
            SECURITY_HEADERS,
            ByteArrayInputStream(ByteArray(0)),
        )

    protected open fun openExternal(url: Uri) {
        if (!BridgeOriginPolicy.isExternalHttpUrl(url.toString())) return
        val intent = Intent(Intent.ACTION_VIEW, url).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, R.string.sure_webview_no_browser, Toast.LENGTH_SHORT).show()
        }
    }

    private fun teardownWebView() {
        val view = webView ?: return
        bridgeRouter?.close()
        bridgeRouter = null
        webView = null
        root.removeView(view)
        view.stopLoading()
        view.destroy()
    }

    private fun showRecoveryBanner() {
        dismissRecoveryBanner()
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(16), dp(24), dp(16))
            setBackgroundColor(0xFFFFFFFF.toInt())
        }
        column.addView(
            TextView(this).apply {
                setText(R.string.sure_webview_renderer_title)
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(0xFF111111.toInt())
            },
        )
        column.addView(
            TextView(this).apply {
                setText(R.string.sure_webview_renderer_message)
                textSize = 14f
                setTextColor(0xFF333333.toInt())
                setPadding(0, dp(8), 0, dp(12))
            },
        )
        column.addView(
            Button(this).apply {
                setText(R.string.sure_webview_reload)
                setOnClickListener { reloadWebView() }
            },
        )
        recoveryBanner = column
        root.addView(
            column,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            ),
        )
    }

    private fun dismissRecoveryBanner() {
        val banner = recoveryBanner ?: return
        root.removeView(banner)
        recoveryBanner = null
    }

    /** Recreate the shell after renderer death or reload the current page. */
    fun reloadWebView() {
        dismissRecoveryBanner()
        val current = webView
        if (current == null) {
            showWebView()
        } else {
            current.reload()
        }
    }

    private fun registerBackHandling() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerBackHandlingApi33()
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun registerBackHandlingApi33() {
        val callback = android.window.OnBackInvokedCallback { handleBack() }
        backCallback = callback
        onBackInvokedDispatcher.registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
            callback,
        )
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        handleBack()
    }

    private fun handleBack() {
        val web = webView
        if (web != null && web.canGoBack()) {
            web.goBack()
        } else {
            // Do not re-dispatch through the deprecated onBackPressed path from
            // an OnBackInvokedCallback on API 33+: it double-dispatches or
            // no-ops. This activity is the root shell, so finish it.
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        webView?.onResume()
    }

    override fun onPause() {
        webView?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        dismissRecoveryBanner()
        bridgeRouter?.close()
        bridgeRouter = null
        webView?.let { view ->
            root.removeView(view)
            view.stopLoading()
            view.destroy()
        }
        webView = null
        backCallback = null
        super.onDestroy()
    }
}
