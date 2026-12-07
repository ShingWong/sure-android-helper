// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.xbill.DNS.DClass
import org.xbill.DNS.Name
import org.xbill.DNS.Record
import org.xbill.DNS.Type

class DnsPolicyTest {
    private val origin = Name.fromString("example.com.")

    private fun record(type: Int, rdata: String): Record =
        Record.fromString(origin, type, DClass.IN, 60, rdata, origin)

    @Test
    fun namesAllowServiceLabelsAndRejectMalformedInput() {
        assertEquals(
            "_service._tcp.example.com",
            DnsPolicy.requireName("_service._tcp.example.com."),
        )
        for (bad in listOf("", ".", "bad name", "a..b", "x".repeat(64) + ".example.com")) {
            try {
                DnsPolicy.requireName(bad)
                fail("accepted $bad")
            } catch (error: BridgeException) {
                assertEquals(BridgeErrors.DNS_FAILED, error.code)
            }
        }
    }

    @Test
    fun typesAreLimitedToTheSupportedSet() {
        assertEquals("MX", DnsPolicy.requireType("mx").first)
        assertEquals(Type.SRV, DnsPolicy.requireType("SRV").second)
        assertEquals(Type.A, DnsPolicy.requireType(null).second)
        try {
            DnsPolicy.requireType("CNAME")
            fail("accepted an unsupported type")
        } catch (error: BridgeException) {
            assertEquals(BridgeErrors.DNS_FAILED, error.code)
        }
    }

    @Test
    fun mapsNeutralRecordsIntoTheWireShape() {
        val records = listOf(
            record(Type.AAAA, "2001:db8::1"),
            record(Type.MX, "10 mail.example.com."),
            record(Type.SRV, "0 5 587 target.example.com."),
            record(Type.TXT, "\"neutral\" \"fixture\""),
        )
        val (answers, truncated) = DnsPolicy.map(records, 32)
        assertEquals(4, answers.size)
        assertEquals("AAAA", answers[0].type)
        assertEquals("2001:db8:0:0:0:0:0:1", answers[0].value)
        assertEquals("MX", answers[1].type)
        assertEquals("mail.example.com", answers[1].value)
        assertEquals(10, answers[1].priority)
        assertEquals("SRV", answers[2].type)
        assertEquals(587, answers[2].port)
        assertEquals(5, answers[2].weight)
        assertEquals("TXT", answers[3].type)
        assertEquals("neutralfixture", answers[3].value)
        assertEquals(false, truncated)
    }

    @Test
    fun answersAreCapped() {
        val records = listOf(
            record(Type.MX, "10 one.example.com."),
            record(Type.MX, "20 two.example.com."),
        )
        val (answers, truncated) = DnsPolicy.map(records, 1)
        assertEquals(1, answers.size)
        assertTrue(truncated)
    }

    @Test
    fun configRejectsAnOuterTimeoutBelowTheDefault() {
        try {
            DnsConfig(defaultTimeoutMs = 5_000, maxTimeoutMs = 1_000)
            fail("accepted an inverted timeout bound")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
