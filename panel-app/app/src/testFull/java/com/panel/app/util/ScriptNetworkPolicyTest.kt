package com.panel.app.util

import com.panel.corescript.engine.ScriptNetworkMode
import com.panel.corescript.engine.ScriptNetworkPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptNetworkPolicyTest {
    @Test
    fun httpsOnlyRejectsHttp() {
        val policy = ScriptNetworkPolicy(ScriptNetworkMode.HTTPS_ONLY)
        assertFalse(policy.allows("http://example.com/api"))
        assertTrue(policy.allows("https://example.com/api"))
    }

    @Test
    fun allowlistAcceptsSubdomainsOnly() {
        val policy = ScriptNetworkPolicy(ScriptNetworkMode.ALLOWLIST, setOf("example.com"))
        assertTrue(policy.allows("https://api.example.com/v1"))
        assertFalse(policy.allows("https://example.net/v1"))
    }

    @Test
    fun privateAddressCanBeRejected() {
        val policy = ScriptNetworkPolicy(ScriptNetworkMode.ANY, allowPrivateIps = false)
        assertFalse(policy.allows("http://127.0.0.1:8080"))
    }

    @Test
    fun localLinkAndMulticastAddressesAreRejected() {
        val policy = ScriptNetworkPolicy(ScriptNetworkMode.ANY, allowPrivateIps = false)
        assertFalse(policy.allows("http://169.254.169.254/latest/meta-data/"))
        assertFalse(policy.allows("http://[ff02::1]/"))
    }

    @Test
    fun allowlistRejectsLookalikeSuffix() {
        val policy = ScriptNetworkPolicy(ScriptNetworkMode.ALLOWLIST, setOf("example.com"))
        assertFalse(policy.allows("https://notexample.com/"))
        assertFalse(policy.allows("https://example.com.evil.invalid/"))
    }
}
