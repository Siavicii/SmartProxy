package com.smart.proxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenerStatusTest {
    @Test fun boundToWifi() {
        assertEquals(
            "HTTP 192.168.1.6:8080 bound to Wi-Fi",
            ProxyConfig.formatListenerStatus("HTTP", "192.168.1.6", 8080, "Wi-Fi", true, null)
        )
    }
    @Test fun notBoundShowsError() {
        val s = ProxyConfig.formatListenerStatus("SOCKS5", null, 8081, "all interfaces", false, "no Wi-Fi/Ethernet network found")
        assertTrue(s.startsWith("SOCKS5 *:8081 NOT bound to LAN"))
        assertTrue(s.contains("no Wi-Fi"))
    }
}
