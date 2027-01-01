package com.smart.proxy

import android.util.Log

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
        @Volatile var lastInboundAttempt: String = ""
        @Volatile var httpListenerStatus: String = ""
        @Volatile var socksListenerStatus: String = ""
        @Volatile var httpListenerBoundToLan: Boolean = false
        @Volatile var socksListenerBoundToLan: Boolean = false
        @Volatile var listenerBindError: String = ""
        @Volatile var httpListenerAlive: Boolean = false
        @Volatile var socksListenerAlive: Boolean = false
        @Volatile var lastUpstreamError: String = ""
        fun recordUpstreamError(message: String) {
            val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
            lastUpstreamError = "$t $message"
        }
        fun recordInbound(proto: String, ip: String, note: String) {
            val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
            lastInboundAttempt = "$t $proto $ip $note"
        }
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
    private var lanCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var listenerRestartScheduled = false
    @Volatile private var listenerSignature: String = ""
    @Volatile private var selfTestUntilMs: Long = 0
    private val selfTestSourcePorts: MutableSet<Int> =
        java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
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
                GeoIpDetector.detect(this@ProxyService)
                updateNotification()
            }
            startListeners(configuredPort, configuredSocksPort)
        } else if (configuredPort != boundHttpPort || configuredSocksPort != boundSocksPort) {
            startListeners(configuredPort, configuredSocksPort)
            updateNotification()
        }
        return START_STICKY
    }

    private fun currentListenerSignature(): String =
        "${ProxyConfig.isVpnActive(this)}|${ProxyConfig.getLocalHotspotIp()}|" +
            "${ProxyConfig.getLanNetwork(this)?.networkHandle}|$boundHttpPort|$boundSocksPort"

    @Synchronized
    private fun startListeners(httpPort: Int, socksPort: Int) {
        val gen = listenerGeneration.incrementAndGet()
        httpListenerAlive = false
        socksListenerAlive = false
        try { httpServerSocket?.close() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
        try { socksServerSocket?.close() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
        boundHttpPort = httpPort
        boundSocksPort = socksPort
        listenerSignature = currentListenerSignature()
        controlExecutor.execute { startHttpServer(httpPort, gen) }
        controlExecutor.execute { startSocks5Server(socksPort, gen) }
    }

    /**
     * Bind the LAN-facing client socket to the underlying Wi-Fi/Ethernet
     * network so replies to LAN clients do not enter the VPN TUN.
     * TUN VPNs with strict_route (WindBro/sing-box) otherwise swallow or
     * mis-route LAN replies and the proxy looks dead from other devices,
     * even though upstream works. Upstream sockets still use the VPN.
     */
    /** The one canonical peer IP for this socket, used everywhere. */
    private fun clientIpOf(socket: Socket): String =
        (socket as? FdSocket)?.peerHostAddress()
            ?: PeerIdentity.canonical(socket.inetAddress?.hostAddress)

    private fun bindClientToLan(clientSocket: Socket, ip: String) {
        // FdSocket accepted from the LAN-bound listener already inherits the
        // LAN network mark; re-binding it via Network.bindSocket(Socket)
        // is unnecessary and can fail on the fd impl.
        if (clientSocket is FdSocket) return
        try {
            val isLan = ip.startsWith("127.") || ProxyConfig.isRfc1918PrivateIpv4(ip)
            if (!isLan || !ProxyConfig.isVpnActive(this)) return
            // Hotspot/USB tether clients: replies must stay on the tether
            // interface; binding them to Wi-Fi would break the connection.
            val tetherIp = ProxyConfig.getTetherIp()
            if (tetherIp != null && ProxyConfig.sameSubnet24(ip, tetherIp) &&
                !ProxyConfig.sameSubnet24(ip, ProxyConfig.getLocalHotspotIp())) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                (ProxyConfig.getLanNetwork(this) ?: ProxyConfig.getUnderlyingDirectNetwork(this))
                    ?.bindSocket(clientSocket)
            }
        } catch (e: Exception) {
            Log.w("SmartProxy", "LAN reply bind failed (continuing)", e)
        }
    }

    /**
     * Create a listener bound to the underlying Wi-Fi/Ethernet network
     * BEFORE listen. Binding only the accepted socket is too late: the
     * initial SYN-ACK is routed by the listening socket, and under a TUN
     * VPN with strict_route (WindBro/sing-box) it enters the tunnel and
     * the TCP handshake from LAN clients never completes (ping works,
     * TcpTestSucceeded: False). Upstream sockets still use the VPN.
     */
    private fun createBoundListener(port: Int, proto: String): ServerSocket {
        val lan = ProxyConfig.getLanNetwork(this)
        val label = ProxyConfig.lanNetworkLabel(this, lan)
        val lanIp = ProxyConfig.getLocalHotspotIp()
        var bound = false
        var error: String? = null
        // Regression restore (v2.4.0 was healthy): with NO VPN, use the exact
        // old path — plain wildcard ServerSocket on all interfaces, normal
        // accepted Sockets. The fd/LAN-IP-only listener introduced for VPN
        // compatibility broke the plain LAN path (clients on other
        // interfaces/IPs never reached the handler; traffic stayed zero).
        if (!ProxyConfig.isVpnActive(this)) {
            val plain = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(port))
            }
            val status = "$proto *:$port all interfaces (no VPN)"
            if (proto == "HTTP") { httpListenerStatus = status; httpListenerBoundToLan = true }
            else { socksListenerStatus = status; socksListenerBoundToLan = true }
            listenerBindError = ""
            Log.i("SmartProxy", "Listener $status")
            return plain
        }
        val server: ServerSocket = try {
            // VPN active: fd listener marked to the LAN network BEFORE listen
            // (SYN-ACK stays off the TUN), but bound to the wildcard address
            // so every local interface (Wi-Fi/hotspot/USB) can reach it,
            // like the old wildcard listener.
            val (sock, ok) = LanBoundServerSocket.create(port, null, lan)
            bound = ok
            if (!ok) error = if (lan == null) "no Wi-Fi/Ethernet network found" else "LAN network bind not applied"
            sock
        } catch (e: Exception) {
            // Fallback: wildcard listener on ALL interfaces. When the VPN
            // refuses the Wi-Fi bind (EPERM, no allowBypass/split tunnel,
            // e.g. WindBro), LAN replies still enter the TUN. Verified on
            // a real phone (hotspot client, ping OK, TCP failed, no
            // inbound): the SYN-ACK on the tether interface is captured
            // by the TUN too, so hotspot/USB is NOT a reliable path.
            error = "fd listener failed (${e.message ?: e.javaClass.simpleName}); all-interfaces fallback (hotspot/USB)"
            Log.w("SmartProxy", "$proto fd listener failed, falling back", e)
            try {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(port))
                }
            } catch (e2: Exception) {
                val status = ProxyConfig.formatListenerStatus(
                    proto, lanIp, port, label, false,
                    "listen failed: ${e2.message ?: e2.javaClass.simpleName}"
                )
                if (proto == "HTTP") httpListenerStatus = status else socksListenerStatus = status
                throw e2
            }
        }
        val status = ProxyConfig.formatListenerStatus(proto, null, port, label, bound, error)
        if (proto == "HTTP") { httpListenerStatus = status; httpListenerBoundToLan = bound }
        else { socksListenerStatus = status; socksListenerBoundToLan = bound }
        if (!bound && error != null) listenerBindError = error else if (bound) listenerBindError = ""
        Log.i("SmartProxy", "Listener $status")
        return server
    }

    /** Rebuild listeners after VPN/Wi-Fi change so they re-bind to the fresh LAN network. */
    private fun scheduleListenerRestart(reason: String, force: Boolean = false) {
        if (!isRunning || listenerRestartScheduled) return
        // Network callbacks also fire for networks that already existed at
        // startup; rebuilding then races the fresh listeners on the same
        // ports (EADDRINUSE) and can kill them. Only rebuild on real change.
        if (!force && currentListenerSignature() == listenerSignature) return
        listenerRestartScheduled = true
        controlExecutor.execute {
            try { Thread.sleep(800) } catch (_: Exception) {}
            listenerRestartScheduled = false
            if (isRunning && boundHttpPort > 0 && boundSocksPort > 0 &&
                (force || currentListenerSignature() != listenerSignature)) {
                Log.i("SmartProxy", "Rebuilding listeners: $reason")
                startListeners(boundHttpPort, boundSocksPort)
            }
        }
    }

    private fun dispatchClientWorker(clientSocket: Socket, clientIp: String, handler: (Socket) -> Unit) {
        bindClientToLan(clientSocket, clientIp)
        try {
            workerPool.execute { handler(clientSocket) }
        } catch (_: RejectedExecutionException) {
            ConnectedDevicesTracker.onConnectionClosed(clientIp)
            try { clientSocket.close() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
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
                    // New/changed VPN: rebuild LAN listeners so SYN-ACKs
                    // stay on Wi-Fi under the new TUN routing.
                    scheduleListenerRestart("VPN available")
                    GeoIpDetector.lastDetected = null
                    controlExecutor.execute {
                        try { Thread.sleep(1500) } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
                        GeoIpDetector.detect(this@ProxyService)
                        updateNotification()
                    }
                }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    updateNotification()
                }
                override fun onLost(network: Network) {
                    scheduleListenerRestart("VPN lost")
                    GeoIpDetector.lastDetected = null
                    controlExecutor.execute {
                        GeoIpDetector.detect(this@ProxyService)
                        updateNotification()
                    }
                }
            }
            vpnCallback = cb
            cm.registerNetworkCallback(req, cb)
            val lanReq = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            val lanCb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = scheduleListenerRestart("LAN available")
                override fun onLost(network: Network) = scheduleListenerRestart("LAN lost")
            }
            lanCallback = lanCb
            cm.registerNetworkCallback(lanReq, lanCb)
        } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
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

    /** Probe our own listener; accept loop drops the probe connection. */
    private fun selfTestListener(proto: String, port: Int, gen: Int) {
        controlExecutor.execute {
            try { Thread.sleep(300) } catch (_: Exception) {}
            if (!isRunning || listenerGeneration.get() != gen) return@execute
            val host = ProxyConfig.getLocalHotspotIp() ?: "127.0.0.1"
            selfTestUntilMs = SystemClock.elapsedRealtime() + 3000
            val ok = try {
                Socket().use { probe ->
                    // Record our exact source port before connecting so the
                    // accept loop drops precisely this probe connection,
                    // even if the peer IP comes back empty on this phone.
                    probe.bind(InetSocketAddress(host, 0))
                    selfTestSourcePorts.add(probe.localPort)
                    try {
                        probe.connect(InetSocketAddress(host, port), 2000)
                    } finally {
                        // Keep the port registered briefly: accept may lag.
                        controlExecutor.execute {
                            try { Thread.sleep(1500) } catch (_: Exception) {}
                            selfTestSourcePorts.remove(probe.localPort)
                        }
                    }
                }
                true
            } catch (e: Exception) {
                Log.w("SmartProxy", "$proto listener self-test failed", e)
                false
            }
            if (proto == "HTTP") httpListenerAlive = ok else socksListenerAlive = ok
            if (!ok && isRunning && listenerGeneration.get() == gen) {
                scheduleListenerRestart("$proto self-test failed", force = true)
            }
        }
    }

    private fun isSelfTestConnection(socket: Socket, ip: String): Boolean {
        val peerPort = (socket as? FdSocket)?.peerPortValue() ?: socket.port
        return PeerIdentity.isSelfTestPeer(
            peerIp = ip,
            peerPort = peerPort,
            expectedSourcePorts = selfTestSourcePorts,
            nowMs = SystemClock.elapsedRealtime(),
            probeUntilMs = selfTestUntilMs,
            localIps = listOf(ProxyConfig.getLocalHotspotIp(), ProxyConfig.getTetherIp())
        )
    }

    private fun startHttpServer(port: Int, gen: Int) {
        var server: ServerSocket? = null
        try {
            server = createBoundListener(port, "HTTP")
            httpServerSocket = server
            selfTestListener("HTTP", port, gen)
            while (isRunning && listenerGeneration.get() == gen) {
                val clientSocket = server.accept()
                val clientIp = clientIpOf(clientSocket)
                if (isSelfTestConnection(clientSocket, clientIp)) {
                    try { clientSocket.close() } catch (_: Exception) {}
                    continue
                }
                recordInbound("HTTP", clientIp, "connected")
                ConnectedDevicesTracker.onConnectionOpened(clientIp)
                dispatchClientWorker(clientSocket, clientIp) { handleHttpClient(it, clientIp) }
            }
        } catch (e: Exception) {
            httpListenerAlive = false
            if (isRunning && listenerGeneration.get() == gen) {
                SmartAiEngine.recordEvent(
                    SmartAiEngine.ErrorType.CONNECT_FAIL,
                    "HTTP:$port",
                    e.message ?: "HTTP bind failed"
                )
                scheduleListenerRestart("HTTP listener died", force = true)
            }
        } finally {
            try { server?.close() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
        }
    }

    private fun startSocks5Server(port: Int, gen: Int) {
        var server: ServerSocket? = null
        try {
            server = createBoundListener(port, "SOCKS5")
            socksServerSocket = server
            selfTestListener("SOCKS5", port, gen)
            while (isRunning && listenerGeneration.get() == gen) {
                val clientSocket = server.accept()
                val clientIp = clientIpOf(clientSocket)
                if (isSelfTestConnection(clientSocket, clientIp)) {
                    try { clientSocket.close() } catch (_: Exception) {}
                    continue
                }
                recordInbound("SOCKS5", clientIp, "connected")
                ConnectedDevicesTracker.onConnectionOpened(clientIp)
                dispatchClientWorker(clientSocket, clientIp) { handleSocks5Client(it, clientIp) }
            }
        } catch (e: Exception) {
            socksListenerAlive = false
            if (isRunning && listenerGeneration.get() == gen) {
                SmartAiEngine.recordEvent(
                    SmartAiEngine.ErrorType.CONNECT_FAIL,
                    "SOCKS5:$port",
                    e.message ?: "SOCKS5 bind failed"
                )
                scheduleListenerRestart("SOCKS5 listener died", force = true)
            }
        } finally {
            try { server?.close() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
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
            try { sock.close() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
            throw e
        }
    }

    /**
     * Try every candidate address in order (real IPv4, FakeIP IPv4, IPv6)
     * with a short per-address timeout instead of betting everything on the
     * first DNS answer. Excluded-from-VPN failure seen on Arman VPN: the
     * first answer (FakeIP/IPv6) black-holed — client upload flowed,
     * download stayed exactly zero — while another address would answer.
     */
    private fun connectToCandidates(
        connectHost: String,
        port: Int,
        timeoutMs: Int,
        candidates: List<InetAddress>,
        newSocket: () -> Socket
    ): Socket {
        val byIp = candidates.associateBy { it.hostAddress ?: "" }
        val ordered = ProxyConfig.orderUpstreamAddresses(byIp.keys.toList())
            .mapNotNull { byIp[it] }
        if (ordered.isEmpty()) throw UnknownHostException(connectHost)
        val perAddressTimeout = minOf(timeoutMs, 5000)
        var lastError: Exception? = null
        val tried = mutableListOf<String>()
        for (addr in ordered) {
            val sock = newSocket()
            try {
                sock.connect(InetSocketAddress(addr, port), perAddressTimeout)
                return sock
            } catch (e: Exception) {
                tried += "${addr.hostAddress} (${e.javaClass.simpleName}: ${e.message})"
                lastError = e
                try { sock.close() } catch (_: Exception) {}
            }
        }
        throw java.io.IOException(
            "All upstream addresses failed for $connectHost:$port — tried ${tried.joinToString(", ")}",
            lastError
        )
    }

    private fun connectPlain(connectHost: String, port: Int, timeoutMs: Int): Socket =
        connectToCandidates(
            connectHost, port, timeoutMs,
            InetAddress.getAllByName(connectHost).toList()
        ) { Socket() }

    private fun connectBoundToVpn(vpnNet: Network, connectHost: String, port: Int, timeoutMs: Int): Socket {
        // Primary: DNS through the VPN network, socket bound to the VPN.
        val vpnCandidates = try {
            vpnNet.getAllByName(connectHost).toList()
        } catch (e: Exception) {
            emptyList()
        }
        var primaryError: Exception? = null
        if (vpnCandidates.isNotEmpty()) {
            try {
                return connectToCandidates(connectHost, port, timeoutMs, vpnCandidates) {
                    vpnNet.socketFactory.createSocket()
                }
            } catch (e: Exception) {
                primaryError = e
            }
        }
        // Fallback: resolve with system DNS but STILL connect bound to the
        // VPN network (no direct socket, no traffic leak). This fixes the
        // FakeIP-without-mapping black hole: a real IP entering the TUN is
        // sniffed/routed by domain, while a stale FakeIP goes nowhere.
        val systemCandidates = try {
            InetAddress.getAllByName(connectHost).toList()
        } catch (e: Exception) {
            emptyList()
        }
        val alreadyTried = vpnCandidates.mapNotNull { it.hostAddress }.toSet()
        val fresh = systemCandidates.filter { (it.hostAddress ?: "") !in alreadyTried }
        if (fresh.isNotEmpty()) {
            try {
                return connectToCandidates(connectHost, port, timeoutMs, fresh) {
                    vpnNet.socketFactory.createSocket()
                }
            } catch (e: Exception) {
                throw java.io.IOException(
                    "VPN-bound upstream failed for $connectHost:$port. " +
                        "VPN DNS path: ${primaryError?.message ?: "no answer"}. " +
                        "System-DNS addresses via VPN: ${e.message}",
                    e
                )
            }
        }
        throw primaryError ?: UnknownHostException(connectHost)
    }

    /**
     * Connect upstream honouring the active VPN of ANY app, including TUN
     * VPNs such as WindBro (sing-box, strict_route, FakeIP DNS, UDP rejected
     * except DNS):
     * - TUN_DEFAULT (app inside the TUN): plain socket + system DNS, so the
     *   TUN captures TCP and FakeIP domain mapping/sniffing works. Explicitly
     *   binding to the VPN Network is only a fallback (it can EPERM or skip
     *   the FakeIP path). Both paths stay inside the tunnel: no leak.
     * - BIND_VPN_ONLY (VPN present, not this app's default): SmartProxy is
     *   probably excluded from that VPN. Try binding to the VPN network and
     *   fail honestly; NEVER fall back to a direct socket, which would leak
     *   traffic outside the tunnel while the user expects VPN protection.
     * - DIRECT_NO_VPN: plain direct connection.
     */
    private fun connectViaDefaultTunnel(connectHost: String, port: Int, timeoutMs: Int): Socket {
        val vpnNet = ProxyConfig.getVpnNetwork(this)
        val strategy = ProxyConfig.selectUpstreamStrategy(
            vpnPresent = vpnNet != null || ProxyConfig.isVpnActive(this),
            vpnIsDefault = ProxyConfig.isVpnDefaultNetwork(this)
        )
        return when (strategy) {
            ProxyConfig.UpstreamStrategy.DIRECT_NO_VPN ->
                connectPlain(connectHost, port, timeoutMs)
            ProxyConfig.UpstreamStrategy.TUN_DEFAULT -> {
                try {
                    connectPlain(connectHost, port, timeoutMs)
                } catch (plainErr: Exception) {
                    if (vpnNet == null) throw plainErr
                    try {
                        connectBoundToVpn(vpnNet, connectHost, port, timeoutMs)
                    } catch (_: Exception) {
                        throw plainErr
                    }
                }
            }
            ProxyConfig.UpstreamStrategy.BIND_VPN_ONLY -> {
                if (vpnNet == null) {
                    lastUpstreamError = "VPN active but its network is not visible to SmartProxy; " +
                        "outbound bind impossible. Direct fallback blocked (no leak)."
                    throw java.io.IOException(lastUpstreamError)
                }
                try {
                    val sock = connectBoundToVpn(vpnNet, connectHost, port, timeoutMs)
                    lastUpstreamError = ""
                    sock
                } catch (e: Exception) {
                    lastUpstreamError = "Outbound bind to the VPN network failed (${e.message}). " +
                        "SmartProxy is excluded from that VPN and Android refused entering its " +
                        "tunnel explicitly; direct fallback is blocked to avoid leaking traffic. " +
                        "Fix: enable Upstream proxy in Settings and chain through the VPN's own " +
                        "LAN proxy (Arman VPN example: SOCKS5 ${ProxyConfig.getLocalHotspotIp() ?: "phone-LAN-IP"}:10810)."
                    throw java.io.IOException(lastUpstreamError, e)
                }
            }
        }
    }

    /**
     * Chain through the configured upstream proxy (the VPN app's own LAN
     * proxy, e.g. Arman 192.168.1.6:10810). This is the working path when
     * SmartProxy is excluded from the VPN and Android EPERMs binding into
     * its tunnel. Fail-closed: any error propagates, never a direct socket.
     */
    private fun connectViaUpstreamProxy(
        config: UpstreamProxy.Config,
        connectHost: String,
        port: Int,
        timeoutMs: Int
    ): Socket {
        if (ProxyConfig.isSelfProxyTarget(config.host, config.port, activePort, activeSocksPort)) {
            throw java.io.IOException(
                "Upstream proxy ${config.label()} points at SmartProxy itself; " +
                    "enter the VPN app's LAN proxy instead (Arman example: " +
                    "SOCKS5 ${ProxyConfig.getLocalHotspotIp() ?: "phone-LAN-IP"}:10810). No direct fallback was used."
            )
        }
        return try {
            UpstreamProxy.connect(config, connectHost, port, timeoutMs) {
                Socket(java.net.Proxy.NO_PROXY)
            }
        } catch (plainErr: Exception) {
            // Inside a TUN, a plain socket to the LAN proxy can be captured
            // by the tunnel. Retry bound to the LAN network: connecting to
            // the VPN's own proxy over LAN is the intent, not a target leak.
            val lanNet = ProxyConfig.getLanNetwork(this)
            val hostIsLan = config.host.startsWith("127.") ||
                ProxyConfig.isRfc1918PrivateIpv4(config.host.trim().removeSurrounding("[", "]"))
            if (lanNet == null || !hostIsLan) throw plainErr
            try {
                UpstreamProxy.connect(config, connectHost, port, timeoutMs) {
                    lanNet.socketFactory.createSocket()
                }
            } catch (_: Exception) {
                throw plainErr
            }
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
        val upstreamConfig = ProxyConfig.getUpstreamProxy(this)

        if (forceVpnOnly) {
            val vpnSock = if (upstreamConfig.enabled) {
                connectViaUpstreamProxy(upstreamConfig, cleanConnect, port, 14000)
            } else {
                connectViaDefaultTunnel(cleanConnect, port, 14000)
            }
            return UpstreamResult(vpnSock, usedDirect = false, wasHealed = true)
        }

        // Iranian (.ir) and office-automation hosts always go direct, even when
        // the general direct-bypass toggle is off; otherwise office systems
        // behind Iranian networks break through the VPN tunnel.
        val alwaysDirect = cleanRoute.endsWith(".ir") || DomainRules.isOfficeAutomationHost(cleanRoute)

        // Upstream chaining ON: every non-direct target goes through the
        // upstream proxy, fail-closed. No direct socket, no tunnel-bind
        // attempt, no leak if the upstream is down or misconfigured.
        if (upstreamConfig.enabled && !alwaysDirect) {
            val chained = connectViaUpstreamProxy(upstreamConfig, cleanConnect, port, 14000)
            lastUpstreamError = ""
            return UpstreamResult(chained, usedDirect = false, wasHealed = false)
        }

        val wantBypass = (alwaysDirect || ProxyConfig.isDirectSocketBypassEnabled(this)) &&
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
            val directNet = if (failoverEnabled) {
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
    private fun handleSocks5Client(client: Socket, clientIp: String) {
        if (ConnectedDevicesTracker.isBlocked(clientIp)) {
            ConnectedDevicesTracker.onConnectionClosed(clientIp); recordInbound("SOCKS5", clientIp, "BLOCKED"); RequestLogTracker.record(clientIp, RequestLogTracker.RouteType.BLOCKED, "SOCKS5", clientIp)
            try { client.close() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
            return
        }

        activeConnections.incrementAndGet()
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

                if (AuthRateLimiter.isBlocked(clientIp)) {
                    SmartAiEngine.recordEvent(SmartAiEngine.ErrorType.AUTH_407, "SOCKS5", "SOCKS5 auth rate-limited")
                    output.write(byteArrayOf(0x01, 0x01))
                    output.flush()
                    return
                }
                if (authVer != 1 || !java.security.MessageDigest.isEqual(user.toByteArray(Charsets.UTF_8), ProxyConfig.getUsername(this).toByteArray(Charsets.UTF_8)) || !java.security.MessageDigest.isEqual(pass.toByteArray(Charsets.UTF_8), ProxyConfig.getPassword(this).toByteArray(Charsets.UTF_8))) {
                    AuthRateLimiter.recordFailure(clientIp)
                    SmartAiEngine.recordEvent(SmartAiEngine.ErrorType.AUTH_407, "SOCKS5", "Invalid SOCKS5 auth")
                    output.write(byteArrayOf(0x01, 0x01))
                    output.flush()
                    return
                }
                AuthRateLimiter.recordSuccess(clientIp)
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
            if (!isDirectTarget && ProxyConfig.isKillSwitchEnabled(this) && !ProxyConfig.isVpnActive(this) && !ProxyConfig.getUpstreamProxy(this).enabled) {
                SmartAiEngine.recordEvent(SmartAiEngine.ErrorType.KILL_SWITCH_503, effectiveHost, "VPN disconnected")
                recordUpstreamError("Kill Switch blocked $effectiveHost (no VPN connected)")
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

                tunnelSockets(client, remote, input, output, clientIp, routeThrottleKb, effectiveHost)
            }
        } catch (e: UnknownHostException) {
            SmartAiEngine.onClientConnectionFailure(this, clientIp, effectiveHost)
            if (effectiveHost.isNotEmpty()) {
                SmartAiEngine.recordDomainResult(this, effectiveHost, false, System.currentTimeMillis() - startTime, SmartAiEngine.ErrorType.DNS_ERROR, e.message ?: "DNS error")
                recordUpstreamError("DNS failed for $effectiveHost: ${e.message ?: "unknown host"}")
            }
        } catch (e: SocketTimeoutException) {
            SmartAiEngine.onClientConnectionFailure(this, clientIp, effectiveHost)
            if (effectiveHost.isNotEmpty()) {
                SmartAiEngine.recordDomainResult(this, effectiveHost, false, System.currentTimeMillis() - startTime, SmartAiEngine.ErrorType.TIMEOUT, e.message ?: "Timeout")
                recordUpstreamError("Upstream timeout for $effectiveHost")
            }
        } catch (e: Exception) {
            Log.e("SmartProxy", "SOCKS5 handler failed for $clientIp -> $effectiveHost", e)
            recordUpstreamError("SOCKS5 handler failed (${e.message ?: e.javaClass.simpleName})")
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
            try { client.close() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
        }
    }

    // ==================== HTTP / HTTPS / PAC / SETUP / iOS PROFILE SERVER ====================
    private fun handleHttpClient(client: Socket, clientIp: String) {
        if (ConnectedDevicesTracker.isBlocked(clientIp)) {
            ConnectedDevicesTracker.onConnectionClosed(clientIp); recordInbound("HTTP", clientIp, "BLOCKED"); RequestLogTracker.record(clientIp, RequestLogTracker.RouteType.BLOCKED, "HTTP", clientIp)
            try { client.close() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
            return
        }

        activeConnections.incrementAndGet()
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
                    if (ProxyConfig.isAuthEnabled(this) && ProxyConfig.getUsername(this).isNotEmpty()) {
                        val expectedToken = Base64.encodeToString(
                            "${ProxyConfig.getUsername(this)}:${ProxyConfig.getPassword(this)}".toByteArray(Charsets.UTF_8),
                            Base64.NO_WRAP
                        )
                        val authHeader = lines.firstOrNull {
                            it.startsWith("Authorization:", ignoreCase = true) || it.startsWith("Proxy-Authorization:", ignoreCase = true)
                        }?.substringAfter(":")?.trim()
                        if (authHeader != null && AuthRateLimiter.isBlocked(clientIp)) {
                            val response = "HTTP/1.1 429 Too Many Requests\r\nRetry-After: 60\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                            clientOut.write(response.toByteArray(Charsets.ISO_8859_1)); clientOut.flush(); return
                        }
                        if (!java.security.MessageDigest.isEqual((authHeader ?: "").toByteArray(Charsets.UTF_8), "Basic $expectedToken".toByteArray(Charsets.UTF_8))) {
                            if (authHeader != null) AuthRateLimiter.recordFailure(clientIp)
                            val response = "HTTP/1.1 401 Unauthorized\r\nWWW-Authenticate: Basic realm=\"SmartProxy\"\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                            clientOut.write(response.toByteArray(Charsets.ISO_8859_1)); clientOut.flush(); return
                        }
                        AuthRateLimiter.recordSuccess(clientIp)
                    }
                    when (localPath) {
                        "/proxy.pac", "/pac" -> SetupPages.servePacFile(this, activePort, activeSocksPort, clientOut)
                        "/setup", "/" -> SetupPages.serveSetupHtml(this, activePort, activeSocksPort, clientOut)
                        "/windows.bat" -> SetupPages.serveWindowsBat(this, activePort, activeSocksPort, clientOut)
                        "/apple.mobileconfig", "/ios.mobileconfig" -> SetupPages.serveAppleMobileConfig(this, activePort, activeSocksPort, clientOut)
                        else -> SetupPages.serveNotFound(this, activePort, activeSocksPort, clientOut)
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

                    if (authHeader != null && AuthRateLimiter.isBlocked(clientIp)) {
                        SmartAiEngine.recordEvent(SmartAiEngine.ErrorType.AUTH_407, target, "Proxy auth rate-limited")
                        val response = "HTTP/1.1 429 Too Many Requests\r\n" +
                            "Retry-After: 60\r\n" +
                            "Content-Length: 0\r\n\r\n"
                        clientOut.write(response.toByteArray(Charsets.ISO_8859_1))
                        clientOut.flush()
                        return
                    }
                    if (!java.security.MessageDigest.isEqual((authHeader ?: "").toByteArray(Charsets.UTF_8), "Basic $expectedToken".toByteArray(Charsets.UTF_8))) {
                        if (authHeader != null) AuthRateLimiter.recordFailure(clientIp)
                        SmartAiEngine.recordEvent(SmartAiEngine.ErrorType.AUTH_407, target, "Invalid proxy auth")
                        val response = "HTTP/1.1 407 Proxy Authentication Required\r\n" +
                            "Proxy-Authenticate: Basic realm=\"SmartProxy\"\r\n" +
                            "Content-Length: 0\r\n\r\n"
                        clientOut.write(response.toByteArray(Charsets.ISO_8859_1))
                        clientOut.flush()
                        return
                    }
                    AuthRateLimiter.recordSuccess(clientIp)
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
            if (!isDirectTarget && ProxyConfig.isKillSwitchEnabled(this) && !ProxyConfig.isVpnActive(this) && !ProxyConfig.getUpstreamProxy(this).enabled) {
                SmartAiEngine.recordEvent(SmartAiEngine.ErrorType.KILL_SWITCH_503, effectiveHost, "VPN disconnected")
                recordUpstreamError("Kill Switch blocked $effectiveHost (no VPN connected)")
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

                    tunnelSockets(client, remote, clientIn, clientOut, clientIp, routeThrottleKb, effectiveHost)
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
                                try { upstream.socket.close() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
                                SmartAiEngine.promoteToProxyRoute(this, effectiveHost, "HTTP 403/451 sanction -> VPN")
                                upstream = openRemoteSocket(targetHost, targetPort, routingHost = effectiveHost, forceVpnOnly = true)
                            } else {
                                initialRespChunk = peekBuf.copyOf(nRead)
                            }
                        }
                    } catch (e: Exception) {
                        Log.w("SmartProxy", "ProxyService: upstream peek failed, healing via VPN", e)
                        try { upstream.socket.close() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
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

                    tunnelSockets(client, remote, clientIn, clientOut, clientIp, routeThrottleKb, effectiveHost)
                }
            }
        } catch (e: UnknownHostException) {
            SmartAiEngine.onClientConnectionFailure(this, clientIp, effectiveHost)
            if (effectiveHost.isNotEmpty()) {
                SmartAiEngine.recordDomainResult(this, effectiveHost, false, System.currentTimeMillis() - startTime, SmartAiEngine.ErrorType.DNS_ERROR, e.message ?: "DNS error")
                recordUpstreamError("DNS failed for $effectiveHost: ${e.message ?: "unknown host"}")
            }
        } catch (e: SocketTimeoutException) {
            SmartAiEngine.onClientConnectionFailure(this, clientIp, effectiveHost)
            if (effectiveHost.isNotEmpty()) {
                SmartAiEngine.recordDomainResult(this, effectiveHost, false, System.currentTimeMillis() - startTime, SmartAiEngine.ErrorType.TIMEOUT, e.message ?: "Timeout")
                recordUpstreamError("Upstream timeout for $effectiveHost")
            }
        } catch (e: Exception) {
            Log.e("SmartProxy", "HTTP handler failed for $clientIp -> $effectiveHost", e)
            recordUpstreamError("HTTP upstream failed for ${effectiveHost.ifEmpty { targetHost }} (${e.message ?: e.javaClass.simpleName})")
            SmartAiEngine.onClientConnectionFailure(this, clientIp, effectiveHost)
            if (effectiveHost.isNotEmpty()) {
                SmartAiEngine.recordDomainResult(this, effectiveHost, false, System.currentTimeMillis() - startTime, SmartAiEngine.ErrorType.CONNECT_FAIL, e.message ?: "Connect failed")
            }
        } finally {
            activeConnections.decrementAndGet()
            ConnectedDevicesTracker.onConnectionClosed(clientIp)
            try { client.close() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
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
            val parsed = try { URL(target) } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e); null } ?: return null
            val port = if (parsed.port != -1) parsed.port else parsed.defaultPort
            if (ProxyConfig.isSelfProxyTarget(parsed.host, port, activePort, activeSocksPort)) {
                return parsed.path.ifEmpty { "/" }
            }
        }
        return null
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
        routeThrottleKb: Int,
        host: String = ""
    ) {
        try { client.soTimeout = 120000 } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
        try { remote.soTimeout = 120000 } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }

        val remoteIn = remote.getInputStream()
        val remoteOut = remote.getOutputStream()

        val t1 = try {
            workerPool.submit {
                pipe(clientIn, remoteOut, uploadBytes, clientIp, client, remote, routeThrottleKb)
                try { remote.shutdownOutput() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
            }
        } catch (_: RejectedExecutionException) {
            null
        }
        val downloadBefore = downloadBytes.get()
        val uploadBefore = uploadBytes.get()
        pipe(remoteIn, clientOut, downloadBytes, clientIp, client, remote, routeThrottleKb)
        // Black-hole signature (excluded-from-VPN): client bytes went up,
        // upstream returned exactly nothing. Surface it instead of silence.
        if (downloadBytes.get() == downloadBefore && uploadBytes.get() > uploadBefore && host.isNotEmpty()) {
            recordUpstreamError(
                "Upstream returned no data for $host (upload flowed, download zero). " +
                    "If SmartProxy is excluded from the VPN, enable Upstream proxy in Settings " +
                    "and chain through the VPN's own LAN proxy (Arman example: SOCKS5 " +
                    "${ProxyConfig.getLocalHotspotIp() ?: "phone-LAN-IP"}:10810), or use a VPN with Allow LAN."
            )
        }
        try { client.shutdownOutput() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
        try { t1?.get(15, TimeUnit.SECONDS) } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
        try { remote.close() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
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
                    try { clientSocket.close() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
                    try { remoteSocket.close() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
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
        } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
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
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            vpnCallback?.let { cm?.unregisterNetworkCallback(it) }
            lanCallback?.let { cm?.unregisterNetworkCallback(it) }
        } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
        try { httpServerSocket?.close() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
        try { socksServerSocket?.close() } catch (e: Exception) { Log.w("SmartProxy", "ProxyService: suppressed exception", e) }
        controlExecutor.shutdownNow()
        workerPool.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
