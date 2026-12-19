package com.smart.proxy

import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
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
        @Volatile var lastSeenMs: Long = System.currentTimeMillis()
    )

    private val devices = ConcurrentHashMap<String, DeviceInfo>()
    private val blockedIps = ConcurrentHashMap.newKeySet<String>()
    private val dnsExecutor = Executors.newCachedThreadPool()

    fun isBlocked(ip: String): Boolean = blockedIps.contains(ip)

    fun toggleBlock(ip: String): Boolean {
        return if (blockedIps.contains(ip)) {
            blockedIps.remove(ip)
            false
        } else {
            blockedIps.add(ip)
            true
        }
    }

    fun onConnectionOpened(ip: String): DeviceInfo {
        val isNew = !devices.containsKey(ip)
        val info = devices.getOrPut(ip) { DeviceInfo(ip = ip) }
        info.activeConns.incrementAndGet()
        info.lastSeenMs = System.currentTimeMillis()

        if (isNew) {
            dnsExecutor.execute {
                try {
                    val addr = InetAddress.getByName(ip)
                    val resolved = addr.canonicalHostName
                    if (!resolved.isNullOrBlank() && resolved != ip) {
                        info.hostname = resolved.substringBefore(".local").substringBefore(".lan")
                    }
                } catch (_: Exception) {}
            }
        }
        return info
    }

    fun onConnectionClosed(ip: String) {
        devices[ip]?.let {
            val v = it.activeConns.decrementAndGet()
            if (v < 0) it.activeConns.set(0)
            it.lastSeenMs = System.currentTimeMillis()
        }
    }

    fun addBytes(ip: String, bytes: Long) {
        devices[ip]?.let {
            it.totalBytes.addAndGet(bytes)
            it.lastSeenMs = System.currentTimeMillis()
        }
    }

    fun updateFromUserAgent(ip: String, rawUa: String?) {
        if (rawUa.isNullOrBlank()) return
        val info = devices[ip] ?: return
        val ua = rawUa.trim()
        val lower = ua.lowercase(Locale.US)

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
        if (browser.isNotEmpty()) info.appOrBrowser = browser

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
    }

    fun getDevicesSnapshot(): List<DeviceInfo> {
        val now = System.currentTimeMillis()
        return devices.values
            .filter { it.activeConns.get() > 0 || (now - it.lastSeenMs) < 30 * 60 * 1000 }
            .sortedByDescending { it.lastSeenMs }
    }

    fun clear() {
        devices.clear()
    }
}
