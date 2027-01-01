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
    @Test fun empty() {
        assertEquals(-1, ProxyConfig.selectVpnCandidate(emptyList()))
    }
}
