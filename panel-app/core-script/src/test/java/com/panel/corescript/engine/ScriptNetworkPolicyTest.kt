package com.panel.corescript.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 脚本网络策略：ANY / HTTPS_ONLY / ALLOWLIST 与私网地址限制 */
class ScriptNetworkPolicyTest {

    @Test
    fun anyAllowsHttpAndHttps() {
        val policy = ScriptNetworkPolicy()
        assertTrue(policy.allows("http://example.com/api"))
        assertTrue(policy.allows("https://example.com/api"))
        assertTrue(policy.allows("http://127.0.0.1:5700"))
    }

    @Test
    fun httpsOnlyBlocksPlainHttp() {
        val policy = ScriptNetworkPolicy(mode = ScriptNetworkMode.HTTPS_ONLY)
        assertFalse(policy.allows("http://example.com"))
        assertTrue(policy.allows("https://example.com"))
    }

    @Test
    fun allowlistAcceptsExactHostAndSubdomainOnly() {
        val policy = ScriptNetworkPolicy(
            mode = ScriptNetworkMode.ALLOWLIST,
            allowedHosts = setOf("example.com")
        )
        assertTrue(policy.allows("https://example.com/a"))
        assertTrue(policy.allows("https://api.example.com/a"))
        assertFalse(policy.allows("https://evil-example.com/a"))
        assertFalse(policy.allows("https://example.com.evil.cn/a"))
    }

    @Test
    fun privateAddressesCanBeBlocked() {
        val policy = ScriptNetworkPolicy(
            allowedHosts = setOf("example.com"),
            allowPrivateIps = false
        )
        assertFalse(policy.allows("http://127.0.0.1:8080"))
        assertFalse(policy.allows("http://192.168.1.10"))
        assertFalse(policy.allows("http://10.1.2.3"))
        assertTrue(policy.allows("https://example.com"))
    }

    @Test
    fun invalidUrlIsRejected() {
        val policy = ScriptNetworkPolicy()
        assertFalse(policy.allows(""))
        assertFalse(policy.allows("not-a-url"))
    }
}
