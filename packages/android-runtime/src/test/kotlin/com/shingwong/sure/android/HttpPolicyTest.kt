// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class HttpPolicyTest {
    @Test
    fun onlyHttpsWithoutUserinfoIsAccepted() {
        assertEquals("https://example.com/path", HttpPolicy.requireHttpsUrl("https://example.com/path").toString())
        val userinfo = "https://" + "user" + ":" + "pass" + "@example.com"
        for (bad in listOf("http://example.com", userinfo, "file:///tmp/x")) {
            try {
                HttpPolicy.requireHttpsUrl(bad)
                fail("accepted $bad")
            } catch (error: BridgeException) {
                assertEquals(BridgeErrors.HTTP_FAILED, error.code)
            }
        }
    }

    @Test
    fun redirectsMustStayOnHttps() {
        val current = HttpPolicy.requireHttpsUrl("https://example.com/a/b")
        assertEquals("https://example.com/c", HttpPolicy.resolveRedirect(current, "/c").toString())
        assertEquals(
            "https://cdn.example.com/x",
            HttpPolicy.resolveRedirect(current, "https://cdn.example.com/x").toString(),
        )
        try {
            HttpPolicy.resolveRedirect(current, "http://example.com/c")
            fail("accepted a cleartext redirect")
        } catch (error: BridgeException) {
            assertEquals(BridgeErrors.HTTP_FAILED, error.code)
        }
    }

    @Test
    fun forbiddenAndInjectedHeadersAreDroppedOrRejected() {
        val config = HttpConfig()
        val clean = HttpPolicy.sanitizeHeaders(
            mapOf("Accept" to "text/plain", "Host" to "evil.example", "Content-Length" to "10"),
            config,
        )
        assertEquals(mapOf("Accept" to "text/plain"), clean)
        try {
            HttpPolicy.sanitizeHeaders(mapOf("X-Test" to "a\r\nInjected: 1"), config)
            fail("accepted a header injection")
        } catch (error: BridgeException) {
            assertEquals(BridgeErrors.HTTP_FAILED, error.code)
        }
    }

    @Test
    fun requestBodiesAreDecodedAndCapped() {
        val config = HttpConfig(maxRequestBytes = 4)
        val decoded = HttpPolicy.decodeBody("AAECAw==", config)
        assertEquals(4, decoded?.size)
        assertNull(HttpPolicy.decodeBody(null, config))
        try {
            HttpPolicy.decodeBody("AAECAwQ=", config)
            fail("accepted an oversized request body")
        } catch (error: BridgeException) {
            assertEquals(BridgeErrors.HTTP_FAILED, error.code)
        }
        try {
            HttpPolicy.decodeBody("not base64!", config)
            fail("accepted invalid base64")
        } catch (error: BridgeException) {
            assertEquals(BridgeErrors.HTTP_FAILED, error.code)
        }
    }

    @Test
    fun responseBodyStopsAtTheCapAndReportsTruncation() {
        val (body, truncated) = HttpPolicy.readBounded(ByteArrayInputStream(ByteArray(10) { it.toByte() }), 4)
        assertEquals(4, body.size)
        assertTrue(truncated)
        val (complete, notTruncated) = HttpPolicy.readBounded(ByteArrayInputStream(ByteArray(4)), 4)
        assertEquals(4, complete.size)
        assertFalse(notTruncated)
    }
}
