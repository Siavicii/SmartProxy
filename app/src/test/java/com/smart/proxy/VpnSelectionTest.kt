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
    @Test fun upstreamAddressOrder() {
        // Excluded-from-VPN black hole: FakeIP/IPv6 first answer must not
        // win over a real IPv4; duplicates removed.
        assertEquals(
            listOf("93.184.216.34", "198.18.0.5", "2606:2800:220:1:248:1893:25c8:1946"),
            ProxyConfig.orderUpstreamAddresses(listOf(
                "2606:2800:220:1:248:1893:25c8:1946", "198.18.0.5",
                "93.184.216.34", "93.184.216.34", " ")))
        assertEquals(emptyList<String>(), ProxyConfig.orderUpstreamAddresses(emptyList()))
    }
    @Test fun empty() {
        assertEquals(-1, ProxyConfig.selectVpnCandidate(emptyList()))
    }
    @Test fun vpnModes() {
        assertEquals(ProxyConfig.VpnMode.NO_VPN, ProxyConfig.selectVpnMode(false, false))
        assertEquals(ProxyConfig.VpnMode.INSIDE_TUN, ProxyConfig.selectVpnMode(true, true))
        assertEquals(ProxyConfig.VpnMode.EXCLUDED_FROM_VPN, ProxyConfig.selectVpnMode(true, false))
    }
    @Test fun epermNeedsTetherWorkaroundOnlyInsideTun() {
        val err = "fd listener failed (Binding socket to network 181 failed: EPERM (Operation not permitted))"
        assertEquals(true, ProxyConfig.isBindRefused(err))
        assertEquals(true, ProxyConfig.needsTetherWorkaround(ProxyConfig.VpnMode.INSIDE_TUN, err))
        assertEquals(false, ProxyConfig.needsTetherWorkaround(ProxyConfig.VpnMode.EXCLUDED_FROM_VPN, err))
        assertEquals(false, ProxyConfig.needsTetherWorkaround(ProxyConfig.VpnMode.INSIDE_TUN, null))
        assertEquals(false, ProxyConfig.isBindRefused("Address already in use"))
    }
    @Test fun tetherInterfaces() {
        assertEquals(true, ProxyConfig.isTetherInterface("ap0"))
        assertEquals(true, ProxyConfig.isTetherInterface("swlan0"))
        assertEquals(true, ProxyConfig.isTetherInterface("rndis0"))
        assertEquals(true, ProxyConfig.isTetherInterface("usb0"))
        assertEquals(false, ProxyConfig.isTetherInterface("wlan0"))
        assertEquals(false, ProxyConfig.isTetherInterface("tun0"))
    }
    @Test fun sameSubnet() {
        assertEquals(true, ProxyConfig.sameSubnet24("192.168.43.10", "192.168.43.1"))
        assertEquals(false, ProxyConfig.sameSubnet24("192.168.43.10", "192.168.1.6"))
        assertEquals(false, ProxyConfig.sameSubnet24(null, "192.168.1.6"))
    }
}
