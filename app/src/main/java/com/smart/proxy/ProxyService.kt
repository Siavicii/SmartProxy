package com.smart.proxy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Base64
import androidx.core.app.NotificationCompat
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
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
    }

    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()
    private var statsScheduler: ScheduledExecutorService? = null
    private var lastDownBytes: Long = 0
    private var lastUpBytes: Long = 0
    private var tickCount = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        activePort = ProxyConfig.getPort(this)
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
            startStatsLoop()
            executor.execute { GeoIpDetector.detect() }
            executor.execute { startProxyServer(activePort) }
        }
        return START_STICKY
    }

    private fun startStatsLoop() {
        statsScheduler?.shutdownNow()
        statsScheduler = Executors.newSingleThreadScheduledExecutor()
        statsScheduler?.scheduleAtFixedRate({
            val curDown = downloadBytes.get()
            val curUp = uploadBytes.get()
            downloadSpeedBps = (curDown - lastDownBytes).coerceAtLeast(0)
            uploadSpeedBps = (curUp - lastUpBytes).coerceAtLeast(0)
            lastDownBytes = curDown
            lastUpBytes = curUp

            SmartAiEngine.updateTrafficSample(
                this,
                downloadSpeedBps + uploadSpeedBps,
                activeConnections.get()
            )
            updateNotification()

            tickCount++
            if (tickCount % 30 == 0) {
                val stopHour = ProxyConfig.getAutoStopHour(this)
                if (stopHour in 0..23) {
                    val cal = Calendar.getInstance()
                    if (cal.get(Calendar.HOUR_OF_DAY) == stopHour && cal.get(Calendar.MINUTE) == 0) {
                        stopSelf()
                    }
                }
            }
        }, 1, 1, TimeUnit.SECONDS)
    }

    private fun startProxyServer(port: Int) {
        try {
            serverSocket = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(port))
            }
            while (isRunning) {
                val clientSocket = serverSocket?.accept() ?: break
                executor.execute { handleClient(clientSocket) }
            }
        } catch (_: Exception) {
        } finally {
            isRunning = false
        }
    }

    private fun openRemoteSocket(host: String, port: Int): Socket {
        val bypassVpn = ProxyConfig.isDirectSocketBypassEnabled(this) &&
            SmartAiEngine.shouldBypassVpn(this, host)

        if (bypassVpn) {
            val directNet = ProxyConfig.getUnderlyingDirectNetwork(this)
            if (directNet != null) {
                try {
                    val directSocket = directNet.socketFactory.createSocket()
                    val resolvedIp = directNet.getByName(host)
                    directSocket.connect(InetSocketAddress(resolvedIp, port), 12000)
                    return directSocket
                } catch (_: Exception) {
                }
            }
        }

        val normalSocket = Socket()
        normalSocket.connect(InetSocketAddress(host, port), 15000)
        return normalSocket
    }

    private fun handleClient(client: Socket) {
        activeConnections.incrementAndGet()
        var targetHost = ""
        val startTime = System.currentTimeMillis()
        try {
            client.soTimeout = 30000
            val clientIn = BufferedInputStream(client.getInputStream())
            val clientOut = BufferedOutputStream(client.getOutputStream())

            val headerBytes = readHeaderBlock(clientIn) ?: return
            uploadBytes.addAndGet(headerBytes.size.toLong())
            val headerText = headerBytes.toString(Charsets.ISO_8859_1)
            val lines = headerText.split("\r\n")
            if (lines.isEmpty()) return

            val requestParts = lines[0].split(" ")
            if (requestParts.size < 2) return

            val method = requestParts[0]
            val target = requestParts[1]

            if (method.equals("GET", ignoreCase = true) &&
                (target == "/proxy.pac" || target == "/pac")
            ) {
                servePacFile(clientOut)
                return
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

            if (method.equals("CONNECT", ignoreCase = true)) {
                targetHost = target.substringBefore(":")
            } else {
                val url = if (target.startsWith("http://") || target.startsWith("https://")) {
                    URL(target)
                } else {
                    val hostHeader = lines.firstOrNull { it.startsWith("Host:", ignoreCase = true) }
                        ?.substringAfter(":")?.trim() ?: return
                    URL("http://$hostHeader$target")
                }
                targetHost = url.host
            }

            val isDirectTarget = SmartAiEngine.shouldBypassVpn(this, targetHost)
            if (!isDirectTarget && ProxyConfig.isKillSwitchEnabled(this) && !ProxyConfig.isVpnActive(this)) {
                SmartAiEngine.recordEvent(SmartAiEngine.ErrorType.KILL_SWITCH_503, targetHost, "VPN disconnected")
                val body = "SmartProxy Kill Switch: VPN is disconnected."
                val response = "HTTP/1.1 503 Service Unavailable\r\n" +
                    "Content-Type: text/plain\r\n" +
                    "Content-Length: ${body.length}\r\n\r\n$body"
                clientOut.write(response.toByteArray(Charsets.ISO_8859_1))
                clientOut.flush()
                return
            }

            if (method.equals("CONNECT", ignoreCase = true)) {
                val hostPort = target.split(":")
                val port = if (hostPort.size > 1) hostPort[1].toIntOrNull() ?: 443 else 443

                val remoteSocket = openRemoteSocket(targetHost, port)
                SmartAiEngine.recordDomainResult(this, targetHost, true, System.currentTimeMillis() - startTime)

                clientOut.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                clientOut.flush()

                tunnelSockets(client, remoteSocket, clientIn, clientOut)
            } else {
                val url = if (target.startsWith("http://") || target.startsWith("https://")) {
                    URL(target)
                } else {
                    val hostHeader = lines.firstOrNull { it.startsWith("Host:", ignoreCase = true) }
                        ?.substringAfter(":")?.trim() ?: return
                    URL("http://$hostHeader$target")
                }
                val port = if (url.port != -1) url.port else 80

                val remoteSocket = openRemoteSocket(targetHost, port)
                SmartAiEngine.recordDomainResult(this, targetHost, true, System.currentTimeMillis() - startTime)

                val remoteOut = BufferedOutputStream(remoteSocket.getOutputStream())
                val path = if (url.file.isNullOrEmpty()) "/" else url.file
                val firstLine = "$method $path ${if (requestParts.size > 2) requestParts[2] else "HTTP/1.1"}\r\n"
                val rewrittenHeaders = buildString {
                    append(firstLine)
                    for (i in 1 until lines.size) {
                        val line = lines[i]
                        if (line.isNotEmpty() &&
                            !line.startsWith("Proxy-Connection:", ignoreCase = true) &&
                            !line.startsWith("Proxy-Authorization:", ignoreCase = true)
                        ) {
                            append(line).append("\r\n")
                        }
                    }
                    append("\r\n")
                }

                val outBytes = rewrittenHeaders.toByteArray(Charsets.ISO_8859_1)
                remoteOut.write(outBytes)
                remoteOut.flush()
                uploadBytes.addAndGet(outBytes.size.toLong())

                tunnelSockets(client, remoteSocket, clientIn, clientOut)
            }
        } catch (e: UnknownHostException) {
            SmartAiEngine.recordDomainResult(
                this, targetHost, false, System.currentTimeMillis() - startTime,
                SmartAiEngine.ErrorType.DNS_ERROR, e.message ?: "DNS error"
            )
        } catch (e: SocketTimeoutException) {
            SmartAiEngine.recordDomainResult(
                this, targetHost, false, System.currentTimeMillis() - startTime,
                SmartAiEngine.ErrorType.TIMEOUT, e.message ?: "Timeout"
            )
        } catch (e: Exception) {
            if (targetHost.isNotEmpty()) {
                SmartAiEngine.recordDomainResult(
                    this, targetHost, false, System.currentTimeMillis() - startTime,
                    SmartAiEngine.ErrorType.CONNECT_FAIL, e.message ?: "Connect failed"
                )
            }
        } finally {
            activeConnections.decrementAndGet()
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun servePacFile(clientOut: OutputStream) {
        val ip = ProxyConfig.getLocalHotspotIp() ?: "192.168.43.1"
        val pacScript = SmartAiEngine.generatePacScript(this, ip, activePort)
        val pacBytes = pacScript.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: application/x-ns-proxy-autoconfig\r\n" +
            "Content-Length: ${pacBytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        clientOut.write(headers.toByteArray(Charsets.ISO_8859_1))
        clientOut.write(pacBytes)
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
        clientOut: OutputStream
    ) {
        val remoteIn = remote.getInputStream()
        val remoteOut = remote.getOutputStream()

        val t1 = executor.submit {
            pipe(clientIn, remoteOut, uploadBytes)
            try { remote.shutdownOutput() } catch (_: Exception) {}
        }
        pipe(remoteIn, clientOut, downloadBytes)
        try { client.shutdownOutput() } catch (_: Exception) {}
        try { t1.get() } catch (_: Exception) {}
        try { remote.close() } catch (_: Exception) {}
    }

    private fun pipe(input: InputStream, output: OutputStream, counter: AtomicLong) {
        val buf = ByteArray(16384)
        try {
            var n: Int
            while (input.read(buf).also { n = it } != -1) {
                output.write(buf, 0, n)
                output.flush()
                counter.addAndGet(n.toLong())
            }
        } catch (_: Exception) {}
    }

    private fun buildNotification(): Notification {
        val geo = GeoIpDetector.lastDetected
        val geoText = if (geo != null) "${geo.flag} ${geo.country}" else "Port $activePort"
        val title = if (ProxyConfig.isKillSwitchEnabled(this) && !ProxyConfig.isVpnActive(this)) {
            "SmartProxy • VPN Disconnected"
        } else {
            "SmartProxy Online • $geoText"
        }
        val text = "↓ ${ProxyConfig.formatBytes(downloadSpeedBps)}/s  ↑ ${ProxyConfig.formatBytes(uploadSpeedBps)}/s  •  ${activeConnections.get()} conn"

        return NotificationCompat.Builder(this, "smart_proxy_channel")
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_smart_proxy_tile)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun startForegroundNotification() {
        val channelId = "smart_proxy_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "SmartProxy Service",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        startForeground(1, buildNotification())
    }

    private fun updateNotification() {
        if (!isRunning) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(1, buildNotification())
    }

    override fun onDestroy() {
        isRunning = false
        statsScheduler?.shutdownNow()
        try { serverSocket?.close() } catch (_: Exception) {}
        executor.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
