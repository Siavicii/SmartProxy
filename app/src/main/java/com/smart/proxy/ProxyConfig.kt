package com.smart.proxy

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale

object ProxyConfig {
    private const val PREFS_NAME = "smart_proxy_prefs"
    private const val KEY_PORT = "port"
    private const val KEY_SPEED_LIMIT_KB = "speed_limit_kb"
    private const val KEY_AUTO_BOOT = "auto_boot"
    private const val KEY_KILL_SWITCH = "kill_switch"
    private const val KEY_DIRECT_SOCKET = "direct_socket_bypass"
    private const val KEY_AUTH_ENABLED = "auth_enabled"
    private const val KEY_USERNAME = "username"
    private const val KEY_PASSWORD = "password"
    private const val KEY_ANOMALY_KB = "anomaly_kb"
    private const val KEY_GEMINI_KEY = "gemini_api_key"
    private const val KEY_GEMINI_MODEL = "gemini_model"
    private const val KEY_AUTO_STOP_HOUR = "auto_stop_hour"
    private const val KEY_DIRECT_DOMAINS = "direct_domains"
    private const val KEY_PROXY_DOMAINS = "proxy_domains"
    private const val KEY_NL_RULE = "nl_rule_text"

    private val defaultDirectDomains = setOf(
        ".ir", ".local", ".lan", ".intranet",
        ".shaparak.ir", ".gov.ir", ".org.ir", ".ac.ir", ".co.ir",
        ".digikala.com", ".snapp.ir", ".divar.ir", ".aparat.com", ".torob.com"
    )

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getPort(context: Context): Int = prefs(context).getInt(KEY_PORT, 8080)

    fun getSocksPort(context: Context): Int = (getPort(context) + 1).coerceAtMost(65535)

    fun getSpeedLimitKb(context: Context): Int = prefs(context).getInt(KEY_SPEED_LIMIT_KB, 0)

    fun isAutoStartOnBoot(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO_BOOT, false)

    fun isKillSwitchEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_KILL_SWITCH, true)

    fun isDirectSocketBypassEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_DIRECT_SOCKET, true)

    fun isAuthEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTH_ENABLED, false)

    fun getUsername(context: Context): String = prefs(context).getString(KEY_USERNAME, "") ?: ""

    fun getPassword(context: Context): String = prefs(context).getString(KEY_PASSWORD, "") ?: ""

    fun getAnomalyThresholdKb(context: Context): Int = prefs(context).getInt(KEY_ANOMALY_KB, 2048)

    fun getGeminiApiKey(context: Context): String = prefs(context).getString(KEY_GEMINI_KEY, "") ?: ""

    fun getGeminiModel(context: Context): String = prefs(context).getString(KEY_GEMINI_MODEL, "gemini-3.5-flash-lite") ?: "gemini-3.5-flash-lite"

    fun setGeminiModel(context: Context, model: String) {
        prefs(context).edit().putString(KEY_GEMINI_MODEL, model).apply()
    }

    fun getAutoStopHour(context: Context): Int = prefs(context).getInt(KEY_AUTO_STOP_HOUR, -1)

    fun setAutoStopHour(context: Context, hour: Int) {
        prefs(context).edit().putInt(KEY_AUTO_STOP_HOUR, hour).apply()
    }

    fun getDirectDomains(context: Context): MutableSet<String> {
        val stored = prefs(context).getStringSet(KEY_DIRECT_DOMAINS, null)
        return if (stored != null) HashSet(stored) else HashSet(defaultDirectDomains)
    }

    fun saveDirectDomains(context: Context, domains: Set<String>) {
        prefs(context).edit().putStringSet(KEY_DIRECT_DOMAINS, HashSet(domains)).apply()
    }

    fun removeDirectDomain(context: Context, domain: String) {
        val set = getDirectDomains(context)
        if (set.remove(domain)) saveDirectDomains(context, set)
    }

    fun getProxyDomains(context: Context): MutableSet<String> {
        val stored = prefs(context).getStringSet(KEY_PROXY_DOMAINS, null)
        return if (stored != null) HashSet(stored) else hashSetOf()
    }

    fun saveProxyDomains(context: Context, domains: Set<String>) {
        prefs(context).edit().putStringSet(KEY_PROXY_DOMAINS, HashSet(domains)).apply()
    }

    fun removeProxyDomain(context: Context, domain: String) {
        val set = getProxyDomains(context)
        if (set.remove(domain)) saveProxyDomains(context, set)
    }

    fun getLastNlRule(context: Context): String = prefs(context).getString(KEY_NL_RULE, "") ?: ""

    fun setLastNlRule(context: Context, rule: String) {
        prefs(context).edit().putString(KEY_NL_RULE, rule).apply()
    }

    fun resetSmartRules(context: Context) {
        prefs(context).edit()
            .remove(KEY_DIRECT_DOMAINS)
            .remove(KEY_PROXY_DOMAINS)
            .remove(KEY_AUTO_STOP_HOUR)
            .remove(KEY_NL_RULE)
            .apply()
    }

    fun save(
        context: Context,
        port: Int,
        speedLimitKb: Int,
        autoBoot: Boolean,
        killSwitch: Boolean,
        directSocketBypass: Boolean,
        authEnabled: Boolean,
        username: String,
        password: String,
        anomalyThresholdKb: Int,
        geminiApiKey: String
    ) {
        prefs(context).edit()
            .putInt(KEY_PORT, port.coerceIn(1024, 65534))
            .putInt(KEY_SPEED_LIMIT_KB, speedLimitKb.coerceAtLeast(0))
            .putBoolean(KEY_AUTO_BOOT, autoBoot)
            .putBoolean(KEY_KILL_SWITCH, killSwitch)
            .putBoolean(KEY_DIRECT_SOCKET, directSocketBypass)
            .putBoolean(KEY_AUTH_ENABLED, authEnabled)
            .putString(KEY_USERNAME, username)
            .putString(KEY_PASSWORD, password)
            .putInt(KEY_ANOMALY_KB, anomalyThresholdKb.coerceIn(128, 100000))
            .putString(KEY_GEMINI_KEY, geminiApiKey.trim())
            .apply()
    }

    /**
     * Universal VPN detection: works with ALL Android VPNs (V2Ray/Xray, WireGuard, OpenVPN,
     * Outline, Nekobox, Windscribe, ProtonVPN, etc.) via NetworkCapabilities + interface check.
     */
    fun isVpnActive(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null) {
            for (network in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(network) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    return true
                }
            }
        }
        // Fallback: inspect active virtual tunnel interfaces (tun, ppp, wg, utun, tap)
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return false
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val n = iface.name.lowercase(Locale.US)
                if (n.startsWith("tun") || n.startsWith("ppp") || n.startsWith("wg") ||
                    n.startsWith("utun") || n.startsWith("tap")
                ) {
                    return true
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    fun getUnderlyingDirectNetwork(context: Context): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        var cellularFallback: Network? = null
        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            ) {
                return network
            }
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                cellularFallback = network
            }
        }
        return cellularFallback
    }

    fun getLocalHotspotIp(): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            var fallbackIp: String? = null
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase(Locale.US)
                if (name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("wg") || name.startsWith("rmnet")) {
                    continue
                }
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (name.contains("ap") || name.contains("swlan") || name.contains("softap")) {
                            return ip
                        }
                        if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                            fallbackIp = ip
                        }
                    }
                }
            }
            return fallbackIp
        } catch (_: Exception) {
            return null
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
            mb >= 1.0 -> String.format(Locale.US, "%.2f MB", mb)
            else -> String.format(Locale.US, "%.1f KB", kb)
        }
    }
}
