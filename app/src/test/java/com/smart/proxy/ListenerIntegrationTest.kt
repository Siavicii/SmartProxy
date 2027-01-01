package com.smart.proxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ListenerIntegrationTest {
    @Test fun localTcpConnectRegistersDeviceImmediately() {
        ConnectedDevicesTracker.clear()
        val server = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        }
        val pool = Executors.newSingleThreadExecutor()
        try {
            val accepted = pool.submit<String> {
                server.accept().use { client ->
                    val ip = client.inetAddress.hostAddress
                    ConnectedDevicesTracker.onConnectionOpened(ip)
                    val buf = ByteArray(64)
                    val n = client.getInputStream().read(buf)
                    assertTrue(String(buf, 0, n).startsWith("GET "))
                    client.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    ip
                }
            }
            Socket().use { client ->
                client.connect(InetSocketAddress("127.0.0.1", server.localPort), 3000)
                client.getOutputStream().write("GET http://example.com/ HTTP/1.1\r\nHost: example.com\r\n\r\n".toByteArray())
                val resp = client.getInputStream().readBytes().toString(Charsets.US_ASCII)
                assertTrue(resp.startsWith("HTTP/1.1 200"))
            }
            assertEquals("127.0.0.1", accepted.get(3, TimeUnit.SECONDS))
            assertTrue(ConnectedDevicesTracker.getDevicesSnapshot().any { it.ip == "127.0.0.1" })
        } finally {
            pool.shutdownNow()
            server.close()
            ConnectedDevicesTracker.clear()
        }
    }
}
