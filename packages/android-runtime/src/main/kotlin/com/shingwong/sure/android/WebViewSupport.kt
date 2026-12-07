// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/** Runtime WebView feature-floor check and the fail-closed unsupported screen. */
object WebViewSupport {
    const val ERROR_CODE = BridgeErrors.WEBVIEW_UNSUPPORTED

    data class Info(
        val supported: Boolean,
        val binarySupported: Boolean,
        val webViewVersion: String?,
        val webViewPackage: String?,
    )

    fun isSupported(): Boolean =
        runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) }
            .getOrDefault(false)

    fun supportsBinaryMessages(): Boolean =
        runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER) }
            .getOrDefault(false)

    fun probe(context: Context): Info {
        val packageInfo = runCatching { WebViewCompat.getCurrentWebViewPackage(context) }.getOrNull()
        return Info(
            supported = isSupported(),
            binarySupported = supportsBinaryMessages(),
            webViewVersion = packageInfo?.versionName,
            webViewPackage = packageInfo?.packageName,
        )
    }

    /** Replace the activity content with an explicit unsupported-WebView screen. */
    fun showUnsupported(activity: Activity, info: Info = probe(activity)) {
        activity.setContentView(buildUnsupportedView(activity, info))
    }

    fun buildUnsupportedView(activity: Activity, info: Info): View {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()

        val background = TypedValue()
        activity.theme.resolveAttribute(android.R.attr.colorBackground, background, true)
        val backgroundPalette =
            if (background.resourceId != 0) {
                ContextCompat.getColor(activity, background.resourceId)
            } else {
                background.data
            }

        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(32), dp(24), dp(32))
            setBackgroundColor(backgroundPalette)
        }
        column.addView(
            TextView(activity).apply {
                text = activity.getString(R.string.sure_webview_unsupported_title)
                textSize = 24f
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER_HORIZONTAL
            },
        )
        column.addView(
            TextView(activity).apply {
                text = activity.getString(R.string.sure_webview_unsupported_message)
                textSize = 16f
                setPadding(0, dp(16), 0, dp(16))
            },
        )
        column.addView(
            TextView(activity).apply {
                text = activity.getString(R.string.sure_webview_unsupported_version, info.webViewVersion ?: "unknown")
                textSize = 14f
                setPadding(0, 0, 0, dp(8))
            },
        )
        column.addView(
            TextView(activity).apply {
                text = activity.getString(R.string.sure_webview_unsupported_code)
                textSize = 14f
                typeface = Typeface.MONOSPACE
                setPadding(0, 0, 0, dp(24))
            },
        )
        column.addView(
            Button(activity).apply {
                text = activity.getString(R.string.sure_webview_close)
                setOnClickListener { activity.finish() }
            },
        )
        return ScrollView(activity).apply {
            addView(column)
        }
    }
}
