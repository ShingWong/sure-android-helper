// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import java.security.UnrecoverableKeyException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class KeystorePolicyTest {
    @Test
    fun namesRejectTraversalAndSeparators() {
        assertEquals("account-1", KeystorePolicy.requireName("account-1"))
        assertEquals("a.b_c", KeystorePolicy.requireName("a.b_c"))
        for (bad in listOf("", ".", "..", "../x", "a/b", "a b", "-leading", "x".repeat(129))) {
            try {
                KeystorePolicy.requireName(bad)
                fail("accepted name $bad")
            } catch (error: BridgeException) {
                assertEquals(BridgeErrors.KEYSTORE, error.code)
            }
        }
    }

    @Test
    fun valuesAreCapped() {
        KeystorePolicy.requireValue(ByteArray(KeystorePolicy.MAX_VALUE_BYTES))
        try {
            KeystorePolicy.requireValue(ByteArray(KeystorePolicy.MAX_VALUE_BYTES + 1))
            fail("accepted an oversized secret")
        } catch (error: BridgeException) {
            assertEquals(BridgeErrors.KEYSTORE, error.code)
        }
    }

    @Test
    fun capacityRejectsOnlyNewEntries() {
        KeystorePolicy.requireCapacity(KeystorePolicy.MAX_ENTRIES - 1, isNewEntry = true)
        KeystorePolicy.requireCapacity(KeystorePolicy.MAX_ENTRIES, isNewEntry = false)
        try {
            KeystorePolicy.requireCapacity(KeystorePolicy.MAX_ENTRIES, isNewEntry = true)
            fail("accepted an entry beyond the cap")
        } catch (error: BridgeException) {
            assertEquals(BridgeErrors.KEYSTORE, error.code)
        }
    }

    @Test
    fun envelopeRoundTripsAndRejectsCorruption() {
        val iv = ByteArray(KeystorePolicy.IV_BYTES) { it.toByte() }
        val ciphertext = ByteArray(32) { (it + 1).toByte() }
        val envelope = KeystorePolicy.encodeEnvelope(iv, ciphertext)
        val (decodedIv, decodedCiphertext) = KeystorePolicy.decodeEnvelope(envelope)
        assertArrayEquals(iv, decodedIv)
        assertArrayEquals(ciphertext, decodedCiphertext)

        try {
            KeystorePolicy.decodeEnvelope(envelope.copyOf(4))
            fail("accepted a truncated envelope")
        } catch (error: BridgeException) {
            assertEquals(BridgeErrors.KEYSTORE, error.code)
        }
        val wrongVersion = envelope.copyOf()
        wrongVersion[0] = 9
        try {
            KeystorePolicy.decodeEnvelope(wrongVersion)
            fail("accepted an unknown envelope version")
        } catch (error: BridgeException) {
            assertEquals(BridgeErrors.KEYSTORE, error.code)
        }
    }

    @Test
    fun unreadableKeysAreTreatedAsInvalidated() {
        assertTrue(KeystorePolicy.isKeyInvalidated(UnrecoverableKeyException("gone")))
        assertFalse(KeystorePolicy.isKeyInvalidated(IllegalStateException("other")))
    }
}
