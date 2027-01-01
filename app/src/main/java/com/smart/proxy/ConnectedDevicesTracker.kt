package com.smart.proxy

import android.util.Log

import java.net.InetAddress
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

object ConnectedDevicesTracker {

    data class DeviceInfo(
        val ip: String,
        @Volatile var hostname: String = "",
        @Volatile var deviceType: String = "Device",
        @Volatile var modelOrOs: String = "",
        @Volatile var appOrBrowser: String = "",
        @Volatile var icon: String = "🌐",
        val activeConns: AtomicInteger = AtomicInteger(0),
        val totalBytes: AtomicLong = AtomicLong(0),
        val failedConnections: AtomicInteger = AtomicInteger(0),
        val suspiciousEvents: AtomicInteger = AtomicInteger(0),
        @Volatile var quarantineReason: String = "",
        @Volatile var lastSeenMs: Long = System.currentTimeMillis()
    ) {
        internal val rateLock = Any()
        internal var windowStartMs: Long = System.currentTimeMillis()
        internal var bytesInWindow: Long = 0L
        internal var recentFailWindowMs: Long = System.currentTimeMillis()
        internal var recentFailsInWindow: Int = 0
    }

    val revision = AtomicLong(0)

    private val devices = ConcurrentHashMap<String, DeviceInfo>()
    private val blockedIps: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    private val deviceSpeedLimitsKb = ConcurrentHashMap<String, Int>()

    // Bounded background pool for reverse DNS lookups (prevents thread explosion)
    private val dnsExecutor = ThreadPoolExecutor(
        0, 4, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(64),
        ThreadPoolExecutor.DiscardPolicy()
    )

    fun isBlocked(ip: String): Boolean = blockedIps.contains(PeerIdentity.canonical(ip))

    fun setBlockState(ip: String, blocked: Boolean) {
        if (blocked) {
            blockedIps.add(ip)
        } else {
            blockedIps.remove(ip)
            devices[ip]?.let {
                it.quarantineReason = ""
                it.suspiciousEvents.set(0)
            }
        }
        revision.incrementAndGet()
    }

    fun toggleBlock(ip: String): Boolean {
        val nowBlocked = !blockedIps.contains(ip)
        setBlockState(ip, nowBlocked)
        return nowBlocked
    }

    fun quarantineDevice(ip: String, reason: String) {
        if (ip.isBlank() || ip == "unknown" || ip == "127.0.0.1") return
        val info = devices.getOrPut(ip) { DeviceInfo(ip = ip) }
        info.quarantineReason = reason
        blockedIps.add(ip)
        revision.incrementAndGet()
    }

    fun setDeviceSpeedLimitKb(ip: String, limitKb: Int) {
        if (limitKb <= 0) {
            deviceSpeedLimitsKb.remove(ip)
        } else {
            deviceSpeedLimitsKb[ip] = limitKb
        }
        revision.incrementAndGet()
    }

    fun getDeviceSpeedLimitKb(ip: String): Int? = deviceSpeedLimitsKb[ip]

    fun clearDeviceSpeedLimits() {
        deviceSpeedLimitsKb.clear()
        revision.incrementAndGet()
    }

    fun onConnectionOpened(rawIp: String): DeviceInfo {
        // One canonical key everywhere: accept, handler, bytes, close.
        val ip = PeerIdentity.canonical(rawIp)
        var created = false
        val info = devices.getOrPut(ip) {
            created = true
            DeviceInfo(ip = ip)
        }
        info.activeConns.incrementAndGet()
        info.lastSeenMs = System.currentTimeMillis()
        revision.incrementAndGet()

        if (created && !PeerIdentity.isUnknown(ip)) {
            dnsExecutor.execute {
                try {
                    val addr = InetAddress.getByName(ip)
                    val resolved = addr.canonicalHostName
                    if (!resolved.isNullOrBlank() && resolved != ip) {
                        info.hostname = resolved.substringBefore(".local").substringBefore(".lan")
                        revision.incrementAndGet()
                    }
                } catch (e: Exception) { Log.w("SmartProxy", "ConnectedDevicesTracker: suppressed exception", e) }
            }
        }
        return info
    }

    fun onConnectionClosed(rawIp: String) {
        devices[PeerIdentity.canonical(rawIp)]?.let {
            val v = it.activeConns.decrementAndGet()
            if (v < 0) it.activeConns.set(0)
            it.lastSeenMs = System.currentTimeMillis()
            revision.incrementAndGet()
        }
    }

    fun recordConnectionFailure(ip: String): Int {
        val info = devices[ip] ?: return 0
        info.failedConnections.incrementAndGet()
        synchronized(info.rateLock) {
            val now = System.currentTimeMillis()
            if (now - info.recentFailWindowMs > 30_000L) {
                info.recentFailWindowMs = now
                info.recentFailsInWindow = 1
            } else {
                info.recentFailsInWindow++
            }
            return info.recentFailsInWindow
        }
    }

    fun recordSuspiciousHit(ip: String): Int {
        val info = devices.getOrPut(ip) { DeviceInfo(ip = ip) }
        return info.suspiciousEvents.incrementAndGet()
    }

    fun addBytes(rawIp: String, bytes: Long) {
        devices[PeerIdentity.canonical(rawIp)]?.let {
            it.totalBytes.addAndGet(bytes)
            it.lastSeenMs = System.currentTimeMillis()
        }
    }

    /**
     * Enforces aggregate per-device speed limit (in KB/s) across all parallel sockets from the same IP,
     * plus optional route-specific throttling (e.g. AI Hotspot Data Saver capping bulk OS updates).
     */
    fun throttleDeviceIfNeeded(
        ip: String,
        bytesTransferred: Int,
        globalLimitKbPerSec: Int,
        routeThrottleKbPerSec: Int = 0
    ) {
        if (bytesTransferred <= 0) return
        val deviceOverride = deviceSpeedLimitsKb[ip] ?: 0
        val baseDeviceLimit = if (deviceOverride > 0) deviceOverride else globalLimitKbPerSec
        val effectiveLimitKb = when {
            baseDeviceLimit > 0 && routeThrottleKbPerSec > 0 -> minOf(baseDeviceLimit, routeThrottleKbPerSec)
            routeThrottleKbPerSec > 0 -> routeThrottleKbPerSec
            else -> baseDeviceLimit
        }
        if (effectiveLimitKb <= 0) return

        val info = devices[ip] ?: return
        val limitBytes = effectiveLimitKb * 1024L
        var sleepMs = 0L

        synchronized(info.rateLock) {
            val now = System.currentTimeMillis()
            val elapsed = now - info.windowStartMs
            if (elapsed >= 1000L) {
                info.windowStartMs = now
                info.bytesInWindow = bytesTransferred.toLong()
            } else {
                info.bytesInWindow += bytesTransferred
                if (info.bytesInWindow >= limitBytes) {
                    sleepMs = (1000L - elapsed).coerceIn(10L, 1000L)
                    info.windowStartMs = now + sleepMs
                    info.bytesInWindow = 0L
                }
            }
        }

        if (sleepMs > 0L) {
            try {
                Thread.sleep(sleepMs)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    fun updateFromUserAgent(ip: String, rawUa: String?) {
        if (rawUa.isNullOrBlank()) return
        val info = devices[ip] ?: return
        val ua = rawUa.trim()
        val lower = ua.lowercase(Locale.US)
        var changed = false

        val browser = when {
            lower.contains("edg/") -> "Edge"
            lower.contains("opr/") || lower.contains("opera") -> "Opera"
            lower.contains("firefox/") -> "Firefox"
            lower.contains("chrome/") -> "Chrome"
            lower.contains("safari/") && !lower.contains("chrome") -> "Safari"
            lower.contains("telegram") -> "Telegram"
            lower.contains("curl/") -> "cURL"
            else -> ""
        }
        if (browser.isNotEmpty() && info.appOrBrowser != browser) {
            info.appOrBrowser = browser
            changed = true
        }

        val prevType = info.deviceType
        val prevModel = info.modelOrOs
        when {
            lower.contains("windows nt") -> {
                info.icon = "💻"
                info.deviceType = "Windows PC"
                info.modelOrOs = when {
                    lower.contains("windows nt 10.0") -> "Windows 10/11"
                    lower.contains("windows nt 6.3") -> "Windows 8.1"
                    lower.contains("windows nt 6.1") -> "Windows 7"
                    else -> "Windows"
                }
            }
            lower.contains("android") -> {
                info.icon = "📱"
                info.deviceType = "Android"
                val modelMatch = Regex("""Android[^;]*;\s*([^;)]+?)(?:\s+Build/|;|\))""").find(ua)
                val model = modelMatch?.groupValues?.getOrNull(1)?.trim() ?: ""
                if (model.isNotEmpty() && !model.equals("K", ignoreCase = true)) {
                    info.modelOrOs = model
                } else if (info.modelOrOs.isEmpty()) {
                    info.modelOrOs = "Android Phone"
                }
            }
            lower.contains("iphone") -> { info.icon = "📱"; info.deviceType = "iPhone"; info.modelOrOs = "iOS" }
            lower.contains("ipad") -> { info.icon = "📱"; info.deviceType = "iPad"; info.modelOrOs = "iPadOS" }
            lower.contains("macintosh") || lower.contains("mac os x") -> { info.icon = "💻"; info.deviceType = "Mac"; info.modelOrOs = "macOS" }
            lower.contains("cros") -> { info.icon = "💻"; info.deviceType = "Chromebook"; info.modelOrOs = "ChromeOS" }
            lower.contains("smart-tv") || lower.contains("smarttv") || lower.contains("tizen") || lower.contains("webos") -> {
                info.icon = "📺"
                info.deviceType = "Smart TV"
                info.modelOrOs = if (lower.contains("tizen")) "Samsung TV" else if (lower.contains("webos")) "LG TV" else "Smart TV"
            }
            lower.contains("playstation") || lower.contains("xbox") -> {
                info.icon = "🎮"
                info.deviceType = if (lower.contains("xbox")) "Xbox" else "PlayStation"
                info.modelOrOs = "Console"
            }
            lower.contains("linux") -> { info.icon = "💻"; info.deviceType = "Linux PC"; info.modelOrOs = "Linux" }
        }

        if (changed || info.deviceType != prevType || info.modelOrOs != prevModel) {
            revision.incrementAndGet()
        }
    }

    fun getDevicesSnapshot(): List<DeviceInfo> {
        val now = System.currentTimeMillis()
        return devices.values
            .filter { it.activeConns.get() > 0 || blockedIps.contains(it.ip) || (now - it.lastSeenMs) < 30 * 60 * 1000 }
            .sortedByDescending { it.lastSeenMs }
    }

    fun clear() {
        devices.clear()
        revision.incrementAndGet()
    }
}
