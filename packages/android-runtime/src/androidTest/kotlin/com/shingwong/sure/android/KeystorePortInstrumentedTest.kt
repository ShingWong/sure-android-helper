// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyStore
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Android Keystore round-trip with neutral synthetic values. */
@RunWith(AndroidJUnit4::class)
class KeystorePortInstrumentedTest {
    private lateinit var port: KeystorePort
    private val created = ArrayList<String>()

    @Before
    fun setUp() {
        port = KeystorePort(InstrumentationRegistry.getInstrumentation().targetContext)
    }

    @After
    fun tearDown() {
        for (name in created) port.delete(name)
        port.closeAllForTest()
    }

    private fun name(): String = "test-${UUID.randomUUID()}".also { created.add(it) }

    @Test
    fun roundTripsOpaqueBytesAndDeletes() {
        val key = name()
        val value = byteArrayOf(0, 1, 2, 3, 127, -1, 42)
        assertNull(port.get(key))
        port.set(key, value)
        assertArrayEquals(value, port.get(key))
        assertTrue(port.delete(key))
        assertNull(port.get(key))
        assertFalse(port.delete(key))
    }

    @Test
    fun rejectsOversizedValuesAndUnsafeNames() {
        try {
            port.set(name(), ByteArray(KeystorePolicy.MAX_VALUE_BYTES + 1))
            fail("accepted an oversized value")
        } catch (error: BridgeException) {
            assertTrue(error.code == BridgeErrors.KEYSTORE)
        }
        try {
            port.set("../escape", byteArrayOf(1))
            fail("accepted a traversal name")
        } catch (error: BridgeException) {
            assertTrue(error.code == BridgeErrors.KEYSTORE)
        }
    }

    @Test
    fun keyIsNonExportableAndClearRemovesIt() {
        val key = name()
        port.set(key, "neutral-value".toByteArray())
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertTrue(store.containsAlias(KeystorePolicy.KEY_ALIAS))
        val secret = store.getKey(KeystorePolicy.KEY_ALIAS, null) as? javax.crypto.SecretKey
        assertNotNull(secret)
        assertNull(secret?.encoded)
        port.clear()
        assertFalse(store.containsAlias(KeystorePolicy.KEY_ALIAS))
        assertNull(port.get(key))
        // A fresh key is created on the next write.
        port.set(key, byteArrayOf(9))
        assertArrayEquals(byteArrayOf(9), port.get(key))
    }
}

/** Test-only cleanup helper; production callers use [KeystorePort.clear]. */
internal fun KeystorePort.closeAllForTest() {
    // The store has no long-lived handles; clear is the only reset.
    clear()
}
