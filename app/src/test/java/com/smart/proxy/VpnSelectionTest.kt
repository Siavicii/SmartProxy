package com.smart.proxy

import org.junit.Assert.assertEquals
import org.junit.Test

class VpnSelectionTest {
    @Test fun noVpn() {
        assertEquals(-1, ProxyConfig.selectVpnCandidate(listOf(
            Triple(false, true, true), Triple(false, true, false))))
    }
    @Test fun picksVpnWithInternet() {
        assertEquals(1, ProxyConfig.selectVpnCandidate(listOf(
            Triple(false, true, true), Triple(true, true, false), Triple(true, false, false))))
    }
    @Test fun prefersValidatedVpn() {
        assertEquals(0, ProxyConfig.selectVpnCandidate(listOf(
            Triple(true, true, true), Triple(true, true, false))))
    }
    @Test fun strategyNoVpnDirect() {
        assertEquals(ProxyConfig.UpstreamStrategy.DIRECT_NO_VPN,
            ProxyConfig.selectUpstreamStrategy(vpnPresent = false, vpnIsDefault = false))
    }
    @Test fun strategyTunDefaultPlainSocket() {
        // WindBro/sing-box: app inside TUN -> plain socket captured by TUN,
        // system DNS gives FakeIP mapping; explicit VPN bind is fallback only.
        assertEquals(ProxyConfig.UpstreamStrategy.TUN_DEFAULT,
            ProxyConfig.selectUpstreamStrategy(vpnPresent = true, vpnIsDefault = true))
    }
    @Test fun strategyExcludedNeverDirect() {
        // VPN present but not default: bind-only, never leak direct.
        assertEquals(ProxyConfig.UpstreamStrategy.BIND_VPN_ONLY,
            ProxyConfig.selectUpstreamStrategy(vpnPresent = true, vpnIsDefault = false))
    }
    @Test fun fakeIpRange() {
        assertEquals(true, ProxyConfig.isFakeIpv4("198.18.0.5"))
        assertEquals(true, ProxyConfig.isFakeIpv4("198.19.255.1"))
        assertEquals(false, ProxyConfig.isFakeIpv4("198.20.0.1"))
        assertEquals(false, ProxyConfig.isFakeIpv4("8.8.8.8"))
        assertEquals(false, ProxyConfig.isFakeIpv4("bad"))
    }
    @Test fun empty() {
        assertEquals(-1, ProxyConfig.selectVpnCandidate(emptyList()))
    }
}
