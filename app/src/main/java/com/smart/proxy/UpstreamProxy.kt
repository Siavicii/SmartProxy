package com.smart.proxy

import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.Base64
import java.util.Locale

/**
 * Upstream proxy chaining.
 *
 * Some VPN apps (Arman VPN is the verified example) expose their own local
 * proxy on the phone LAN address, e.g. 192.168.1.6:10810, while Android
 * refuses (EPERM) to let an excluded app bind a socket into that VPN's
 * tunnel. Chaining SmartProxy's outbound through the VPN's own proxy is the
 * working path in that state: LAN clients still reach SmartProxy, and every
 * upstream connection leaves through the VPN proxy. There is deliberately
 * no direct fallback when chaining fails.
 */
object UpstreamProxy {

    enum class Type { HTTP, SOCKS5 }

    data class Config(
        val enabled: Boolean = false,
        val type: Type = Type.SOCKS5,
        val host: String = "",
        val port: Int = 10810,
        val username: String = "",
        val password: String = ""
    ) {
        /** Human label without credentials, safe for UI/logs. */
        fun label(): String = "${type.name} ${formatHostPort(host, port)}"
    }

    fun parseType(raw: String?): Type =
        if (raw?.trim()?.uppercase(Locale.US) == "HTTP") Type.HTTP else Type.SOCKS5

    /** Pure validation (unit-tested). Returns an error message or null. */
    fun validationError(config: Config): String? {
        if (!config.enabled) return null
        val host = config.host.trim()
        if (host.isEmpty()) return "Upstream proxy host is empty"
        if (host.any { it.isWhitespace() || it == '/' || it == '@' }) {
            return "Upstream proxy host is invalid: $host"
        }
        if (config.port !in 1..65535) return "Upstream proxy port is invalid: ${config.port}"
        if (config.username.length > 255 || config.password.length > 255) {
            return "Upstream proxy username/password is too long (max 255)"
        }
        return null
    }

    fun formatHostPort(host: String, port: Int): String {
        val clean = host.trim().removeSurrounding("[", "]")
        return if (clean.contains(":")) "[$clean]:$port" else "$clean:$port"
    }

    /**
     * Open a socket to [targetHost]:[targetPort] through the upstream proxy.
     * The returned socket is already tunnelled (HTTP CONNECT or SOCKS5
     * CONNECT), so HTTP GET, HTTP CONNECT and SOCKS5 clients all share it.
     * [socketFactory] creates the raw socket to the upstream itself; the
     * service uses it for the LAN-bound retry when the upstream is the
     * VPN's own LAN proxy.
     */
    fun connect(
        config: Config,
        targetHost: String,
        targetPort: Int,
        timeoutMs: Int,
        socketFactory: () -> Socket = { Socket(Proxy.NO_PROXY) }
    ): Socket {
        validationError(config.copy(enabled = true))?.let { throw IOException(it) }
        val cleanTarget = targetHost.trim().removeSurrounding("[", "]")
        if (cleanTarget.isEmpty() || targetPort !in 1..65535) {
            throw IOException("Invalid upstream target $targetHost:$targetPort")
        }
        val socket = socketFactory()
        try {
            socket.soTimeout = timeoutMs
            socket.connect(
                InetSocketAddress(config.host.trim().removeSurrounding("[", "]"), config.port),
                timeoutMs
            )
            when (config.type) {
                Type.HTTP -> httpConnect(socket, config, cleanTarget, targetPort)
                Type.SOCKS5 -> socks5Connect(socket, config, cleanTarget, targetPort)
            }
            return socket
        } catch (e: Exception) {
            try { socket.close() } catch (_: Exception) {}
            if (e is IOException && e.message?.contains("No direct fallback") == true) throw e
            throw IOException(
                "Upstream proxy ${config.label()} failed for " +
                    "${formatHostPort(cleanTarget, targetPort)}: ${e.message ?: e.javaClass.simpleName}. " +
                    "No direct fallback was used (no leak). Check the VPN is connected, " +
                    "its LAN proxy is on, and the upstream type/host/port are correct " +
                    "(Arman VPN example: SOCKS5 phone-LAN-IP:10810).",
                e
            )
        }
    }

    private fun httpConnect(socket: Socket, config: Config, targetHost: String, targetPort: Int) {
        val authority = formatHostPort(targetHost, targetPort)
        val request = buildString {
            append("CONNECT ").append(authority).append(" HTTP/1.1\r\n")
            append("Host: ").append(authority).append("\r\n")
            append("Proxy-Connection: keep-alive\r\n")
            if (config.username.isNotEmpty()) {
                val token = Base64.getEncoder().encodeToString(
                    "${config.username}:${config.password}".toByteArray(Charsets.UTF_8)
                )
                append("Proxy-Authorization: Basic ").append(token).append("\r\n")
            }
            append("\r\n")
        }
        val out = socket.getOutputStream()
        out.write(request.toByteArray(Charsets.ISO_8859_1))
        out.flush()
        // Read byte-by-byte so no tunnelled payload byte is swallowed.
        val header = readHeaderBlock(socket.getInputStream())
            ?: throw IOException("Upstream proxy ${config.label()} closed the CONNECT request")
        val statusLine = header.toString(Charsets.ISO_8859_1).lineSequence().firstOrNull().orEmpty()
        val status = statusLine.split(" ").getOrNull(1)?.toIntOrNull()
        if (status == null || status !in 200..299) {
            throw IOException(
                "Upstream proxy ${config.label()} rejected CONNECT $authority: " +
                    statusLine.ifEmpty { "empty response" } +
                    if (status == 407) " (check upstream username/password)" else ""
            )
        }
    }

    private fun socks5Connect(socket: Socket, config: Config, targetHost: String, targetPort: Int) {
        // Unbuffered on purpose: buffering could swallow tunnelled payload.
        val input = DataInputStream(socket.getInputStream())
        val output = socket.getOutputStream()
        val wantAuth = config.username.isNotEmpty()
        output.write(if (wantAuth) byteArrayOf(0x05, 0x02, 0x00, 0x02) else byteArrayOf(0x05, 0x01, 0x00))
        output.flush()
        val ver = input.readUnsignedByte()
        val method = input.readUnsignedByte()
        if (ver != 5) throw IOException("Upstream proxy ${config.label()} is not SOCKS5 (version $ver)")
        when (method) {
            0x00 -> Unit
            0x02 -> {
                val user = config.username.toByteArray(Charsets.UTF_8)
                val pass = config.password.toByteArray(Charsets.UTF_8)
                output.write(byteArrayOf(0x01, user.size.toByte()))
                output.write(user)
                output.write(byteArrayOf(pass.size.toByte()))
                output.write(pass)
                output.flush()
                val authVer = input.readUnsignedByte()
                val authStatus = input.readUnsignedByte()
                if (authVer != 1 || authStatus != 0) {
                    throw IOException(
                        "Upstream proxy ${config.label()} rejected username/password (status $authStatus)"
                    )
                }
            }
            else -> throw IOException(
                "Upstream proxy ${config.label()} refused SOCKS5 auth method $method" +
                    if (wantAuth) "" else " (it may need a username/password)"
            )
        }

        val request = ArrayList<Byte>()
        request.addAll(listOf(0x05.toByte(), 0x01.toByte(), 0x00.toByte()))
        val literal = parseIpLiteral(targetHost)
        when {
            literal != null && literal.size == 4 -> {
                request.add(0x01)
                literal.forEach { request.add(it) }
            }
            literal != null && literal.size == 16 -> {
                request.add(0x04)
                literal.forEach { request.add(it) }
            }
            else -> {
                val domain = targetHost.toByteArray(Charsets.UTF_8)
                if (domain.size > 255) throw IOException("Target host too long for SOCKS5: $targetHost")
                request.add(0x03)
                request.add(domain.size.toByte())
                domain.forEach { request.add(it) }
            }
        }
        request.add((targetPort ushr 8).toByte())
        request.add((targetPort and 0xFF).toByte())
        output.write(request.toByteArray())
        output.flush()

        val replyVer = input.readUnsignedByte()
        val reply = input.readUnsignedByte()
        input.readUnsignedByte() // RSV
        val atyp = input.readUnsignedByte()
        if (replyVer != 5) throw IOException("Upstream proxy ${config.label()} sent a bad SOCKS5 reply")
        // Consume the bound address exactly; leftover bytes would corrupt the tunnel.
        when (atyp) {
            1 -> input.readFully(ByteArray(4))
            3 -> input.readFully(ByteArray(input.readUnsignedByte()))
            4 -> input.readFully(ByteArray(16))
            else -> throw IOException("Upstream proxy ${config.label()} sent unknown SOCKS5 address type $atyp")
        }
        input.readUnsignedShort()
        if (reply != 0) {
            throw IOException(
                "Upstream proxy ${config.label()} could not reach " +
                    "${formatHostPort(targetHost, targetPort)} (SOCKS5 reply $reply: ${socksReplyText(reply)})"
            )
        }
    }

    private fun socksReplyText(reply: Int): String = when (reply) {
        1 -> "general failure"
        2 -> "connection not allowed"
        3 -> "network unreachable"
        4 -> "host unreachable"
        5 -> "connection refused"
        6 -> "TTL expired"
        7 -> "command not supported"
        8 -> "address type not supported"
        else -> "unknown"
    }

    private fun parseIpLiteral(host: String): ByteArray? {
        val clean = host.trim().removeSurrounding("[", "]")
        val isV4 = clean.split(".").let { parts ->
            parts.size == 4 && parts.all { (it.toIntOrNull() ?: -1) in 0..255 }
        }
        if (!isV4 && !clean.contains(":")) return null
        return try {
            InetAddress.getByName(clean).address
        } catch (_: Exception) {
            null
        }
    }

    private fun readHeaderBlock(input: java.io.InputStream): ByteArray? {
        val buffer = java.io.ByteArrayOutputStream()
        var matched = 0
        val target = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        while (true) {
            val b = input.read()
            if (b < 0) return if (buffer.size() == 0) null else buffer.toByteArray()
            buffer.write(b)
            matched = when {
                b.toByte() == target[matched] -> matched + 1
                b.toByte() == target[0] -> 1
                else -> 0
            }
            if (matched == 4) return buffer.toByteArray()
            if (buffer.size() > 65536) throw IOException("Upstream proxy response header too large")
        }
    }
}
