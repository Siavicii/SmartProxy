package com.smart.proxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure routing helpers outside DomainRules: RFC1918 check, self-proxy guard, root domain. */
class RoutingHelpersTest {

    // ---------- ProxyConfig.isRfc1918PrivateIpv4 ----------

    @Test fun rfc1918RangesDetected() {
        assertTrue(ProxyConfig.isRfc1918PrivateIpv4("10.0.0.1"))
        assertTrue(ProxyConfig.isRfc1918PrivateIpv4("172.16.0.1"))
        assertTrue(ProxyConfig.isRfc1918PrivateIpv4("172.31.255.254"))
        assertTrue(ProxyConfig.isRfc1918PrivateIpv4("192.168.43.1"))
    }

    @Test fun rfc1918ExcludesPublicAndLoopback() {
        assertFalse(ProxyConfig.isRfc1918PrivateIpv4("8.8.8.8"))
        assertFalse(ProxyConfig.isRfc1918PrivateIpv4("172.15.0.1"))
        assertFalse(ProxyConfig.isRfc1918PrivateIpv4("172.32.0.1"))
        // Loopback is private for DomainRules but not RFC1918.
        assertFalse(ProxyConfig.isRfc1918PrivateIpv4("127.0.0.1"))
    }

    @Test fun rfc1918RejectsInvalidInput() {
        assertFalse(ProxyConfig.isRfc1918PrivateIpv4("192.168.1"))
        assertFalse(ProxyConfig.isRfc1918PrivateIpv4("999.168.1.1"))
        assertFalse(ProxyConfig.isRfc1918PrivateIpv4("example.com"))
        assertFalse(ProxyConfig.isRfc1918PrivateIpv4(""))
    }

    // ---------- ProxyConfig.isSelfProxyTarget ----------

    @Test fun selfProxyTargetLoopbackOnProxyPorts() {
        assertTrue(ProxyConfig.isSelfProxyTarget("localhost", 8080, 8080, 8081))
        assertTrue(ProxyConfig.isSelfProxyTarget("127.0.0.1", 8081, 8080, 8081))
        assertTrue(ProxyConfig.isSelfProxyTarget("[::1]", 8080, 8080, 8081))
        assertTrue(ProxyConfig.isSelfProxyTarget("0.0.0.0", 8080, 8080, 8081))
    }

    @Test fun selfProxyTargetRequiresProxyPort() {
        assertFalse(ProxyConfig.isSelfProxyTarget("localhost", 443, 8080, 8081))
        assertFalse(ProxyConfig.isSelfProxyTarget("127.0.0.1", 9022, 8080, 8081))
    }

    @Test fun selfProxyTargetRemoteHostIsNotSelf() {
        assertFalse(ProxyConfig.isSelfProxyTarget("woa-app3.areeo.ac.ir", 8080, 8080, 8081))
        assertFalse(ProxyConfig.isSelfProxyTarget("example.com", 8081, 8080, 8081))
    }

    // ---------- SmartAiEngine.extractRootDomain ----------

    @Test fun rootDomainStripsSubdomains() {
        assertEquals("google.com", SmartAiEngine.extractRootDomain("www.google.com"))
        assertEquals("youtube.com", SmartAiEngine.extractRootDomain("music.youtube.com:443"))
        assertEquals("example.com", SmartAiEngine.extractRootDomain("example.com"))
    }

    @Test fun rootDomainKeepsMultiPartCcTld() {
        assertEquals("areeo.ac.ir", SmartAiEngine.extractRootDomain("woa-app3.areeo.ac.ir:9022"))
        assertEquals("example.co.uk", SmartAiEngine.extractRootDomain("www.example.co.uk"))
        assertEquals("example.gov.ir", SmartAiEngine.extractRootDomain("portal.example.gov.ir"))
    }

    @Test fun rootDomainLeavesIpsAndPlainHostsAlone() {
        assertEquals("192.168.1.1", SmartAiEngine.extractRootDomain("192.168.1.1"))
        assertEquals("localhost", SmartAiEngine.extractRootDomain("localhost"))
        assertEquals("", SmartAiEngine.extractRootDomain(""))
    }
}
