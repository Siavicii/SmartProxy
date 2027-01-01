package com.smart.proxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerIdentityTest {
    @Test fun canonicalNeverQuestionMark() {
        assertEquals("unknown", PeerIdentity.canonical(null))
        assertEquals("unknown", PeerIdentity.canonical(""))
        assertEquals("unknown", PeerIdentity.canonical("?"))
        assertEquals("unknown", PeerIdentity.canonical("0.0.0.0"))
        assertEquals("192.168.1.5", PeerIdentity.canonical("192.168.1.5"))
        assertEquals("192.168.1.5", PeerIdentity.canonical("::ffff:192.168.1.5"))
        assertEquals("fe80::1", PeerIdentity.canonical("fe80::1%wlan0"))
    }

    @Test fun selfTestDroppedEvenWithEmptyPeerIp() {
        // The v2.5.7 phone bug: peer IP empty, device registered as "?".
        assertTrue(
            PeerIdentity.isSelfTestPeer(
                peerIp = "?", peerPort = 41001,
                expectedSourcePorts = setOf(41001),
                nowMs = 1000, probeUntilMs = 4000,
                localIps = listOf("192.168.1.6")
            )
        )
        assertTrue(
            PeerIdentity.isSelfTestPeer(
                peerIp = "192.168.1.6", peerPort = 41001,
                expectedSourcePorts = setOf(41001),
                nowMs = 1000, probeUntilMs = 4000,
                localIps = listOf("192.168.1.6")
            )
        )
    }

    @Test fun realClientNotDropped() {
        // Different source port = real client, even inside probe window.
        assertFalse(
            PeerIdentity.isSelfTestPeer(
                peerIp = "192.168.1.9", peerPort = 52000,
                expectedSourcePorts = setOf(41001),
                nowMs = 1000, probeUntilMs = 4000,
                localIps = listOf("192.168.1.6")
            )
        )
        // Same port but after the window = real client.
        assertFalse(
            PeerIdentity.isSelfTestPeer(
                peerIp = "192.168.1.6", peerPort = 41001,
                expectedSourcePorts = setOf(41001),
                nowMs = 9000, probeUntilMs = 4000,
                localIps = listOf("192.168.1.6")
            )
        )
        // Same port inside window but from another LAN device = real client.
        assertFalse(
            PeerIdentity.isSelfTestPeer(
                peerIp = "192.168.1.9", peerPort = 41001,
                expectedSourcePorts = setOf(41001),
                nowMs = 1000, probeUntilMs = 4000,
                localIps = listOf("192.168.1.6")
            )
        )
    }
}
