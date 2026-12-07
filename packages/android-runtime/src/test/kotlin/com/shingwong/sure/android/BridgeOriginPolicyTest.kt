// SPDX-License-Identifier: MIT
package com.shingwong.sure.android

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeOriginPolicyTest {
    @Test
    fun acceptsOnlyTheExactHttpsAssetOrigin() {
        assertTrue(BridgeOriginPolicy.isAllowed("https://appassets.androidplatform.net"))
        assertTrue(BridgeOriginPolicy.isAllowed("https://appassets.androidplatform.net/"))
        assertTrue(BridgeOriginPolicy.isAllowed("https://APPASSETS.androidplatform.net"))
        assertFalse(BridgeOriginPolicy.isAllowed("http://appassets.androidplatform.net"))
        assertFalse(BridgeOriginPolicy.isAllowed("https://appassets.androidplatform.net:443"))
        assertFalse(BridgeOriginPolicy.isAllowed("https://appassets.androidplatform.net.evil.example"))
        assertFalse(BridgeOriginPolicy.isAllowed("https://evil.example"))
        assertFalse(BridgeOriginPolicy.isAllowed("https://user@appassets.androidplatform.net"))
        assertFalse(BridgeOriginPolicy.isAllowed("https://appassets.androidplatform.net/path"))
        assertFalse(BridgeOriginPolicy.isAllowed("https://appassets.androidplatform.net?query=1"))
        assertFalse(BridgeOriginPolicy.isAllowed(null))
        assertFalse(BridgeOriginPolicy.isAllowed("not a url"))
    }

    @Test
    fun assetUrlsAllowOnlyTheAssetHostOverHttps() {
        assertTrue(BridgeOriginPolicy.isAllowedAssetUrl("https://appassets.androidplatform.net/assets/index.html"))
        assertTrue(BridgeOriginPolicy.isAllowedAssetUrl("https://appassets.androidplatform.net/assets/core.wasm?v=1"))
        assertFalse(BridgeOriginPolicy.isAllowedAssetUrl("http://appassets.androidplatform.net/assets/index.html"))
        assertFalse(BridgeOriginPolicy.isAllowedAssetUrl("https://evil.example/assets/index.html"))
        assertFalse(BridgeOriginPolicy.isAllowedAssetUrl("https://appassets.androidplatform.net:8443/assets/index.html"))
        assertFalse(BridgeOriginPolicy.isAllowedAssetUrl("javascript:alert(1)"))
    }

    @Test
    fun externalUrlsAreOnlyBrowsableHttpSchemesWithoutUserInfo() {
        assertTrue(BridgeOriginPolicy.isExternalHttpUrl("https://example.com/help"))
        assertTrue(BridgeOriginPolicy.isExternalHttpUrl("http://example.com/help?q=1"))
        assertFalse(BridgeOriginPolicy.isExternalHttpUrl("file:///tmp/secret"))
        assertFalse(BridgeOriginPolicy.isExternalHttpUrl("content://example/secret"))
        assertFalse(BridgeOriginPolicy.isExternalHttpUrl("intent://example/#Intent;scheme=https;end"))
        assertFalse(BridgeOriginPolicy.isExternalHttpUrl("javascript:alert(1)"))
        assertFalse(BridgeOriginPolicy.isExternalHttpUrl("https://user:secret@example.com/"))
        assertFalse(BridgeOriginPolicy.isExternalHttpUrl(null))
    }

    @Test
    fun blockedSchemesAreExplicit() {
        assertTrue(BridgeOriginPolicy.isBlockedScheme("javascript:alert(1)"))
        assertTrue(BridgeOriginPolicy.isBlockedScheme("file:///tmp/x"))
        assertTrue(BridgeOriginPolicy.isBlockedScheme("content://x"))
        assertTrue(BridgeOriginPolicy.isBlockedScheme("intent://x"))
        assertTrue(BridgeOriginPolicy.isBlockedScheme("data:text/html,x"))
        assertFalse(BridgeOriginPolicy.isBlockedScheme("https://example.com"))
    }
}
