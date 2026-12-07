// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GenericPortsTest {
    @Test
    fun noCapabilitiesExposeNoPorts() {
        assertTrue(GenericPorts.portNames(emptySet()).isEmpty())
    }

    @Test
    fun capabilitiesMapToTheirBridgePortNames() {
        assertEquals(setOf("tcp"), GenericPorts.portNames(setOf("tcp-tls")))
        assertEquals(setOf("lifecycle"), GenericPorts.portNames(setOf("foreground-service")))
        assertEquals(setOf("keystore", "sqlite", "http"), GenericPorts.portNames(setOf("keystore", "sqlite", "http")))
    }

    @Test
    fun allDeclaredCapabilitiesMapToSevenPorts() {
        val capabilities = setOf(
            "keystore",
            "sqlite",
            "tcp-tls",
            "dns",
            "http",
            "foreground-service",
            "updater",
        )
        assertEquals(
            setOf("keystore", "sqlite", "tcp", "dns", "http", "lifecycle", "updater"),
            GenericPorts.portNames(capabilities),
        )
    }

    @Test
    fun unknownCapabilitiesAreIgnored() {
        assertTrue(GenericPorts.portNames(setOf("unknown", "product-feature")).isEmpty())
    }
}
