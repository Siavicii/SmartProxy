package com.smart.proxy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.Calendar
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class ProxyService : Service() {

    companion object {
        const val ACTION_STOP = "com.smart.proxy.ACTION_STOP"

        @Volatile
        var isRunning = false
        val activeConnections = AtomicInteger(0)
        val downloadBytes = AtomicLong(0)
        val uploadBytes = AtomicLong(0)
        @Volatile
        var downloadSpeedBps: Long = 0
        @Volatile
        var uploadSpeedBps: Long = 0
        @Volatile
        var activePort: Int = 8080
        @Volatile
        var activeSocksPort: Int = 8081
    }

    @Volatile
    private var httpServerSocket: ServerSocket? = null
    @Volatile
    private var socksServerSocket: ServerSocket? = null
    private var boundHttpPort: Int = -1
    private var boundSocksPort: Int = -1
    private val listenerGeneration = AtomicInteger(0)

    private val executor = Executors.newCachedThreadPool()
    private var statsScheduler: ScheduledExecutorService? = null
    private var vpnCallback: ConnectivityManager.NetworkCallback? = null
    private var lastDownBytes: Long = 0
    private var lastUpBytes: Long = 0
    private var tickCount = 0
    private var lastAutoStopDayAndHour = -1

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val configuredPort = ProxyConfig.getPort(this)
        val configuredSocksPort = ProxyConfig.getSocksPort(this)
        activePort = configuredPort
        activeSocksPort = configuredSocksPort
        startForegroundNotification()

        if (!isRunning) {
            isRunning = true
            downloadBytes.set(0)
            uploadBytes.set(0)
            lastDownBytes = 0
            lastUpBytes = 0
            downloadSpeedBps = 0
            uploadSpeedBps = 0
            tickCount = 0
            ConnectedDevicesTracker.clear()
            RequestLogTracker.clear()
            registerUniversalVpnWatcher()
            startStatsLoop()
            executor.execute {
                GeoIpDetector.detect()
                updateNotification()
            }
            startListeners(configuredPort, configuredSocksPort)
        } else if (configuredPort != boundHttpPort || configuredSocksPort != boundSocksPort) {
            startListeners(configuredPort, configuredSocksPort)
            updateNotification()
        }
        return START_STICKY
    }

    @Synchronized
    private fun startListeners(httpPort: Int, socksPort: Int) {
        val gen = listenerGeneration.incrementAndGet()
        try { httpServerSocket?.close() } catch (_: Exception) {}
        try { socksServerSocket?.close() } catch (_: Exception) {}
        boundHttpPort = httpPort
        boundSocksPort = socksPort
        executor.execute { startHttpServer(httpPort, gen) }
        executor.execute { startSocks5Server(socksPort, gen) }
    }

    private fun registerUniversalVpnWatcher() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    // Auto-refresh exit country & flag whenever ANY VPN connects or switches server
                    executor.execute {
                        try { Thread.sleep(1500) } catch (_: Exception) {}
                        GeoIpDetector.detect()
                        updateNotification()
                    }
                }
                override fun onLost(network: Network) {
                    GeoIpDetector.lastDetected = null
                    updateNotification()
                }
            }
            vpnCallback = cb
            cm.registerNetworkCallback(req, cb)
        } catch (_: Exception) {}
    }

    private fun startStatsLoop() {
        statsScheduler?.shutdownNow()
        statsScheduler = Executors.newSingleThreadScheduledExecutor()
        var lastTickMs = android.os.SystemClock.elapsedRealtime()
        statsScheduler?.scheduleWithFixedDelay({
            val nowMs = android.os.SystemClock.elapsedRealtime()
            val dtSec = ((nowMs - lastTickMs).coerceAtLeast(250L)) / 1000.0
            lastTickMs = nowMs

            val curDown = downloadBytes.get()
            val curUp = uploadBytes.get()
            downloadSpeedBps = (((curDown - lastDownBytes).coerceAtLeast(0)) / dtSec).toLong()
            uploadSpeedBps = (((curUp - lastUpBytes).coerceAtLeast(0)) / dtSec).toLong()
            lastDownBytes = curDown
            lastUpBytes = curUp

            SmartAiEngine.updateTrafficSample(
                this,
                downloadSpeedBps + uploadSpeedBps,
                activeConnections.get()
            )
            updateNotification()

            tickCount++
            if (tickCount % 20 == 0) {
                val stopHour = ProxyConfig.getAutoStopHour(this)
                if (stopHour in 0..23) {
                    val cal = Calendar.getInstance()
                    val key = cal.get(Calendar.DAY_OF_YEAR) * 100 + stopHour
                    if (cal.get(Calendar.HOUR_OF_DAY) == stopHour &&
                        cal.get(Calendar.MINUTE) == 0 &&
                        lastAutoStopDayAndHour != key
                    ) {
                        lastAutoStopDayAndHour = key
                        stopSelf()
                    }
                }
            }
        }, 1, 1, TimeUnit.SECONDS)
    }

    private fun startHttpServer(port: Int, gen: Int) {
        var server: ServerSocket? = null
        try {
            server = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(port))
            }
            httpServerSocket = server
            while (isRunning && listenerGeneration.get() == gen) {
                val clientSocket = server.accept()
                executor.execute { handleHttpClient(clientSocket) }
            }
        } catch (e: Exception) {
            if (isRunning && listenerGeneration.get() == gen) {
                SmartAiEngine.recordEvent(
                    SmartAiEngine.ErrorType.CONNECT_FAIL,
                    "HTTP:$port",
                    e.message ?: "HTTP bind failed"
                )
                stopSelf()
            }
        } finally {
            try { server?.close() } catch (_: Exception) {}
        }
    }

    private fun startSocks5Server(port: Int, gen: Int) {
        var server: ServerSocket? = null
        try {
            server = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(port))
            }
            socksServerSocket = server
            while (isRunning && listenerGeneration.get() == gen) {
                val clientSocket = server.accept()
                executor.execute { handleSocks5Client(clientSocket) }
            }
        } catch (e: Exception) {
            if (isRunning && listenerGeneration.get() == gen) {
                SmartAiEngine.recordEvent(
                    SmartAiEngine.ErrorType.CONNECT_FAIL,
                    "SOCKS5:$port",
                    e.message ?: "SOCKS5 bind failed"
                )
            }
        } finally {
            try { server?.close() } catch (_: Exception) {}
        }
    }

    private fun openRemoteSocket(host: String, port: Int): Pair<Socket, Boolean> {
        val cleanHost = host.trim().removeSurrounding("[", "]")
        val bypassVpn = ProxyConfig.isDirectSocketBypassEnabled(this) &&
            SmartAiEngine.shouldBypassVpn(this, cleanHost)

        if (bypassVpn) {
            val directNet = ProxyConfig.getUnderlyingDirectNetwork(this)
            if (directNet != null) {
                var directSocket: Socket? = null
                try {
                    directSocket = directNet.socketFactory.createSocket()
                    val resolvedIp = directNet.getByName(cleanHost)
                    directSocket.connect(InetSocketAddress(resolvedIp, port), 12000)
                    return directSocket to true
                } catch (_: Exception) {
                    try { directSocket?.close() } catch (_: Exception) {}
                }
            }
        }

        val normalSocket = Socket()
        try {
            normalSocket.connect(InetSocketAddress(cleanHost, port), 15000)
            return normalSocket to false
        } catch (e: Exception) {
            try { normalSocket.close() } catch (_: Exception) {}
            throw e
        }
    }

    // ==================== SOCKS5 SERVER (RFC 1928 & RFC 1929) ====================
    private fun handleSocks5Client(client: Socket) {
        val clientIp = client.inetAddress?.hostAddress ?: "unknown"
        if (ConnectedDevicesTracker.isBlocked(clientIp)) {
            RequestLogTracker.record(clientIp, RequestLogTracker.RouteType.BLOCKED, "SOCKS5", clientIp)
            try { client.close() } catch (_: Exception) {}
            return
        }

        activeConnections.incrementAndGet()
        ConnectedDevicesTracker.onConnectionOpened(clientIp)
        var targetHost = ""
        val startTime = System.currentTimeMillis()
        try {
            client.soTimeout = 30000
            val input = DataInputStream(BufferedInputStream(client.getInputStream()))
            val output = BufferedOutputStream(client.getOutputStream())

            val ver = input.readUnsignedByte()
            if (ver != 5) return
            val nMethods = input.readUnsignedByte()
            val methods = ByteArray(nMethods)
            input.readFully(methods)

            val requireAuth = ProxyConfig.isAuthEnabled(this) && ProxyConfig.getUsername(this).isNotEmpty()
            if (requireAuth) {
                if (!methods.contains(0x02.toByte())) {
                    output.write(byteArrayOf(0x05, 0xFF.toByte()))
                    output.flush()
                    return
                }
                output.write(byteArrayOf(0x05, 0x02))
                output.flush()

                // Username/Password Auth subnegotiation
                val authVer = input.readUnsignedByte()
                val uLen = input.readUnsignedByte()
                val uBytes = ByteArray(uLen); input.readFully(uBytes)
                val pLen = input.readUnsignedByte()
                val pBytes = ByteArray(pLen); input.readFully(pBytes)
                val user = String(uBytes, Charsets.UTF_8)
                val pass = String(pBytes, Charsets.UTF_8)

                if (authVer != 1 || user != ProxyConfig.getUsername(this) || pass != ProxyConfig.getPassword(this)) {
                    SmartAiEngine.recordEvent(SmartAiEngine.ErrorType.AUTH_407, "SOCKS5", "Invalid SOCKS5 auth")
                    output.write(byteArrayOf(0x01, 0x01))
                    output.flush()
                    return
                }
                output.write(byteArrayOf(0x01, 0x00))
                output.flush()
            } else {
                output.write(byteArrayOf(0x05, 0x00))
                output.flush()
            }

            // Read SOCKS5 request
            val reqVer = input.readUnsignedByte()
            val cmd = input.readUnsignedByte()
            input.readUnsignedByte() // RSV
            val atyp = input.readUnsignedByte()
            if (reqVer != 5 || cmd != 1) { // Only CONNECT
                output.write(byteArrayOf(0x05, 0x07, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                output.flush()
                return
            }

            targetHost = when (atyp) {
                1 -> { // IPv4
                    val addr = ByteArray(4); input.readFully(addr)
                    InetAddress.getByAddress(addr).hostAddress ?: ""
                }
                3 -> { // Domain
                    val len = input.readUnsignedByte()
                    val dom = ByteArray(len); input.readFully(dom)
                    String(dom, Charsets.UTF_8)
                }
                4 -> { // IPv6
                    val addr = ByteArray(16); input.readFully(addr)
                    InetAddress.getByAddress(addr).hostAddress ?: ""
                }
                else -> return
            }
            val port = input.readUnsignedShort()

            // Prevent infinite self-proxy recursion
            if (ProxyConfig.isSelfProxyTarget(targetHost, port, activePort, activeSocksPort)) {
                output.write(byteArrayOf(0x05, 0x02, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                output.flush()
                return
            }

            val isDirectTarget = SmartAiEngine.shouldBypassVpn(this, targetHost)
            if (!isDirectTarget && ProxyConfig.isKillSwitchEnabled(this) && !ProxyConfig.isVpnActive(this)) {
                SmartAiEngine.recordEvent(SmartAiEngine.ErrorType.KILL_SWITCH_503, targetHost, "VPN disconnected")
                RequestLogTracker.record(targetHost, RequestLogTracker.RouteType.BLOCKED, "SOCKS5", clientIp)
                output.write(byteArrayOf(0x05, 0x02, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                output.flush()
                return
            }

            val (remoteSocket, usedDirect) = openRemoteSocket(targetHost, port)
            remoteSocket.use { remote ->
                SmartAiEngine.recordDomainResult(this, targetHost, true, System.currentTimeMillis() - startTime)
                RequestLogTracker.record(
                    targetHost,
                    if (usedDirect) RequestLogTracker.RouteType.DIRECT else RequestLogTracker.RouteType.PROXY,
                    "SOCKS5",
                    clientIp
                )

                // Reply success
                output.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                output.flush()

                tunnelSockets(client, remote, input, output, clientIp)
            }
        } catch (e: UnknownHostException) {
            if (targetHost.isNotEmpty()) {
                SmartAiEngine.recordDomainResult(this, targetHost, false, System.currentTimeMillis() - startTime, SmartAiEngine.ErrorType.DNS_ERROR, e.message ?: "DNS error")
            }
        } catch (e: SocketTimeoutException) {
            if (targetHost.isNotEmpty()) {
                SmartAiEngine.recordDomainResult(this, targetHost, false, System.currentTimeMillis() - startTime, SmartAiEngine.ErrorType.TIMEOUT, e.message ?: "Timeout")
            }
        } catch (e: Exception) {
            if (targetHost.isNotEmpty()) {
                SmartAiEngine.recordDomainResult(
                    this, targetHost, false, System.currentTimeMillis() - startTime,
                    SmartAiEngine.ErrorType.CONNECT_FAIL, e.message ?: "SOCKS5 fail"
                )
            }
        } finally {
            activeConnections.decrementAndGet()
            ConnectedDevicesTracker.onConnectionClosed(clientIp)
            try { client.close() } catch (_: Exception) {}
        }
    }

    // ==================== HTTP / HTTPS / PAC / SETUP SERVER ====================
    private fun handleHttpClient(client: Socket) {
        val clientIp = client.inetAddress?.hostAddress ?: "unknown"
        if (ConnectedDevicesTracker.isBlocked(clientIp)) {
            RequestLogTracker.record(clientIp, RequestLogTracker.RouteType.BLOCKED, "HTTP", clientIp)
            try { client.close() } catch (_: Exception) {}
            return
        }

        activeConnections.incrementAndGet()
        ConnectedDevicesTracker.onConnectionOpened(clientIp)
        var targetHost = ""
        val startTime = System.currentTimeMillis()
        try {
            client.soTimeout = 30000
            val clientIn = BufferedInputStream(client.getInputStream())
            val clientOut = BufferedOutputStream(client.getOutputStream())

            val headerBytes = readHeaderBlock(clientIn) ?: return
            uploadBytes.addAndGet(headerBytes.size.toLong())
            ConnectedDevicesTracker.addBytes(clientIp, headerBytes.size.toLong())

            val headerText = headerBytes.toString(Charsets.ISO_8859_1)
            val lines = headerText.split("\r\n")
            if (lines.isEmpty()) return

            val uaHeader = lines.firstOrNull { it.startsWith("User-Agent:", ignoreCase = true) }
                ?.substringAfter(":")?.trim()
            ConnectedDevicesTracker.updateFromUserAgent(clientIp, uaHeader)

            val requestParts = lines[0].split(" ")
            if (requestParts.size < 2) return

            val method = requestParts[0]
            val target = requestParts[1]
            val rawHostHeader = lines.firstOrNull { it.startsWith("Host:", ignoreCase = true) }
                ?.substringAfter(":")?.trim()

            // Built-in local endpoints: handles both direct visits (GET /setup) and proxy-enabled visits (GET http://IP:PORT/setup)
            if (method.equals("GET", ignoreCase = true)) {
                val localPath = resolveLocalEndpointPath(target, rawHostHeader)
                if (localPath != null) {
                    when (localPath) {
                        "/proxy.pac", "/pac" -> servePacFile(clientOut)
                        "/setup", "/" -> serveSetupHtml(clientOut)
                        "/windows.bat" -> serveWindowsBat(clientOut)
                        else -> serveNotFound(clientOut)
                    }
                    return
                }
            }

            if (ProxyConfig.isAuthEnabled(this)) {
                val expectedUser = ProxyConfig.getUsername(this)
                val expectedPass = ProxyConfig.getPassword(this)
                if (expectedUser.isNotEmpty()) {
                    val expectedToken = Base64.encodeToString(
                        "$expectedUser:$expectedPass".toByteArray(Charsets.UTF_8),
                        Base64.NO_WRAP
                    )
                    val authHeader = lines.firstOrNull {
                        it.startsWith("Proxy-Authorization:", ignoreCase = true)
                    }?.substringAfter(":")?.trim()

                    if (authHeader != "Basic $expectedToken") {
                        SmartAiEngine.recordEvent(SmartAiEngine.ErrorType.AUTH_407, target, "Invalid proxy auth")
                        val response = "HTTP/1.1 407 Proxy Authentication Required\r\n" +
                            "Proxy-Authenticate: Basic realm=\"SmartProxy\"\r\n" +
                            "Content-Length: 0\r\n\r\n"
                        clientOut.write(response.toByteArray(Charsets.ISO_8859_1))
                        clientOut.flush()
                        return
                    }
                }
            }

            val connectTarget: Pair<String, Int>?
            val parsedHttpUrl: URL?
            if (method.equals("CONNECT", ignoreCase = true)) {
                val hp = parseHostPort(target, 443)
                targetHost = hp.first
                connectTarget = hp
                parsedHttpUrl = null
            } else {
                val url = if (target.startsWith("http://", ignoreCase = true) || target.startsWith("https://", ignoreCase = true)) {
                    URL(target)
                } else {
                    val hostHeader = rawHostHeader ?: return
                    URL("http://$hostHeader$target")
                }
                targetHost = url.host
                connectTarget = null
                parsedHttpUrl = url
            }

            val targetPort = connectTarget?.second ?: run {
                val u = parsedHttpUrl!!
                if (u.port != -1) u.port else if (u.protocol.equals("https", true)) 443 else 80
            }

            // Guard against infinite self-proxy loops
            if (ProxyConfig.isSelfProxyTarget(targetHost, targetPort, activePort, activeSocksPort)) {
                val body = "SmartProxy: Loopback proxy request rejected."
                val response = "HTTP/1.1 400 Bad Request\r\nContent-Type: text/plain\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                clientOut.write(response.toByteArray(Charsets.ISO_8859_1))
                clientOut.flush()
                return
            }

            val isDirectTarget = SmartAiEngine.shouldBypassVpn(this, targetHost)
            if (!isDirectTarget && ProxyConfig.isKillSwitchEnabled(this) && !ProxyConfig.isVpnActive(this)) {
                SmartAiEngine.recordEvent(SmartAiEngine.ErrorType.KILL_SWITCH_503, targetHost, "VPN disconnected")
                RequestLogTracker.record(targetHost, RequestLogTracker.RouteType.BLOCKED, "HTTP", clientIp)
                val body = "SmartProxy Kill Switch: VPN is disconnected."
                val response = "HTTP/1.1 503 Service Unavailable\r\n" +
                    "Content-Type: text/plain\r\n" +
                    "Content-Length: ${body.length}\r\n" +
                    "Connection: close\r\n\r\n$body"
                clientOut.write(response.toByteArray(Charsets.ISO_8859_1))
                clientOut.flush()
                return
            }

            if (connectTarget != null) {
                val (remoteSocket, usedDirect) = openRemoteSocket(targetHost, targetPort)
                remoteSocket.use { remote ->
                    SmartAiEngine.recordDomainResult(this, targetHost, true, System.currentTimeMillis() - startTime)
                    RequestLogTracker.record(
                        targetHost,
                        if (usedDirect) RequestLogTracker.RouteType.DIRECT else RequestLogTracker.RouteType.PROXY,
                        "HTTPS",
                        clientIp
                    )

                    clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                    clientOut.flush()

                    tunnelSockets(client, remote, clientIn, clientOut, clientIp)
                }
            } else {
                val url = parsedHttpUrl!!
                val (remoteSocket, usedDirect) = openRemoteSocket(targetHost, targetPort)
                remoteSocket.use { remote ->
                    SmartAiEngine.recordDomainResult(this, targetHost, true, System.currentTimeMillis() - startTime)
                    RequestLogTracker.record(
                        targetHost,
                        if (usedDirect) RequestLogTracker.RouteType.DIRECT else RequestLogTracker.RouteType.PROXY,
                        "HTTP",
                        clientIp
                    )

                    val remoteOut = BufferedOutputStream(remote.getOutputStream())
                    val path = if (url.file.isNullOrEmpty()) "/" else url.file
                    val firstLine = "$method $path ${if (requestParts.size > 2) requestParts[2] else "HTTP/1.1"}\r\n"
                    val rewrittenHeaders = buildString {
                        append(firstLine)
                        for (i in 1 until lines.size) {
                            val line = lines[i]
                            if (line.isNotEmpty() &&
                                !line.startsWith("Proxy-Connection:", ignoreCase = true) &&
                                !line.startsWith("Proxy-Authorization:", ignoreCase = true) &&
                                !line.startsWith("Connection:", ignoreCase = true)
                            ) {
                                append(line).append("\r\n")
                            }
                        }
                        append("Connection: close\r\n\r\n")
                    }

                    val outBytes = rewrittenHeaders.toByteArray(Charsets.ISO_8859_1)
                    remoteOut.write(outBytes)
                    remoteOut.flush()

                    tunnelSockets(client, remote, clientIn, clientOut, clientIp)
                }
            }
        } catch (e: UnknownHostException) {
            if (targetHost.isNotEmpty()) {
                SmartAiEngine.recordDomainResult(this, targetHost, false, System.currentTimeMillis() - startTime, SmartAiEngine.ErrorType.DNS_ERROR, e.message ?: "DNS error")
            }
        } catch (e: SocketTimeoutException) {
            if (targetHost.isNotEmpty()) {
                SmartAiEngine.recordDomainResult(this, targetHost, false, System.currentTimeMillis() - startTime, SmartAiEngine.ErrorType.TIMEOUT, e.message ?: "Timeout")
            }
        } catch (e: Exception) {
            if (targetHost.isNotEmpty()) {
                SmartAiEngine.recordDomainResult(this, targetHost, false, System.currentTimeMillis() - startTime, SmartAiEngine.ErrorType.CONNECT_FAIL, e.message ?: "Connect failed")
            }
        } finally {
            activeConnections.decrementAndGet()
            ConnectedDevicesTracker.onConnectionClosed(clientIp)
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun parseHostPort(rawTarget: String, defaultPort: Int): Pair<String, Int> {
        val t = rawTarget.trim()
        if (t.startsWith("[")) {
            val closeIdx = t.indexOf(']')
            if (closeIdx > 1) {
                val host = t.substring(1, closeIdx)
                val port = if (closeIdx + 2 <= t.length && t[closeIdx + 1] == ':') {
                    t.substring(closeIdx + 2).toIntOrNull() ?: defaultPort
                } else defaultPort
                return host to port
            }
        }
        val colonIdx = t.lastIndexOf(':')
        return if (colonIdx > 0 && t.indexOf(':') == colonIdx) {
            val host = t.substring(0, colonIdx)
            val port = t.substring(colonIdx + 1).toIntOrNull() ?: defaultPort
            host to port
        } else {
            t to defaultPort
        }
    }

    /**
     * Resolves built-in local HTTP paths (/proxy.pac, /pac, /setup, /windows.bat, /) whether
     * accessed directly or while the browser's HTTP proxy is already pointing at SmartProxy.
     */
    private fun resolveLocalEndpointPath(target: String, rawHostHeader: String?): String? {
        if (target.startsWith("/")) {
            val cleanPath = target.substringBefore("?")
            if (cleanPath == "/proxy.pac" || cleanPath == "/pac" || cleanPath == "/setup" || cleanPath == "/windows.bat") {
                return cleanPath
            }
            if (cleanPath == "/") {
                if (rawHostHeader.isNullOrBlank()) return "/"
                val (hHost, hPort) = parseHostPort(rawHostHeader, activePort)
                if (ProxyConfig.isSelfProxyTarget(hHost, hPort, activePort, activeSocksPort)) {
                    return "/"
                }
            }
            return null
        }

        if (target.startsWith("http://", ignoreCase = true) || target.startsWith("https://", ignoreCase = true)) {
            val parsed = try { URL(target) } catch (_: Exception) { null } ?: return null
            val port = if (parsed.port != -1) parsed.port else parsed.defaultPort
            if (ProxyConfig.isSelfProxyTarget(parsed.host, port, activePort, activeSocksPort)) {
                return parsed.path.ifEmpty { "/" }
            }
        }
        return null
    }

    private fun serveNotFound(clientOut: OutputStream) {
        val body = "SmartProxy: Endpoint not found."
        val headers = "HTTP/1.1 404 Not Found\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
        clientOut.write(headers.toByteArray(Charsets.ISO_8859_1))
        clientOut.flush()
    }

    private fun servePacFile(clientOut: OutputStream) {
        val ip = ProxyConfig.getLocalHotspotIp() ?: "192.168.43.1"
        val pacScript = SmartAiEngine.generatePacScript(this, ip, activePort)
        val pacBytes = pacScript.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: application/x-ns-proxy-autoconfig\r\n" +
            "Cache-Control: no-cache, no-store, must-revalidate\r\n" +
            "Content-Length: ${pacBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        clientOut.write(headers.toByteArray(Charsets.ISO_8859_1))
        clientOut.write(pacBytes)
        clientOut.flush()
    }

    private fun serveSetupHtml(clientOut: OutputStream) {
        val ip = ProxyConfig.getLocalHotspotIp() ?: "192.168.43.1"
        val html = """
            <!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>SmartProxy Setup</title>
            <style>body{background:#000;color:#fff;font-family:sans-serif;text-align:center;padding:32px 16px}
            .card{background:#111;border:1px solid #222;border-radius:16px;padding:24px;max-width:460px;margin:auto}
            .btn{display:inline-block;background:#C6FF00;color:#000;padding:14px 24px;border-radius:28px;text-decoration:none;font-weight:bold;margin:12px 0}
            code{background:#1e1e1e;padding:4px 8px;border-radius:6px;color:#C6FF00;word-break:break-all}</style></head>
            <body><div class="card"><h2>SmartProxy Quick Setup</h2>
            <p>HTTP Proxy: <code>$ip:$activePort</code></p>
            <p>SOCKS5 Proxy: <code>$ip:$activeSocksPort</code></p>
            <p>Smart PAC URL: <code>http://$ip:$activePort/proxy.pac</code></p>
            <a class="btn" href="/windows.bat">Download Windows 1-Click Setup (.bat)</a>
            <p style="color:#888;font-size:12px">Run the .bat file on Windows to toggle Smart PAC (bypassing Iranian &amp; office sites automatically).</p>
            </div></body></html>
        """.trimIndent()
        val bytes = html.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        clientOut.write(headers.toByteArray(Charsets.ISO_8859_1))
        clientOut.write(bytes)
        clientOut.flush()
    }

    private fun serveWindowsBat(clientOut: OutputStream) {
        val ip = ProxyConfig.getLocalHotspotIp() ?: "192.168.43.1"
        val pacUrl = "http://$ip:$activePort/proxy.pac"
        val bat = """
            @echo off
            title SmartProxy Windows Setup
            echo ========================================
            echo   SmartProxy 1-Click Windows Setup
            echo ========================================
            echo 1. Enable Smart PAC (Bypass Iranian/Office sites)
            echo 2. Disable Proxy (Restore Direct Internet)
            set /p ch=Choose [1 or 2]: 
            if "%ch%"=="1" (
                reg add "HKCU\Software\Microsoft\Windows\CurrentVersion\Internet Settings" /v AutoConfigURL /t REG_SZ /d "$pacUrl" /f
                reg add "HKCU\Software\Microsoft\Windows\CurrentVersion\Internet Settings" /v ProxyEnable /t REG_DWORD /d 0 /f
                echo Smart PAC enabled: $pacUrl
            ) else (
                reg delete "HKCU\Software\Microsoft\Windows\CurrentVersion\Internet Settings" /v AutoConfigURL /f 2>nul
                reg add "HKCU\Software\Microsoft\Windows\CurrentVersion\Internet Settings" /v ProxyEnable /t REG_DWORD /d 0 /f
                echo Proxy disabled.
            )
            pause
        """.trimIndent().replace("\n", "\r\n")
        val bytes = bat.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Disposition: attachment; filename=\"SmartProxy-Windows-Setup.bat\"\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        clientOut.write(headers.toByteArray(Charsets.ISO_8859_1))
        clientOut.write(bytes)
        clientOut.flush()
    }

    private fun readHeaderBlock(input: InputStream): ByteArray? {
        val buffer = ByteArrayOutputStream()
        var matched = 0
        val target = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        var b: Int
        while (input.read().also { b = it } != -1) {
            buffer.write(b)
            if (b.toByte() == target[matched]) {
                matched++
                if (matched == 4) return buffer.toByteArray()
            } else {
                matched = if (b.toByte() == target[0]) 1 else 0
            }
            if (buffer.size() > 65536) return null
        }
        return null
    }

    private fun tunnelSockets(
        client: Socket,
        remote: Socket,
        clientIn: InputStream,
        clientOut: OutputStream,
        clientIp: String
    ) {
        try { client.soTimeout = 120000 } catch (_: Exception) {}
        try { remote.soTimeout = 120000 } catch (_: Exception) {}

        val remoteIn = remote.getInputStream()
        val remoteOut = remote.getOutputStream()

        val t1 = executor.submit {
            pipe(clientIn, remoteOut, uploadBytes, clientIp, client, remote)
            try { remote.shutdownOutput() } catch (_: Exception) {}
        }
        pipe(remoteIn, clientOut, downloadBytes, clientIp, client, remote)
        try { client.shutdownOutput() } catch (_: Exception) {}
        try { t1.get(15, TimeUnit.SECONDS) } catch (_: Exception) {}
        try { remote.close() } catch (_: Exception) {}
    }

    private fun pipe(
        input: InputStream,
        output: OutputStream,
        counter: AtomicLong,
        clientIp: String,
        clientSocket: Socket,
        remoteSocket: Socket
    ) {
        val buf = ByteArray(16384)
        try {
            var n = 0
            while (isRunning && input.read(buf).also { n = it } != -1) {
                if (ConnectedDevicesTracker.isBlocked(clientIp)) {
                    try { clientSocket.close() } catch (_: Exception) {}
                    try { remoteSocket.close() } catch (_: Exception) {}
                    break
                }
                output.write(buf, 0, n)
                output.flush()
                counter.addAndGet(n.toLong())
                ConnectedDevicesTracker.addBytes(clientIp, n.toLong())

                val limitKb = ProxyConfig.getSpeedLimitKb(this)
                if (limitKb > 0) {
                    ConnectedDevicesTracker.throttleDeviceIfNeeded(clientIp, n, limitKb)
                }
            }
        } catch (_: Exception) {}
    }

    private fun buildNotification(): Notification {
        val geo = GeoIpDetector.lastDetected
        val geoText = if (geo != null) "${geo.flag} ${geo.country}" else "HTTP:$activePort / SOCKS:$activeSocksPort"
        val title = if (ProxyConfig.isKillSwitchEnabled(this) && !ProxyConfig.isVpnActive(this)) {
            "SmartProxy • VPN Disconnected"
        } else {
            "SmartProxy Online • $geoText"
        }
        val devCount = ConnectedDevicesTracker.getDevicesSnapshot().size
        val text = "↓ ${ProxyConfig.formatBytes(downloadSpeedBps)}/s  ↑ ${ProxyConfig.formatBytes(uploadSpeedBps)}/s  •  $devCount dev"

        val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(this, 0, openAppIntent, piFlags)

        val stopIntent = Intent(this, ProxyService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(this, 1, stopIntent, piFlags)
        val stopLabel = if (ProxyConfig.isPersianLocale(this)) "توقف" else "Stop"

        return NotificationCompat.Builder(this, "smart_proxy_channel")
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_smart_proxy_tile)
            .setContentIntent(contentPendingIntent)
            .addAction(0, stopLabel, stopPendingIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun startForegroundNotification() {
        val channelId = "smart_proxy_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "SmartProxy Service", NotificationManager.IMPORTANCE_LOW)
            nm.createNotificationChannel(channel)
        }
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, 1, buildNotification(), fgType)
    }

    private fun updateNotification() {
        if (!isRunning) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(1, buildNotification())
    }

    override fun onDestroy() {
        isRunning = false
        listenerGeneration.incrementAndGet()
        statsScheduler?.shutdownNow()
        vpnCallback?.let {
            try {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.unregisterNetworkCallback(it)
            } catch (_: Exception) {}
        }
        try { httpServerSocket?.close() } catch (_: Exception) {}
        try { socksServerSocket?.close() } catch (_: Exception) {}
        executor.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
