// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ApkUpdaterTest {
    private val digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    @Test
    fun parsesTheCanonicalManifest() {
        val manifest = UpdateManifestParser.parse(
            """
            {
              "versionCode": 42,
              "versionName": "1.2.3",
              "url": "https://example.com/app.apk",
              "sha256": "$digest",
              "sizeBytes": 2048,
              "signerSha256": "${"ab".repeat(32)}"
            }
            """.trimIndent(),
        )
        assertEquals(42L, manifest.versionCode)
        assertEquals("1.2.3", manifest.versionName)
        assertEquals("https://example.com/app.apk", manifest.url)
        assertEquals(digest, manifest.sha256)
        assertEquals(2048L, manifest.sizeBytes)
        assertEquals("ab".repeat(32), manifest.signerSha256)
    }

    @Test
    fun parsesTheSureApkNestedManifest() {
        val manifest = UpdateManifestParser.parse(
            """
            {
              "version": "1.2.3",
              "released": "2026-12-07T00:00:00Z",
              "assets": {
                "android-apk": {
                  "url": "https://example.com/app.apk",
                  "sha256": "$digest",
                  "size": 2048,
                  "build": "3e8",
                  "builtAt": "2026-12-07T00:00:00Z",
                  "versionCode": 1000,
                  "versionName": "1.2.3",
                  "minSdk": 29,
                  "targetSdk": 36,
                  "abi": ["arm64-v8a"],
                  "signerSha256": "${"ab".repeat(32)}"
                }
              }
            }
            """.trimIndent(),
        )
        assertEquals(1000L, manifest.versionCode)
        assertEquals("1.2.3", manifest.versionName)
        assertEquals("https://example.com/app.apk", manifest.url)
        assertEquals(digest, manifest.sha256)
        assertEquals(2048L, manifest.sizeBytes)
        assertEquals("ab".repeat(32), manifest.signerSha256)
    }

    @Test
    fun nestedManifestFallsBackToTheRootVersionName() {
        val manifest = UpdateManifestParser.parse(
            """
            {
              "version": "9.9.9",
              "assets": {
                "android-apk": {
                  "url": "https://example.com/app.apk",
                  "sha256": "$digest",
                  "versionCode": 9
                }
              }
            }
            """.trimIndent(),
        )
        assertEquals("9.9.9", manifest.versionName)
        assertNull(manifest.sizeBytes)
        assertNull(manifest.signerSha256)
    }

    @Test
    fun parsesTheExactFixtureEmittedByTheSureApkCli() {
        val text = checkNotNull(javaClass.getResource("/sure-apk-latest.json")).readText()
        val manifest = UpdateManifestParser.parse(text)
        assertEquals(1000L, manifest.versionCode)
        assertEquals("0.1.0", manifest.versionName)
        assertEquals("https://example.com/app.apk", manifest.url)
        assertEquals(8_718_262L, manifest.sizeBytes)
        assertEquals("59a89eae19cc05ab8aaa078c2cef60e286268d1a1f9190b222ab84e13264637e", manifest.signerSha256)
    }

    @Test
    fun acceptsDocumentedAliases() {
        val manifest = UpdateManifestParser.parse(
            """{"versionCode":7,"apkUrl":"https://example.com/a.apk","apkSha256":"$digest","size":9}""",
        )
        assertEquals(7L, manifest.versionCode)
        assertEquals("https://example.com/a.apk", manifest.url)
        assertEquals(9L, manifest.sizeBytes)
        assertNull(manifest.versionName)
        assertNull(manifest.signerSha256)
    }

    @Test
    fun rejectsUnsafeOrIncompleteManifests() {
        val cases = listOf(
            "{}",
            """{"versionCode":1,"url":"http://example.com/a.apk","sha256":"$digest"}""",
            """{"versionCode":1,"url":"https://example.com/a.apk"}""",
            """{"versionCode":1,"url":"https://example.com/a.apk","sha256":"short"}""",
            """{"versionCode":0,"url":"https://example.com/a.apk","sha256":"$digest"}""",
            """{"versionCode":1,"url":"https://example.com/a.apk","sha256":"$digest","sizeBytes":-1}""",
            "not json",
        )
        for (text in cases) {
            try {
                UpdateManifestParser.parse(text)
                fail("accepted $text")
            } catch (error: BridgeException) {
                assertEquals(BridgeErrors.MANIFEST_INVALID, error.code)
            }
        }
    }

    @Test
    fun versionGateIsStrictlyMonotonic() {
        UpdatePolicy.requireMonotonic(currentVersionCode = 5, candidateVersionCode = 6)
        for (candidate in listOf(4L, 5L, 0L)) {
            try {
                UpdatePolicy.requireMonotonic(5, candidate)
                fail("accepted versionCode $candidate")
            } catch (error: BridgeException) {
                assertEquals(BridgeErrors.UPDATE_VERSION, error.code)
            }
        }
    }

    @Test
    fun sizeAndDigestGateAreFailClosed() {
        UpdatePolicy.requireSize(actualBytes = 10, maxBytes = 100, expectedBytes = 10)
        UpdatePolicy.requireSize(actualBytes = 10, maxBytes = 100, expectedBytes = null)
        for (block in listOf<() -> Unit>(
            { UpdatePolicy.requireSize(101, 100, null) },
            { UpdatePolicy.requireSize(9, 100, 10) },
            { UpdatePolicy.requireDigest("00".repeat(32), digest) },
        )) {
            try {
                block()
                fail("accepted an out-of-bounds update")
            } catch (error: BridgeException) {
                assertEquals(BridgeErrors.UPDATE_HASH, error.code)
            }
        }
        UpdatePolicy.requireDigest(digest.uppercase(), digest)
    }

    @Test
    fun signerSetsMustMatchExactly() {
        val installed = setOf("aa".repeat(32))
        UpdatePolicy.requireSigner(installed, setOf("aa".repeat(32)))
        for (candidate in listOf(emptySet(), setOf("bb".repeat(32)), setOf("aa".repeat(32), "bb".repeat(32)))) {
            try {
                UpdatePolicy.requireSigner(installed, candidate)
                fail("accepted a different signer set")
            } catch (error: BridgeException) {
                assertEquals(BridgeErrors.UPDATE_SIGNER, error.code)
            }
        }
        try {
            UpdatePolicy.requireSigner(installed, setOf("bb".repeat(32)), pinned = "aa".repeat(32))
            fail("accepted a pinned-signer mismatch")
        } catch (error: BridgeException) {
            assertEquals(BridgeErrors.UPDATE_SIGNER, error.code)
        }
        try {
            UpdatePolicy.requireSigner(emptySet(), emptySet())
            fail("accepted an empty signer set")
        } catch (error: BridgeException) {
            assertEquals(BridgeErrors.UPDATE_SIGNER, error.code)
        }
    }

    @Test
    fun packageMustMatch() {
        UpdatePolicy.requireSamePackage("com.example.app", "com.example.app")
        try {
            UpdatePolicy.requireSamePackage("com.example.app", "com.example.other")
            fail("accepted a different package")
        } catch (error: BridgeException) {
            assertEquals(BridgeErrors.MANIFEST_INVALID, error.code)
        }
    }

    @Test
    fun sha256MatchesThePublishedVectorAndBoundsStreams() {
        assertEquals(digest, Sha256.hex("abc".toByteArray()))
        val (hex, total) = Sha256.ofStream(ByteArrayInputStream("abc".toByteArray()), 3)
        assertEquals(digest, hex)
        assertEquals(3L, total)
        try {
            Sha256.ofStream(ByteArrayInputStream(ByteArray(4)), 3)
            fail("accepted a stream beyond the cap")
        } catch (error: BridgeException) {
            assertEquals(BridgeErrors.UPDATE_HASH, error.code)
        }
    }

    @Test
    fun hexNormalizationIsCaseAndSeparatorInsensitive() {
        val separated = digest.chunked(2).joinToString(":")
        assertTrue(Hex.isSha256(separated))
        assertTrue(Sha256.equalsHex(separated.uppercase(), digest))
        assertFalse(Hex.isSha256("nope"))
    }
}
