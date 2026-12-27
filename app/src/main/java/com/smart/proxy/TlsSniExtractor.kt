package com.smart.proxy

import android.util.Log

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Locale

/**
 * Zero-MITM TLS ClientHello SNI & HTTP Host inspector.
 * Peeks initial client bytes without decrypting or altering the TLS stream,
 * allowing domain-based routing (Direct vs VPN) even when clients connect to raw IPs.
 */
object TlsSniExtractor {

    data class PeekResult(
        val extractedHost: String?,
        val bufferedBytes: ByteArray
    )

    private val validDomainRegex = Regex("""^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$""")

    fun peekClientHostname(socket: Socket, input: InputStream, timeoutMs: Int = 450): PeekResult {
        val prevTimeout = try { socket.soTimeout } catch (e: Exception) { Log.w("SmartProxy", "TlsSniExtractor: suppressed exception", e); 30000 }
        val captured = ByteArrayOutputStream()
        try {
            socket.soTimeout = timeoutMs
            val chunk = ByteArray(4096)
            val firstRead = try {
                input.read(chunk)
            } catch (_: SocketTimeoutException) {
                return PeekResult(null, ByteArray(0))
            }
            if (firstRead <= 0) {
                return PeekResult(null, ByteArray(0))
            }
            captured.write(chunk, 0, firstRead)

            var bytes = captured.toByteArray()
            // If it's a TLS Handshake record (0x16 0x03) split across TCP segments (e.g. PQ-TLS Kyber ClientHello), read remaining record bytes up to 8 KB
            if (bytes.size >= 5 && (bytes[0].toInt() and 0xFF) == 0x16 && (bytes[1].toInt() and 0xFF) == 0x03) {
                val recordLen = ((bytes[3].toInt() and 0xFF) shl 8) or (bytes[4].toInt() and 0xFF)
                val targetTotal = (5 + recordLen).coerceAtMost(8192)
                socket.soTimeout = 180
                while (captured.size() < targetTotal) {
                    val more = try {
                        input.read(chunk, 0, (targetTotal - captured.size()).coerceAtMost(chunk.size))
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                    if (more <= 0) break
                    captured.write(chunk, 0, more)
                }
                bytes = captured.toByteArray()
                val sni = parseTlsClientHelloSni(bytes)
                if (!sni.isNullOrEmpty()) {
                    return PeekResult(sni, bytes)
                }
            }

            // Fallback: check if initial payload is plain HTTP with a Host header
            val httpHost = parsePlainHttpHost(bytes)
            return PeekResult(httpHost, bytes)
        } catch (e: Exception) {
                Log.w("SmartProxy", "TlsSniExtractor: suppressed exception", e)
                return PeekResult(null, captured.toByteArray())
            } finally {
            try { socket.soTimeout = prevTimeout } catch (e: Exception) { Log.w("SmartProxy", "TlsSniExtractor: suppressed exception", e) }
        }
    }

    fun parseTlsClientHelloSni(buf: ByteArray): String? {
        if (buf.size < 43) return null
        // TLS Record layer: ContentType == Handshake (22 / 0x16), Version major == 3
        if ((buf[0].toInt() and 0xFF) != 0x16) return null
        if ((buf[1].toInt() and 0xFF) != 0x03) return null

        val recordLen = u16(buf, 3)
        val recordEnd = minOf(buf.size, 5 + recordLen)

        // Handshake message type: ClientHello (1)
        if ((buf[5].toInt() and 0xFF) != 0x01) return null
        val handshakeLen = ((buf[6].toInt() and 0xFF) shl 16) or u16(buf, 7)
        val limit = minOf(recordEnd, 9 + handshakeLen)

        // Skip client_version (2) + random (32)
        var pos = 9 + 2 + 32
        if (pos + 1 > limit) return null

        // Session ID
        val sessionIdLen = buf[pos].toInt() and 0xFF
        pos += 1 + sessionIdLen
        if (pos + 2 > limit) return null

        // Cipher Suites
        val cipherSuitesLen = u16(buf, pos)
        pos += 2 + cipherSuitesLen
        if (pos + 1 > limit) return null

        // Compression Methods
        val compMethodsLen = buf[pos].toInt() and 0xFF
        pos += 1 + compMethodsLen
        if (pos + 2 > limit) return null

        // Extensions
        val extensionsLen = u16(buf, pos)
        pos += 2
        val extEnd = minOf(limit, pos + extensionsLen)

        while (pos + 4 <= extEnd) {
            val extType = u16(buf, pos)
            val extLen = u16(buf, pos + 2)
            pos += 4
            if (pos + extLen > extEnd) break

            if (extType == 0x0000 && extLen >= 5) { // server_name extension
                val listLen = u16(buf, pos)
                var p = pos + 2
                val listEnd = minOf(pos + extLen, p + listLen)
                while (p + 3 <= listEnd) {
                    val nameType = buf[p].toInt() and 0xFF
                    val nameLen = u16(buf, p + 1)
                    p += 3
                    if (p + nameLen > listEnd) break
                    if (nameType == 0x00 && nameLen in 3..253) {
                        val candidate = String(buf, p, nameLen, Charsets.US_ASCII)
                            .trim()
                            .lowercase(Locale.US)
                        if (validDomainRegex.matches(candidate)) {
                            return candidate
                        }
                    }
                    p += nameLen
                }
            }
            pos += extLen
        }
        return null
    }

    private fun parsePlainHttpHost(buf: ByteArray): String? {
        val sampleLen = minOf(buf.size, 2048)
        if (sampleLen < 16) return null
        val text = String(buf, 0, sampleLen, Charsets.ISO_8859_1)
        val firstLineEnd = text.indexOf("\r\n")
        if (firstLineEnd <= 0) return null
        val firstLine = text.substring(0, firstLineEnd)
        if (!firstLine.contains("HTTP/1.")) return null

        val lines = text.split("\r\n")
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isEmpty()) break
            if (line.startsWith("Host:", ignoreCase = true)) {
                val rawHost = line.substringAfter(":").trim().substringBefore(":").lowercase(Locale.US)
                if (validDomainRegex.matches(rawHost)) {
                    return rawHost
                }
            }
        }
        return null
    }

    private fun u16(buf: ByteArray, offset: Int): Int {
        return ((buf[offset].toInt() and 0xFF) shl 8) or (buf[offset + 1].toInt() and 0xFF)
    }
}
