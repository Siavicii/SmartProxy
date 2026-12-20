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
import android.os.SystemClock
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
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class ProxyService : Service() {

    companion object {
        const val ACTION_STOP = "com.smart.proxy.ACTION_STOP"
        private const val DATA_SAVER_BULK_KBPS = 24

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

    private data class UpstreamResult(
        val socket: Socket,
        val usedDirect: Boolean,
        val wasHealed: Boolean
    )

    private val ipv4LiteralRegex = Regex("""^\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}$""")

    @Volatile
    private var httpServerSocket: ServerSocket? = null
    @Volatile
    private var socksServerSocket: ServerSocket? = null
    private var boundHttpPort: Int = -1
    private var boundSocksPort: Int = -1
    private val listenerGeneration = AtomicInteger(0)

    // Dedicated control pool for server accept loops & GeoIP (never starved by client tunnels)
    private val controlExecutor = Executors.newFixedThreadPool(4)

    // Bounded autoscaling worker pool (2 threads per active tunnel -> supports ~90 concurrent tunnels safely)
    private val workerPool = ThreadPoolExecutor(
        12,
        192,
        45L,
        TimeUnit.SECONDS,
        SynchronousQueue()
    ).apply {
        allowCoreThreadTimeOut(true)
    }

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
            SmartAiEngine.autoHealedCount.set(0)
            SmartAiEngine.sniExtractedCount.set(0)
            SmartAiEngine.dataSavedHits.set(0)
            SmartAiEngine.threatsBlockedCount.set(0)
            ConnectedDevicesTracker.clear()
            RequestLogTracker.clear()
            registerUniversalVpnWatcher()
            startStatsLoop()
            controlExecutor.execute {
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
        controlExecutor.execute { startHttpServer(httpPort, gen) }
        controlExecutor.execute { startSocks5Server(socksPort, gen) }
    }

    private fun dispatchClientWorker(clientSocket: Socket, handler: (Socket) -> Unit) {
        try {
            workerPool.execute { handler(clientSocket) }
        } catch (_: RejectedExecutionException) {
            try { clientSocket.close() } catch (_: Exception) {}
        }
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
                    controlExecutor.execute {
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
        var lastTickMs = SystemClock.elapsedRealtime()
        statsScheduler?.scheduleWithFixedDelay({
            val nowMs = SystemClock.elapsedRealtime()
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
                dispatchClientWorker(clientSocket) { handleHttpClient(it) }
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
                dispatchClientWorker(clientSocket) { handleSocks5Client(it) }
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

    private fun isRawPublicIpLiteral(host: String): Boolean {
        val clean = host.trim().removeSurrounding("[", "]")
        if (ipv4LiteralRegex.matches(clean)) {
            return !clean.startsWith("127.") && !ProxyConfig.isRfc1918PrivateIpv4(clean)
        }
        return clean.contains(":") && clean != "::1" && !clean.startsWith("fe80:", true)
    }

    private fun connectViaDirectNetwork(directNet: Network, connectHost: String, port: Int, timeoutMs: Int): Socket {
        val sock = directNet.socketFactory.createSocket()
        try {
            val resolvedIp = directNet.getByName(connectHost)
            sock.connect(InetSocketAddress(resolvedIp, port), timeoutMs)
            return sock
        } catch (e: Exception) {
            try { sock.close() } catch (_: Exception) {}
            throw e
        }
    }

    private fun connectViaDefaultTunnel(connectHost: String, port: Int, timeoutMs: Int): Socket {
        val sock = Socket()
        try {
            sock.connect(InetSocketAddress(connectHost, port), timeoutMs)
            return sock
        } catch (e: Exception) {
            try { sock.close() } catch (_: Exception) {}
            throw e
        }
    }

    /**
     * Opens upstream socket using routingHost (which may come from TLS SNI!) for split-tunnel rules,
     * with AI Smart Failover & Self-Healing if the primary path fails or resets.
     */
    private fun openRemoteSocket(
        connectHost: String,
        port: Int,
        routingHost: String = connectHost,
        forceVpnOnly: Boolean = false
    ): UpstreamResult {
        val cleanConnect = connectHost.trim().removeSurrounding("[", "]")
        val cleanRoute = routingHost.trim().removeSurrounding("[", "]").lowercase(Locale.US)
        val failoverEnabled = ProxyConfig.isSmartFailoverEnabled(this)

        if (forceVpnOnly) {
            val vpnSock = connectViaDefaultTunnel(cleanConnect, port, 14000)
            return UpstreamResult(vpnSock, usedDirect = false, wasHealed = true)
        }

        val wantBypass = ProxyConfig.isDirectSocketBypassEnabled(this) &&
            SmartAiEngine.shouldBypassVpn(this, cleanRoute)

        if (wantBypass) {
            val directNet = ProxyConfig.getUnderlyingDirectNetwork(this)
            if (directNet != null) {
                try {
                    val directSock = connectViaDirectNetwork(directNet, cleanConnect, port, 9000)
                    return UpstreamResult(directSock, usedDirect = true, wasHealed = false)
                } catch (directErr: Exception) {
                    // If Direct route fails/resets on a non-.ir external domain & VPN is active, auto-heal via VPN!
                    val canFailoverToVpn = failoverEnabled &&
                        !cleanRoute.endsWith(".ir") &&
                        !ProxyConfig.isRfc1918PrivateIpv4(cleanConnect) &&
                        ProxyConfig.isVpnActive(this)
                    if (canFailoverToVpn) {
                        val vpnSock = connectViaDefaultTunnel(cleanConnect, port, 13000)
                        SmartAiEngine.promoteToProxyRoute(this, cleanRoute, "Direct fail -> VPN")
                        return UpstreamResult(vpnSock, usedDirect = false, wasHealed = true)
                    }
                    if (ProxyConfig.isKillSwitchEnabled(this) && !ProxyConfig.isVpnActive(this) && !cleanRoute.endsWith(".ir")) {
                        throw directErr
                    }
                }
            }
        }

        // Default / VPN Tunnel path
        return try {
            val normalSocket = connectViaDefaultTunnel(cleanConnect, port, 13000)
            UpstreamResult(normalSocket, usedDirect = false, wasHealed = false)
        } catch (vpnErr: Exception) {
            // If VPN tunnel blocked/failed on an Iranian (.ir) domain, auto-heal via underlying Direct network!
            val directNet = if (failoverEnabled && ProxyConfig.isDirectSocketBypassEnabled(this)) {
                ProxyConfig.getUnderlyingDirectNetwork(this)
            } else null
            if (directNet != null && cleanRoute.endsWith(".ir")) {
                val directSock = connectViaDirectNetwork(directNet, cleanConnect, port, 10000)
                SmartAiEngine.promoteToDirectRoute(this, cleanRoute, "VPN fail on .ir -> Direct")
                return UpstreamResult(directSock, usedDirect = true, wasHealed = true)
            }
            throw vpnErr
        }
    }

    // ==================== SOCKS5 SERVER (RFC 1928 & RFC 1929 + TLS SNI) ====================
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
        var effectiveHost = ""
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

            val reqVer = input.readUnsignedByte()
            val cmd = input.readUnsignedByte()
            input.readUnsignedByte() // RSV
            val atyp = input.readUnsignedByte()
            if (reqVer != 5 || cmd != 1) {
                output.write(byteArrayOf(0x05, 0x07, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                output.flush()
                return
            }

            targetHost = when (atyp) {
                1 -> {
                    val addr = ByteArray(4); input.readFully(addr)
                    InetAddress.getByAddress(addr).hostAddress ?: ""
                }
                3 -> {
                    val len = input.readUnsignedByte()
                    val dom = ByteArray(len); input.readFully(dom)
                    String(dom, Charsets.UTF_8)
                }
                4 -> {
                    val addr = ByteArray(16); input.readFully(addr)
                    InetAddress.getByAddress(addr).hostAddress ?: ""
                }
                else -> return
            }
            val port = input.readUnsignedShort()
            effectiveHost = targetHost

            if (ProxyConfig.isSelfProxyTarget(targetHost, port, activePort, activeSocksPort)) {
                output.write(byteArrayOf(0x05, 0x02, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                output.flush()
                return
            }

            // Zero-MITM TLS SNI Inspection when client connects by raw IP (ATYP 1 or 4)
            var sniReplyAlreadySent = false
            var peekedPayload = ByteArray(0)
            var routeTag = ""

            if (isRawPublicIpLiteral(targetHost)) {
                output.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                output.flush()
                sniReplyAlreadySent = true

                val peek = TlsSniExtractor.peekClientHostname(client, input, timeoutMs = 450)
                peekedPayload = peek.bufferedBytes
                if (peekedPayload.isNotEmpty()) {
                    uploadBytes.addAndGet(peekedPayload.size.toLong())
                    ConnectedDevicesTracker.addBytes(clientIp, peekedPayload.size.toLong())
                }
                if (!peek.extractedHost.isNullOrEmpty()) {
                    effectiveHost = peek.extractedHost
                    routeTag = "SNI"
                    SmartAiEngine.sniExtractedCount.incrementAndGet()
                }
            }

            // 1. Per-Device AI Threat & Malware DGA Shield
            if (SmartAiEngine.shouldBlockThreat(this, effectiveHost, clientIp)) {
                RequestLogTracker.record(effectiveHost, RequestLogTracker.RouteType.BLOCKED, "SOCKS5", clientIp, "THREAT")
                if (!sniReplyAlreadySent) {
                    output.write(byteArrayOf(0x05, 0x02, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                    output.flush()
                }
                return
            }

            // 2. AI Hotspot Data Saver
            val saverDecision = SmartAiEngine.evaluateDataSaver(this, effectiveHost)
            if (saverDecision == SmartAiEngine.DataSaverDecision.BLOCK_TELEMETRY) {
                RequestLogTracker.record(effectiveHost, RequestLogTracker.RouteType.SAVED, "SOCKS5", clientIp, "SAVER")
                if (!sniReplyAlreadySent) {
                    output.write(byteArrayOf(0x05, 0x02, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                    output.flush()
                }
                return
            }
            val routeThrottleKb = if (saverDecision == SmartAiEngine.DataSaverDecision.THROTTLE_BULK) DATA_SAVER_BULK_KBPS else 0

            // 3. Smart Kill Switch
            val isDirectTarget = SmartAiEngine.shouldBypassVpn(this, effectiveHost)
            if (!isDirectTarget && ProxyConfig.isKillSwitchEnabled(this) && !ProxyConfig.isVpnActive(this)) {
                SmartAiEngine.recordEvent(SmartAiEngine.ErrorType.KILL_SWITCH_503, effectiveHost, "VPN disconnected")
                RequestLogTracker.record(effectiveHost, RequestLogTracker.RouteType.BLOCKED, "SOCKS5", clientIp)
                if (!sniReplyAlreadySent) {
                    output.write(byteArrayOf(0x05, 0x02, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                    output.flush()
                }
                return
            }

            val upstream = openRemoteSocket(targetHost, port, routingHost = effectiveHost)
            upstream.socket.use { remote ->
                SmartAiEngine.recordDomainResult(this, effectiveHost, true, System.currentTimeMillis() - startTime)
                val loggedRoute = when {
                    routeThrottleKb > 0 -> RequestLogTracker.RouteType.SAVED
                    upstream.wasHealed -> RequestLogTracker.RouteType.HEALED
                    upstream.usedDirect -> RequestLogTracker.RouteType.DIRECT
                    else -> RequestLogTracker.RouteType.PROXY
                }
                RequestLogTracker.record(effectiveHost, loggedRoute, "SOCKS5", clientIp, routeTag)

                if (!sniReplyAlreadySent) {
                    output.write(byteArrayOf(0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                    output.flush()
                } else if (peekedPayload.isNotEmpty()) {
                    val rOut = remote.getOutputStream()
                    rOut.write(peekedPayload)
                    rOut.flush()
                }

                tunnelSockets(client, remote, input, output, clientIp, routeThrottleKb)
            }
        } catch (e: UnknownHostException) {
            SmartAiEngine.onClientConnectionFailure(this, clientIp, effectiveHost)
            if (effectiveHost.isNotEmpty()) {
                SmartAiEngine.recordDomainResult(this, effectiveHost, false, System.currentTimeMillis() - startTime, SmartAiEngine.ErrorType.DNS_ERROR, e.message ?: "DNS error")
            }
        } catch (e: SocketTimeoutException) {
            SmartAiEngine.onClientConnectionFailure(this, clientIp, effectiveHost)
            if (effectiveHost.isNotEmpty()) {
                SmartAiEngine.recordDomainResult(this, effectiveHost, false, System.currentTimeMillis() - startTime, SmartAiEngine.ErrorType.TIMEOUT, e.message ?: "Timeout")
            }
        } catch (e: Exception) {
            SmartAiEngine.onClientConnectionFailure(this, clientIp, effectiveHost)
            if (effectiveHost.isNotEmpty()) {
                SmartAiEngine.recordDomainResult(
                    this, effectiveHost, false, System.currentTimeMillis() - startTime,
                    SmartAiEngine.ErrorType.CONNECT_FAIL, e.message ?: "SOCKS5 fail"
                )
            }
        } finally {
            activeConnections.decrementAndGet()
            ConnectedDevicesTracker.onConnectionClosed(clientIp)
            try { client.close() } catch (_: Exception) {}
        }
    }

    // ==================== HTTP / HTTPS / PAC / SETUP / iOS PROFILE SERVER ====================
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
        var effectiveHost = ""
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

            // Built-in local endpoints: PAC, Setup Web Portal, Windows .bat, and iOS/macOS .mobileconfig
            if (method.equals("GET", ignoreCase = true)) {
                val localPath = resolveLocalEndpointPath(target, rawHostHeader)
                if (localPath != null) {
                    when (localPath) {
                        "/proxy.pac", "/pac" -> servePacFile(clientOut)
                        "/setup", "/" -> serveSetupHtml(clientOut)
                        "/windows.bat" -> serveWindowsBat(clientOut)
                        "/apple.mobileconfig", "/ios.mobileconfig" -> serveAppleMobileConfig(clientOut)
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
            effectiveHost = targetHost

            val targetPort = connectTarget?.second ?: run {
                val u = parsedHttpUrl!!
                if (u.port != -1) u.port else if (u.protocol.equals("https", true)) 443 else 80
            }

            if (ProxyConfig.isSelfProxyTarget(targetHost, targetPort, activePort, activeSocksPort)) {
                val body = "SmartProxy: Loopback proxy request rejected."
                val response = "HTTP/1.1 400 Bad Request\r\nContent-Type: text/plain\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                clientOut.write(response.toByteArray(Charsets.ISO_8859_1))
                clientOut.flush()
                return
            }

            // Zero-MITM TLS SNI Inspection when HTTP CONNECT targets a raw public IP
            var connect200AlreadySent = false
            var peekedPayload = ByteArray(0)
            var routeTag = ""

            if (connectTarget != null && isRawPublicIpLiteral(targetHost)) {
                clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                clientOut.flush()
                connect200AlreadySent = true

                val peek = TlsSniExtractor.peekClientHostname(client, clientIn, timeoutMs = 450)
                peekedPayload = peek.bufferedBytes
                if (peekedPayload.isNotEmpty()) {
                    uploadBytes.addAndGet(peekedPayload.size.toLong())
                    ConnectedDevicesTracker.addBytes(clientIp, peekedPayload.size.toLong())
                }
                if (!peek.extractedHost.isNullOrEmpty()) {
                    effectiveHost = peek.extractedHost
                    routeTag = "SNI"
                    SmartAiEngine.sniExtractedCount.incrementAndGet()
                }
            }

            // 1. Per-Device AI Threat & Malware DGA Shield
            if (SmartAiEngine.shouldBlockThreat(this, effectiveHost, clientIp)) {
                RequestLogTracker.record(effectiveHost, RequestLogTracker.RouteType.BLOCKED, if (connectTarget != null) "HTTPS" else "HTTP", clientIp, "THREAT")
                if (!connect200AlreadySent) {
                    val body = "SmartProxy AI Threat Guard: Domain blocked."
                    val response = "HTTP/1.1 403 Forbidden\r\nContent-Type: text/plain\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                    clientOut.write(response.toByteArray(Charsets.ISO_8859_1))
                    clientOut.flush()
                }
                return
            }

            // 2. AI Hotspot Data Saver
            val saverDecision = SmartAiEngine.evaluateDataSaver(this, effectiveHost)
            if (saverDecision == SmartAiEngine.DataSaverDecision.BLOCK_TELEMETRY) {
                RequestLogTracker.record(effectiveHost, RequestLogTracker.RouteType.SAVED, if (connectTarget != null) "HTTPS" else "HTTP", clientIp, "SAVER")
                if (!connect200AlreadySent) {
                    clientOut.write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                    clientOut.flush()
                }
                return
            }
            val routeThrottleKb = if (saverDecision == SmartAiEngine.DataSaverDecision.THROTTLE_BULK) DATA_SAVER_BULK_KBPS else 0

            // 3. Smart Kill Switch
            val isDirectTarget = SmartAiEngine.shouldBypassVpn(this, effectiveHost)
            if (!isDirectTarget && ProxyConfig.isKillSwitchEnabled(this) && !ProxyConfig.isVpnActive(this)) {
                SmartAiEngine.recordEvent(SmartAiEngine.ErrorType.KILL_SWITCH_503, effectiveHost, "VPN disconnected")
                RequestLogTracker.record(effectiveHost, RequestLogTracker.RouteType.BLOCKED, "HTTP", clientIp)
                if (!connect200AlreadySent) {
                    val body = "SmartProxy Kill Switch: VPN is disconnected."
                    val response = "HTTP/1.1 503 Service Unavailable\r\n" +
                        "Content-Type: text/plain\r\n" +
                        "Content-Length: ${body.length}\r\n" +
                        "Connection: close\r\n\r\n$body"
                    clientOut.write(response.toByteArray(Charsets.ISO_8859_1))
                    clientOut.flush()
                }
                return
            }

            if (connectTarget != null) {
                val upstream = openRemoteSocket(targetHost, targetPort, routingHost = effectiveHost)
                upstream.socket.use { remote ->
                    SmartAiEngine.recordDomainResult(this, effectiveHost, true, System.currentTimeMillis() - startTime)
                    val loggedRoute = when {
                        routeThrottleKb > 0 -> RequestLogTracker.RouteType.SAVED
                        upstream.wasHealed -> RequestLogTracker.RouteType.HEALED
                        upstream.usedDirect -> RequestLogTracker.RouteType.DIRECT
                        else -> RequestLogTracker.RouteType.PROXY
                    }
                    RequestLogTracker.record(effectiveHost, loggedRoute, "HTTPS", clientIp, routeTag)

                    if (!connect200AlreadySent) {
                        clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                        clientOut.flush()
                    } else if (peekedPayload.isNotEmpty()) {
                        val rOut = remote.getOutputStream()
                        rOut.write(peekedPayload)
                        rOut.flush()
                    }

                    tunnelSockets(client, remote, clientIn, clientOut, clientIp, routeThrottleKb)
                }
            } else {
                val url = parsedHttpUrl!!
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

                var upstream = openRemoteSocket(targetHost, targetPort, routingHost = effectiveHost)
                var initialRespChunk: ByteArray? = null

                // AI Anti-Sanction HTTP 403/451 Auto-Retry for GET/HEAD over Direct route
                val canInspectSanction = upstream.usedDirect &&
                    ProxyConfig.isSmartFailoverEnabled(this) &&
                    !effectiveHost.endsWith(".ir", ignoreCase = true) &&
                    (method.equals("GET", true) || method.equals("HEAD", true)) &&
                    ProxyConfig.isVpnActive(this)

                if (canInspectSanction) {
                    try {
                        val rOut = BufferedOutputStream(upstream.socket.getOutputStream())
                        rOut.write(outBytes)
                        rOut.flush()
                        val peekBuf = ByteArray(24)
                        val rIn = upstream.socket.getInputStream()
                        val nRead = rIn.read(peekBuf)
                        if (nRead > 0) {
                            val statusPrefix = String(peekBuf, 0, nRead, Charsets.ISO_8859_1)
                            if (statusPrefix.startsWith("HTTP/1.1 403") || statusPrefix.startsWith("HTTP/1.0 403") ||
                                statusPrefix.startsWith("HTTP/1.1 451") || statusPrefix.startsWith("HTTP/1.0 451")
                            ) {
                                try { upstream.socket.close() } catch (_: Exception) {}
                                SmartAiEngine.promoteToProxyRoute(this, effectiveHost, "HTTP 403/451 sanction -> VPN")
                                upstream = openRemoteSocket(targetHost, targetPort, routingHost = effectiveHost, forceVpnOnly = true)
                            } else {
                                initialRespChunk = peekBuf.copyOf(nRead)
                            }
                        }
                    } catch (_: Exception) {
                        try { upstream.socket.close() } catch (_: Exception) {}
                        SmartAiEngine.promoteToProxyRoute(this, effectiveHost, "HTTP reset -> VPN")
                        upstream = openRemoteSocket(targetHost, targetPort, routingHost = effectiveHost, forceVpnOnly = true)
                    }
                }

                upstream.socket.use { remote ->
                    SmartAiEngine.recordDomainResult(this, effectiveHost, true, System.currentTimeMillis() - startTime)
                    val loggedRoute = when {
                        routeThrottleKb > 0 -> RequestLogTracker.RouteType.SAVED
                        upstream.wasHealed -> RequestLogTracker.RouteType.HEALED
                        upstream.usedDirect -> RequestLogTracker.RouteType.DIRECT
                        else -> RequestLogTracker.RouteType.PROXY
                    }
                    RequestLogTracker.record(effectiveHost, loggedRoute, "HTTP", clientIp, if (upstream.wasHealed) "AI-HEAL" else "")

                    if (initialRespChunk != null) {
                        clientOut.write(initialRespChunk)
                        clientOut.flush()
                        downloadBytes.addAndGet(initialRespChunk.size.toLong())
                        ConnectedDevicesTracker.addBytes(clientIp, initialRespChunk.size.toLong())
                    } else {
                        val remoteOut = BufferedOutputStream(remote.getOutputStream())
                        remoteOut.write(outBytes)
                        remoteOut.flush()
                    }

                    tunnelSockets(client, remote, clientIn, clientOut, clientIp, routeThrottleKb)
                }
            }
        } catch (e: UnknownHostException) {
            SmartAiEngine.onClientConnectionFailure(this, clientIp, effectiveHost)
            if (effectiveHost.isNotEmpty()) {
                SmartAiEngine.recordDomainResult(this, effectiveHost, false, System.currentTimeMillis() - startTime, SmartAiEngine.ErrorType.DNS_ERROR, e.message ?: "DNS error")
            }
        } catch (e: SocketTimeoutException) {
            SmartAiEngine.onClientConnectionFailure(this, clientIp, effectiveHost)
            if (effectiveHost.isNotEmpty()) {
                SmartAiEngine.recordDomainResult(this, effectiveHost, false, System.currentTimeMillis() - startTime, SmartAiEngine.ErrorType.TIMEOUT, e.message ?: "Timeout")
            }
        } catch (e: Exception) {
            SmartAiEngine.onClientConnectionFailure(this, clientIp, effectiveHost)
            if (effectiveHost.isNotEmpty()) {
                SmartAiEngine.recordDomainResult(this, effectiveHost, false, System.currentTimeMillis() - startTime, SmartAiEngine.ErrorType.CONNECT_FAIL, e.message ?: "Connect failed")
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

    private fun resolveLocalEndpointPath(target: String, rawHostHeader: String?): String? {
        if (target.startsWith("/")) {
            val cleanPath = target.substringBefore("?")
            if (cleanPath == "/proxy.pac" || cleanPath == "/pac" || cleanPath == "/setup" ||
                cleanPath == "/windows.bat" || cleanPath == "/apple.mobileconfig" || cleanPath == "/ios.mobileconfig"
            ) {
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
            <!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>SmartProxy v2.0 Setup</title>
            <style>body{background:#000;color:#fff;font-family:sans-serif;text-align:center;padding:28px 16px}
            .card{background:#111;border:1px solid #222;border-radius:18px;padding:24px;max-width:480px;margin:auto}
            .btn{display:block;background:#C6FF00;color:#000;padding:14px 20px;border-radius:28px;text-decoration:none;font-weight:bold;margin:12px 0}
            .btn-apple{background:#fff;color:#000}
            code{background:#1e1e1e;padding:4px 8px;border-radius:6px;color:#C6FF00;word-break:break-all}</style></head>
            <body><div class="card"><h2>SmartProxy v2.0 Quick Setup</h2>
            <p>HTTP Proxy: <code>$ip:$activePort</code></p>
            <p>SOCKS5 Proxy: <code>$ip:$activeSocksPort</code></p>
            <p>Smart PAC URL: <code>http://$ip:$activePort/proxy.pac</code></p>
            <a class="btn" href="/windows.bat">💻 Windows 1-Click Setup (.bat)</a>
            <a class="btn btn-apple" href="/apple.mobileconfig">🍎 iPhone / iPad / Mac 1-Click Profile</a>
            <p style="color:#888;font-size:12px">On iOS/macOS: tap the Apple button, then go to Settings &rarr; Profile Downloaded &rarr; Install to enable Smart PAC automatically.</p>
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

    /**
     * Generates a standards-compliant Apple Configuration Profile (.mobileconfig) so iPhone, iPad,
     * and macOS users can install Smart PAC split-tunneling in 1 click without manual typing.
     */
    private fun serveAppleMobileConfig(clientOut: OutputStream) {
        val ip = ProxyConfig.getLocalHotspotIp() ?: "192.168.43.1"
        val pacUrl = "http://$ip:$activePort/proxy.pac"
        val rootUuid = UUID.nameUUIDFromBytes("smartproxy-profile-$ip:$activePort".toByteArray()).toString().uppercase(Locale.US)
        val payloadUuid = UUID.nameUUIDFromBytes("smartproxy-payload-$ip:$activePort".toByteArray()).toString().uppercase(Locale.US)

        val mobileConfig = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            <plist version="1.0">
            <dict>
                <key>PayloadContent</key>
                <array>
                    <dict>
                        <key>PayloadDescription</key>
                        <string>Configures SmartProxy Automatic Split-Tunneling PAC ($ip:$activePort)</string>
                        <key>PayloadDisplayName</key>
                        <string>SmartProxy Smart PAC</string>
                        <key>PayloadIdentifier</key>
                        <string>com.smart.proxy.pac.payload</string>
                        <key>PayloadType</key>
                        <string>com.apple.proxy.http.global</string>
                        <key>PayloadUUID</key>
                        <string>$payloadUuid</string>
                        <key>PayloadVersion</key>
                        <integer>1</integer>
                        <key>ProxyCaptiveLoginAllowed</key>
                        <true/>
                        <key>ProxyPACFallbackAllowed</key>
                        <true/>
                        <key>ProxyPACURL</key>
                        <string>$pacUrl</string>
                        <key>ProxyType</key>
                        <string>Auto</string>
                    </dict>
                </array>
                <key>PayloadDescription</key>
                <string>Routes filtered &amp; sanctioned sites through SmartProxy while bypassing Iranian &amp; local sites directly. Remove anytime in Settings &gt; VPN &amp; Device Management.</string>
                <key>PayloadDisplayName</key>
                <string>SmartProxy ($ip:$activePort)</string>
                <key>PayloadIdentifier</key>
                <string>com.smart.proxy.pac.profile</string>
                <key>PayloadOrganization</key>
                <string>SmartProxy</string>
                <key>PayloadRemovalDisallowed</key>
                <false/>
                <key>PayloadType</key>
                <string>Configuration</string>
                <key>PayloadUUID</key>
                <string>$rootUuid</string>
                <key>PayloadVersion</key>
                <integer>1</integer>
            </dict>
            </plist>
        """.trimIndent()

        val bytes = mobileConfig.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: application/x-apple-aspen-config; charset=utf-8\r\n" +
            "Content-Disposition: attachment; filename=\"SmartProxy-Apple.mobileconfig\"\r\n" +
            "Cache-Control: no-cache\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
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
        clientIp: String,
        routeThrottleKb: Int
    ) {
        try { client.soTimeout = 120000 } catch (_: Exception) {}
        try { remote.soTimeout = 120000 } catch (_: Exception) {}

        val remoteIn = remote.getInputStream()
        val remoteOut = remote.getOutputStream()

        val t1 = try {
            workerPool.submit {
                pipe(clientIn, remoteOut, uploadBytes, clientIp, client, remote, routeThrottleKb)
                try { remote.shutdownOutput() } catch (_: Exception) {}
            }
        } catch (_: RejectedExecutionException) {
            null
        }
        pipe(remoteIn, clientOut, downloadBytes, clientIp, client, remote, routeThrottleKb)
        try { client.shutdownOutput() } catch (_: Exception) {}
        try { t1?.get(15, TimeUnit.SECONDS) } catch (_: Exception) {}
        try { remote.close() } catch (_: Exception) {}
    }

    private fun pipe(
        input: InputStream,
        output: OutputStream,
        counter: AtomicLong,
        clientIp: String,
        clientSocket: Socket,
        remoteSocket: Socket,
        routeThrottleKb: Int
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

                val globalLimitKb = ProxyConfig.getSpeedLimitKb(this)
                if (globalLimitKb > 0 || routeThrottleKb > 0 || ConnectedDevicesTracker.getDeviceSpeedLimitKb(clientIp) != null) {
                    ConnectedDevicesTracker.throttleDeviceIfNeeded(clientIp, n, globalLimitKb, routeThrottleKb)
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
        controlExecutor.shutdownNow()
        workerPool.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
