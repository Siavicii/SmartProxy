package com.smart.proxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Real TCP integration: origin server + proxy accept loop using the same
 * PeerIdentity canonicalisation, self-test exclusion, ConnectedDevicesTracker
 * registration and download/upload accounting semantics as ProxyService.
 * Covers: self-test creates no fake device and no traffic; HTTP GET through
 * the proxy returns the origin response and grows counters/device bytes;
 * HTTP CONNECT tunnels a request and grows them further.
 */
class ListenerIntegrationTest {

    private fun readHeaderBlock(input: BufferedInputStream): ByteArray? {
        val buf = ArrayList<Byte>()
        var state = 0
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.isEmpty()) null else buf.toByteArray()
            buf.add(b.toByte())
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                else -> 0
            }
            if (state == 4) return buf.toByteArray()
            if (buf.size > 65536) return buf.toByteArray()
        }
    }

    @Test fun selfTestNoFakeDeviceThenGetAndConnectMoveTraffic() {
        ConnectedDevicesTracker.clear()
        val download = AtomicLong(0)
        val upload = AtomicLong(0)
        val body = "hello-origin"
        val originResponse =
            "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"

        val origin = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        }
        thread(isDaemon = true) {
            repeat(2) {
                try {
                    origin.accept().use { c ->
                        c.soTimeout = 5000
                        readHeaderBlock(BufferedInputStream(c.getInputStream()))
                        c.getOutputStream().write(originResponse.toByteArray())
                        c.getOutputStream().flush()
                    }
                } catch (_: Exception) {
                }
            }
        }

        val proxy = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        }
        val selfTestPorts = mutableSetOf<Int>()
        val probeUntil = AtomicLong(0)
        thread(isDaemon = true) {
            while (!proxy.isClosed) {
                val client = try { proxy.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) {
                    client.use { c ->
                        c.soTimeout = 5000
                        val ip = PeerIdentity.canonical(c.inetAddress?.hostAddress)
                        if (PeerIdentity.isSelfTestPeer(
                                ip, c.port, selfTestPorts,
                                System.currentTimeMillis(), probeUntil.get(),
                                listOf("127.0.0.1")
                            )
                        ) {
                            return@use // probe: no device, no Last inbound, no bytes
                        }
                        ConnectedDevicesTracker.onConnectionOpened(ip)
                        try {
                            val input = BufferedInputStream(c.getInputStream())
                            val out = c.getOutputStream()
                            val header = readHeaderBlock(input) ?: return@use
                            upload.addAndGet(header.size.toLong())
                            ConnectedDevicesTracker.addBytes(ip, header.size.toLong())
                            val firstLine = header.toString(Charsets.ISO_8859_1).lineSequence().first()
                            val method = firstLine.split(" ")[0]
                            Socket(Proxy.NO_PROXY).use { remote ->
                                remote.soTimeout = 5000
                                remote.connect(InetSocketAddress("127.0.0.1", origin.localPort), 3000)
                                val rOut = remote.getOutputStream()
                                val rIn = remote.getInputStream()
                                if (method.equals("CONNECT", true)) {
                                    val established = "HTTP/1.1 200 Connection Established\r\n\r\n"
                                    out.write(established.toByteArray()); out.flush()
                                    download.addAndGet(established.length.toLong())
                                    ConnectedDevicesTracker.addBytes(ip, established.length.toLong())
                                    val inner = readHeaderBlock(input) ?: return@use
                                    upload.addAndGet(inner.size.toLong())
                                    ConnectedDevicesTracker.addBytes(ip, inner.size.toLong())
                                    rOut.write(inner); rOut.flush()
                                } else {
                                    val rewritten =
                                        "GET / HTTP/1.1\r\nHost: 127.0.0.1:${origin.localPort}\r\nConnection: close\r\n\r\n"
                                    rOut.write(rewritten.toByteArray()); rOut.flush()
                                }
                                val resp = rIn.readBytes()
                                out.write(resp); out.flush()
                                download.addAndGet(resp.size.toLong())
                                ConnectedDevicesTracker.addBytes(ip, resp.size.toLong())
                            }
                        } finally {
                            ConnectedDevicesTracker.onConnectionClosed(ip)
                        }
                    }
                }
            }
        }

        try {
            // 1) Listener self-test probe: must create NO device, NO traffic.
            probeUntil.set(System.currentTimeMillis() + 3000)
            Socket(Proxy.NO_PROXY).use { probe ->
                probe.bind(InetSocketAddress("127.0.0.1", 0))
                selfTestPorts.add(probe.localPort)
                probe.connect(InetSocketAddress("127.0.0.1", proxy.localPort), 3000)
            }
            Thread.sleep(400)
            assertTrue(
                "self-test must not create a fake device",
                ConnectedDevicesTracker.getDevicesSnapshot().isEmpty()
            )
            assertEquals(0L, download.get())
            assertEquals(0L, upload.get())

            // 2) Real HTTP GET through the proxy.
            val getResp = Socket(Proxy.NO_PROXY).use { client ->
                client.soTimeout = 5000
                client.connect(InetSocketAddress("127.0.0.1", proxy.localPort), 3000)
                client.getOutputStream().write(
                    "GET http://127.0.0.1:${origin.localPort}/ HTTP/1.1\r\nHost: 127.0.0.1:${origin.localPort}\r\n\r\n"
                        .toByteArray()
                )
                client.getOutputStream().flush()
                client.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
            }
            assertTrue(getResp.startsWith("HTTP/1.1 200"))
            assertTrue(getResp.contains(body))
            Thread.sleep(200)
            val downAfterGet = download.get()
            val upAfterGet = upload.get()
            assertTrue("download must grow after GET", downAfterGet > 0)
            assertTrue("upload must grow after GET", upAfterGet > 0)
            val devicesAfterGet = ConnectedDevicesTracker.getDevicesSnapshot()
            assertEquals(1, devicesAfterGet.size)
            assertEquals("127.0.0.1", devicesAfterGet[0].ip)
            assertTrue(devicesAfterGet[0].totalBytes.get() > 0)
            val deviceBytesAfterGet = devicesAfterGet[0].totalBytes.get()

            // 3) Real HTTP CONNECT tunnel through the proxy.
            val connectResp = Socket(Proxy.NO_PROXY).use { client ->
                client.soTimeout = 5000
                client.connect(InetSocketAddress("127.0.0.1", proxy.localPort), 3000)
                val out = client.getOutputStream()
                val input = BufferedInputStream(client.getInputStream())
                out.write(
                    "CONNECT 127.0.0.1:${origin.localPort} HTTP/1.1\r\nHost: 127.0.0.1:${origin.localPort}\r\n\r\n"
                        .toByteArray()
                )
                out.flush()
                val established = readHeaderBlock(input)!!.toString(Charsets.ISO_8859_1)
                assertTrue(established.startsWith("HTTP/1.1 200"))
                out.write("GET / HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
                input.readBytes().toString(Charsets.ISO_8859_1)
            }
            assertTrue(connectResp.contains(body))
            Thread.sleep(200)
            assertTrue("download must grow after CONNECT", download.get() > downAfterGet)
            assertTrue("upload must grow after CONNECT", upload.get() > upAfterGet)
            val devices = ConnectedDevicesTracker.getDevicesSnapshot()
            assertEquals(1, devices.size)
            assertTrue(devices[0].totalBytes.get() > deviceBytesAfterGet)
            assertTrue(devices.none { it.ip == "?" || it.ip.isBlank() })
        } finally {
            try { proxy.close() } catch (_: Exception) {}
            try { origin.close() } catch (_: Exception) {}
            ConnectedDevicesTracker.clear()
        }
    }
}
