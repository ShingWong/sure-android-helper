// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeJsonTest {
    @Test
    fun parsesObjectsArraysNumbersAndLiterals() {
        val value = BridgeJson.parse(
            """{"a":1,"b":[true,false,null,"x"],"c":{"d":-2.5,"e":1e3}}""",
        )
        val map = BridgeJson.requireObject(value)
        assertEquals(1L, map["a"])
        assertEquals(listOf(true, false, null, "x"), map["b"])
        val nested = BridgeJson.requireObject(map["c"])
        assertEquals(-2.5, nested["d"])
        assertEquals(1000.0, nested["e"])
    }

    @Test
    fun preservesEscapesAndUnicode() {
        val parsed = BridgeJson.requireObject(
            BridgeJson.parse("""{"text":"a\nb\t\"c\\d\u0041"}"""),
        )
        assertEquals("a\nb\t\"c\\dA", parsed["text"])
    }

    @Test
    fun stringifyRoundTripsUtf8AndControlCharacters() {
        val original = BridgeJson.obj(
            "text" to "hello \u0001 \n \"quoted\"",
            "count" to 42L,
            "enabled" to true,
            "nothing" to null,
            "items" to listOf("a", 1L),
        )
        val parsed = BridgeJson.requireObject(BridgeJson.parse(BridgeJson.stringify(original)))
        assertEquals(original["text"], parsed["text"])
        assertEquals(42L, parsed["count"])
        assertEquals(true, parsed["enabled"])
        assertNull(parsed["nothing"])
        assertEquals(listOf("a", 1L), parsed["items"])
    }

    @Test
    fun rejectsInvalidJson() {
        val invalid = listOf(
            "",
            "{",
            "{\"a\":1,}",
            "{\"a\":01}",
            "{\"a\":1 \"b\":2}",
            "{\"a\":1,\"a\":2}",
            "[1,]",
            "\"unterminated",
            "nul",
        )
        for (value in invalid) {
            assertThrows(value) { BridgeJson.parse(value) }
        }
    }

    @Test
    fun rejectsExcessiveNesting() {
        val deep = "[".repeat(100) + "]".repeat(100)
        assertThrows(deep) { BridgeJson.parse(deep) }
    }

    @Test
    fun numericHelpersDoNotCoerceFractionsOrHugeValues() {
        assertEquals(3L, BridgeJson.long(3.0))
        assertNull(BridgeJson.long(3.5))
        assertNull(BridgeJson.long(1e30))
        assertEquals(7, BridgeJson.int(7L))
        assertFalse(BridgeJson.bool("true") ?: false)
    }

    private fun assertThrows(label: String, block: () -> Unit) {
        try {
            block()
        } catch (_: IllegalArgumentException) {
            return
        }
        throw AssertionError("expected rejection for $label")
    }
}
