// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class BridgeSmokeTest {
    @Test
    fun assetLoaderServesTheHardenedPageAndCspBlocksEval() {
        ActivityScenario.launch(BridgeSmokeActivity::class.java).use { scenario ->
            assertEquals("DONE:smoke-echo", waitForTitle(scenario, "DONE:smoke-echo"))
            assertEquals("DONE", evaluateString(scenario, "document.getElementById('status').textContent"))
            val smoke = JSONObject(evaluateString(scenario, "JSON.stringify(window.__sureSmoke)"))
            assertTrue("inline eval must be blocked by CSP", smoke.getBoolean("cspEvalBlocked"))
            assertTrue("bridge object must be injected", smoke.getBoolean("bridge"))
            assertTrue("handshake must complete", smoke.getBoolean("hello"))
            assertEquals("smoke-echo", smoke.getString("echo"))
            assertTrue(smoke.has("webviewVersion"))
            assertTrue(smoke.has("binarySupported"))
        }
    }

    @Test
    fun bridgeEchoReachesTheNativeHandler() {
        ActivityScenario.launch(BridgeSmokeActivity::class.java).use { scenario ->
            waitForTitle(scenario, "DONE:smoke-echo")
            scenario.onActivity { activity ->
                assertEquals("smoke-echo", activity.echoText)
            }
        }
    }

    @Test
    fun originDenialDoesNotDispatchToTheHandler() {
        ActivityScenario.launch(BridgeSmokeActivity::class.java).use { scenario ->
            waitForTitle(scenario, "DONE:smoke-echo")
            val sink = RecordingSink()
            scenario.onActivity { activity ->
                val router = checkNotNull(activity.testRouter()) { "bridge router missing" }
                val envelope = BridgeJson.stringify(
                    BridgeJson.obj(
                        "id" to 99L,
                        "port" to "echo",
                        "op" to "ping",
                        "params" to BridgeJson.obj("text" to "evil"),
                    ),
                )
                router.handleInbound("https://evil.example", true, envelope, null, sink)
                assertEquals("smoke-echo", activity.echoText)
            }
            assertEquals(1, sink.texts.size)
            val response = JSONObject(sink.texts.last())
            assertFalse(response.getBoolean("ok"))
            assertEquals(BridgeErrors.ORIGIN_DENIED, response.getString("code"))
        }
    }

    @Test
    fun rendererDeathTearsDownAndReloads() {
        assertTrue(
            "renderer termination feature is required for this smoke test",
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_VIEW_RENDERER_TERMINATE),
        )
        ActivityScenario.launch(BridgeSmokeActivity::class.java).use { scenario ->
            waitForTitle(scenario, "DONE:smoke-echo")
            var terminated = false
            scenario.onActivity { activity ->
                val web = checkNotNull(activity.testWebView()) { "webview missing" }
                val renderer = checkNotNull(WebViewCompat.getWebViewRenderProcess(web)) { "renderer missing" }
                terminated = renderer.terminate()
            }
            assertTrue("renderer termination request failed", terminated)
            assertTrue(
                "renderer death was not observed",
                waitFor(scenario, 15_000) { it.rendererRecoveryCount > 0 },
            )
            scenario.onActivity { activity ->
                assertNull("dead WebView must be removed", activity.testWebView())
                assertNotNull("renderer flag must be recorded", activity.lastRendererGoneCrashed)
                activity.reloadWebView()
            }
            assertEquals("DONE:smoke-echo", waitForTitle(scenario, "DONE:smoke-echo"))
        }
    }

    private fun waitForTitle(
        scenario: ActivityScenario<BridgeSmokeActivity>,
        expected: String,
        timeoutMs: Long = 20_000,
    ): String {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        var last = ""
        while (SystemClock.uptimeMillis() < deadline) {
            last = evaluateString(scenario, "document.title")
            if (last == expected) return last
            SystemClock.sleep(100)
        }
        fail("title did not become '$expected'; last value was '$last'")
        return last
    }

    private fun waitFor(
        scenario: ActivityScenario<BridgeSmokeActivity>,
        timeoutMs: Long,
        predicate: (BridgeSmokeActivity) -> Boolean,
    ): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            var matched = false
            scenario.onActivity { activity -> matched = predicate(activity) }
            if (matched) return true
            SystemClock.sleep(100)
        }
        return false
    }

    private fun evaluateString(
        scenario: ActivityScenario<BridgeSmokeActivity>,
        script: String,
    ): String {
        val latch = CountDownLatch(1)
        val holder = arrayOf("")
        scenario.onActivity { activity ->
            val web = activity.testWebView()
            if (web == null) {
                latch.countDown()
            } else {
                web.evaluateJavascript(script) { value ->
                    holder[0] = value ?: "null"
                    latch.countDown()
                }
            }
        }
        if (!latch.await(10, TimeUnit.SECONDS)) fail("JavaScript evaluation timed out")
        val raw = holder[0]
        return try {
            JSONTokener(raw).nextValue() as? String ?: raw
        } catch (_: Exception) {
            raw
        }
    }

    private class RecordingSink : BridgeSink {
        val texts = ArrayList<String>()
        val binaries = ArrayList<ByteArray>()
        override val isClosed: Boolean = false

        override fun postText(text: String) {
            texts.add(text)
        }

        override fun postBinary(bytes: ByteArray) {
            binaries.add(bytes.copyOf())
        }
    }
}
