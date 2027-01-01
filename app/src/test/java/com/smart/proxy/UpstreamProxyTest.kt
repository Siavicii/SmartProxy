package com.smart.proxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Real TCP chaining integration: origin server behind a fake upstream
 * SOCKS5 proxy and a fake upstream HTTP CONNECT proxy (the Arman LAN proxy
 * shape). Covers SOCKS5 with auth, HTTP CONNECT with auth, clear failure
 * with no direct fallback, and config validation.
 */
class UpstreamProxyTest {

    private fun server(): ServerSocket = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
    }

    private fun readHeader(input: BufferedInputStream): String {
        val buf = ArrayList<Byte>()
        var state = 0
        while (true) {
            val b = input.read()
            if (b < 0) break
            buf.add(b.toByte())
            state = when {
                state == 0 && b == '\r'.code -> 1
                state == 1 && b == '\n'.code -> 2
                state == 2 && b == '\r'.code -> 3
                state == 3 && b == '\n'.code -> 4
                else -> 0
            }
            if (state == 4) break
        }
        return buf.toByteArray().toString(Charsets.ISO_8859_1)
    }

    private fun startOrigin(body: String, connections: Int): ServerSocket {
        val origin = server()
        thread(isDaemon = true) {
            repeat(connections) {
                try {
                    origin.accept().use { c ->
                        c.soTimeout = 5000
                        readHeader(BufferedInputStream(c.getInputStream()))
                        val resp = "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\n" +
                            "Connection: close\r\n\r\n$body"
                        c.getOutputStream().write(resp.toByteArray())
                        c.getOutputStream().flush()
                    }
                } catch (_: Exception) {
                }
            }
        }
        return origin
    }

    /** Minimal SOCKS5 upstream with username/password auth, relaying to origin. */
    private fun startSocksUpstream(originPort: Int): ServerSocket {
        val upstream = server()
        thread(isDaemon = true) {
            try {
                upstream.accept().use { client ->
                    client.soTimeout = 5000
                    val input = DataInputStream(client.getInputStream())
                    val output = client.getOutputStream()
                    assertEquals(5, input.readUnsignedByte())
                    val n = input.readUnsignedByte()
                    val methods = ByteArray(n); input.readFully(methods)
                    output.write(byteArrayOf(0x05, 0x02)); output.flush()
                    assertEquals(1, input.readUnsignedByte())
                    val user = ByteArray(input.readUnsignedByte()); input.readFully(user)
                    val pass = ByteArray(input.readUnsignedByte()); input.readFully(pass)
                    assertEquals("arman", String(user, Charsets.UTF_8))
                    assertEquals("secret", String(pass, Charsets.UTF_8))
                    output.write(byteArrayOf(0x01, 0x00)); output.flush()
                    assertEquals(5, input.readUnsignedByte())
                    assertEquals(1, input.readUnsignedByte())
                    input.readUnsignedByte()
                    val atyp = input.readUnsignedByte()
                    val host = when (atyp) {
                        1 -> InetAddress.getByAddress(ByteArray(4).also { input.readFully(it) }).hostAddress
                        3 -> String(ByteArray(input.readUnsignedByte()).also { input.readFully(it) }, Charsets.UTF_8)
                        else -> fail("unexpected atyp $atyp").let { "" }
                    }
                    val port = input.readUnsignedShort()
                    assertEquals(originPort, port)
                    Socket(Proxy.NO_PROXY).use { remote ->
                        remote.soTimeout = 5000
                        remote.connect(InetSocketAddress(host, port), 3000)
                        output.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0, 0))
                        output.flush()
                        val t = thread(isDaemon = true) {
                            try {
                                val buf = ByteArray(8192)
                                while (true) {
                                    val r = input.read(buf)
                                    if (r < 0) break
                                    remote.getOutputStream().write(buf, 0, r)
                                    remote.getOutputStream().flush()
                                }
                            } catch (_: Exception) {
                            }
                        }
                        val buf = ByteArray(8192)
                        while (true) {
                            val r = remote.getInputStream().read(buf)
                            if (r < 0) break
                            output.write(buf, 0, r); output.flush()
                        }
                        t.join(1000)
                    }
                }
            } catch (_: Exception) {
            }
        }
        return upstream
    }

    /** Minimal HTTP CONNECT upstream with Basic auth, relaying to origin. */
    private fun startHttpUpstream(originPort: Int): ServerSocket {
        val upstream = server()
        thread(isDaemon = true) {
            try {
                upstream.accept().use { client ->
                    client.soTimeout = 5000
                    val input = BufferedInputStream(client.getInputStream())
                    val header = readHeader(input)
                    assertTrue(header.startsWith("CONNECT 127.0.0.1:$originPort"))
                    assertTrue(header.contains("Proxy-Authorization: Basic "))
                    Socket(Proxy.NO_PROXY).use { remote ->
                        remote.soTimeout = 5000
                        remote.connect(InetSocketAddress("127.0.0.1", originPort), 3000)
                        val out = client.getOutputStream()
                        out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                        out.flush()
                        val t = thread(isDaemon = true) {
                            try {
                                val buf = ByteArray(8192)
                                while (true) {
                                    val r = input.read(buf)
                                    if (r < 0) break
                                    remote.getOutputStream().write(buf, 0, r)
                                    remote.getOutputStream().flush()
                                }
                            } catch (_: Exception) {
                            }
                        }
                        val buf = ByteArray(8192)
                        while (true) {
                            val r = remote.getInputStream().read(buf)
                            if (r < 0) break
                            out.write(buf, 0, r); out.flush()
                        }
                        t.join(1000)
                    }
                }
            } catch (_: Exception) {
            }
        }
        return upstream
    }

    private fun getThrough(socket: Socket): String {
        socket.soTimeout = 5000
        socket.getOutputStream().write(
            "GET / HTTP/1.1\r\nHost: origin\r\nConnection: close\r\n\r\n".toByteArray()
        )
        socket.getOutputStream().flush()
        return socket.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
    }

    @Test fun socks5UpstreamChainsToOrigin() {
        val origin = startOrigin("via-socks-upstream", 1)
        val upstream = startSocksUpstream(origin.localPort)
        try {
            val config = UpstreamProxy.Config(
                enabled = true, type = UpstreamProxy.Type.SOCKS5,
                host = "127.0.0.1", port = upstream.localPort,
                username = "arman", password = "secret"
            )
            UpstreamProxy.connect(config, "127.0.0.1", origin.localPort, 5000).use { socket ->
                assertTrue(getThrough(socket).contains("via-socks-upstream"))
            }
        } finally {
            upstream.close(); origin.close()
        }
    }

    @Test fun httpUpstreamChainsToOrigin() {
        val origin = startOrigin("via-http-upstream", 1)
        val upstream = startHttpUpstream(origin.localPort)
        try {
            val config = UpstreamProxy.Config(
                enabled = true, type = UpstreamProxy.Type.HTTP,
                host = "127.0.0.1", port = upstream.localPort,
                username = "arman", password = "secret"
            )
            UpstreamProxy.connect(config, "127.0.0.1", origin.localPort, 5000).use { socket ->
                assertTrue(getThrough(socket).contains("via-http-upstream"))
            }
        } finally {
            upstream.close(); origin.close()
        }
    }

    @Test fun deadUpstreamFailsClosedWithClearError() {
        val dead = server()
        val deadPort = dead.localPort
        dead.close()
        val config = UpstreamProxy.Config(
            enabled = true, type = UpstreamProxy.Type.SOCKS5,
            host = "127.0.0.1", port = deadPort
        )
        try {
            UpstreamProxy.connect(config, "example.com", 80, 3000)
            fail("dead upstream must throw, never fall back direct")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("No direct fallback"))
            assertTrue(e.message!!.contains("10810"))
        }
    }

    @Test fun validationAndLabels() {
        assertNull(UpstreamProxy.validationError(UpstreamProxy.Config(enabled = false)))
        assertNotNull(UpstreamProxy.validationError(UpstreamProxy.Config(enabled = true, host = "")))
        assertNotNull(
            UpstreamProxy.validationError(
                UpstreamProxy.Config(enabled = true, host = "192.168.1.6", port = 70000)
            )
        )
        assertNull(
            UpstreamProxy.validationError(
                UpstreamProxy.Config(enabled = true, host = "192.168.1.6", port = 10810)
            )
        )
        assertEquals(
            "SOCKS5 192.168.1.6:10810",
            UpstreamProxy.Config(host = "192.168.1.6", port = 10810).label()
        )
        assertEquals(UpstreamProxy.Type.HTTP, UpstreamProxy.parseType("http"))
        assertEquals(UpstreamProxy.Type.SOCKS5, UpstreamProxy.parseType("whatever"))
    }
}
