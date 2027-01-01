package com.smart.proxy

import android.util.Log

import android.content.Context
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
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
    private const val KEY_BLOCKED_DOMAINS = "blocked_domains"
    private const val KEY_NL_RULE = "nl_rule_text"
    private const val KEY_FLAG_STYLE = "flag_display_style"
    private const val KEY_ACCENT_HEX = "accent_color_hex"
    private const val KEY_SMART_FAILOVER = "ai_smart_failover"
    private const val KEY_DATA_SAVER = "ai_hotspot_data_saver"
    private const val KEY_THREAT_GUARD = "ai_threat_guard"
    private const val KEY_UPSTREAM_ENABLED = "upstream_enabled"
    private const val KEY_UPSTREAM_TYPE = "upstream_type"
    private const val KEY_UPSTREAM_HOST = "upstream_host"
    private const val KEY_UPSTREAM_PORT = "upstream_port"
    private const val KEY_UPSTREAM_USERNAME = "upstream_username"
    private const val KEY_UPSTREAM_PASSWORD = "upstream_password"

    const val ACCENT_LIME = "#C6FF00"
    const val ACCENT_CYAN = "#00E5FF"
    const val ACCENT_PURPLE = "#B388FF"
    const val ACCENT_AMBER = "#FFB300"
    const val ACCENT_RED = "#FF5252"

    const val FLAG_STYLE_WAVE3D = "wave3d"
    const val FLAG_STYLE_CLASSIC = "classic"
    const val FLAG_STYLE_STATIC = "static"

    private val defaultDirectDomains = setOf(
        ".ir", ".local", ".lan", ".intranet",
        ".shaparak.ir", ".gov.ir", ".org.ir", ".ac.ir", ".co.ir",
        ".digikala.com", ".snapp.ir", ".divar.ir", ".aparat.com", ".torob.com",
        ".chargoon.com", ".hamkaransystem.com", ".didgah.com", ".faragostar.com"
    )

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getPort(context: Context): Int = prefs(context).getInt(KEY_PORT, 8080)

    fun getSocksPort(context: Context): Int = (getPort(context) + 1).coerceAtMost(65535)

    fun getSpeedLimitKb(context: Context): Int = prefs(context).getInt(KEY_SPEED_LIMIT_KB, 0)

    fun setSpeedLimitKb(context: Context, kb: Int) {
        prefs(context).edit().putInt(KEY_SPEED_LIMIT_KB, kb.coerceAtLeast(0)).apply()
    }

    fun isAutoStartOnBoot(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO_BOOT, false)

    fun isKillSwitchEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_KILL_SWITCH, true)

    fun setKillSwitchEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_KILL_SWITCH, enabled).apply()
    }

    // Default OFF: on filtered networks a direct socket can connect and upload
    // while responses never return (upload works, download does not). Users who
    // want split-tunnel direct routing can enable it explicitly in settings.
    fun isDirectSocketBypassEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_DIRECT_SOCKET, false)

    fun isSmartFailoverEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_SMART_FAILOVER, true)

    fun setSmartFailoverEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SMART_FAILOVER, enabled).apply()
    }

    fun isDataSaverEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_DATA_SAVER, false)

    fun setDataSaverEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DATA_SAVER, enabled).apply()
    }

    fun isThreatGuardEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_THREAT_GUARD, true)

    fun setThreatGuardEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_THREAT_GUARD, enabled).apply()
    }

    /**
     * Upstream proxy chaining (e.g. Arman VPN's own LAN proxy
     * phone-LAN-IP:10810). Default OFF so the healthy no-VPN and inside-TUN
     * paths are unchanged; when ON, outbound traffic is chained through it
     * with no direct fallback. Password is Keystore-encrypted like the rest.
     */
    fun getUpstreamProxy(context: Context): UpstreamProxy.Config {
        val p = prefs(context)
        val rawPass = p.getString(KEY_UPSTREAM_PASSWORD, "") ?: ""
        val plainPass = if (rawPass.isEmpty()) "" else SecretVault.decrypt(rawPass)
        if (rawPass.isNotEmpty() && !rawPass.startsWith("enc:")) {
            p.edit().putString(KEY_UPSTREAM_PASSWORD, SecretVault.encrypt(plainPass)).apply()
        }
        return UpstreamProxy.Config(
            enabled = p.getBoolean(KEY_UPSTREAM_ENABLED, false),
            type = UpstreamProxy.parseType(p.getString(KEY_UPSTREAM_TYPE, "SOCKS5")),
            host = p.getString(KEY_UPSTREAM_HOST, "") ?: "",
            port = p.getInt(KEY_UPSTREAM_PORT, 10810),
            username = p.getString(KEY_UPSTREAM_USERNAME, "") ?: "",
            password = plainPass
        )
    }

    fun saveUpstreamProxy(context: Context, config: UpstreamProxy.Config) {
        prefs(context).edit()
            .putBoolean(KEY_UPSTREAM_ENABLED, config.enabled)
            .putString(KEY_UPSTREAM_TYPE, config.type.name)
            .putString(KEY_UPSTREAM_HOST, config.host.trim())
            .putInt(KEY_UPSTREAM_PORT, config.port)
            .putString(KEY_UPSTREAM_USERNAME, config.username.trim())
            .putString(KEY_UPSTREAM_PASSWORD, SecretVault.encrypt(config.password))
            .apply()
    }

    fun isAuthEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTH_ENABLED, false)

    fun getUsername(context: Context): String = prefs(context).getString(KEY_USERNAME, "") ?: ""

    fun getPassword(context: Context): String {
        val raw = prefs(context).getString(KEY_PASSWORD, "") ?: ""
        if (raw.isEmpty()) return ""
        val plain = SecretVault.decrypt(raw)
        if (!raw.startsWith("enc:")) {
            prefs(context).edit().putString(KEY_PASSWORD, SecretVault.encrypt(plain)).apply()
        }
        return plain
    }

    fun getAnomalyThresholdKb(context: Context): Int = prefs(context).getInt(KEY_ANOMALY_KB, 2048)

    fun getGeminiApiKey(context: Context): String {
        val raw = prefs(context).getString(KEY_GEMINI_KEY, "") ?: ""
        if (raw.isEmpty()) return ""
        val plain = SecretVault.decrypt(raw)
        if (!raw.startsWith("enc:")) {
            prefs(context).edit().putString(KEY_GEMINI_KEY, SecretVault.encrypt(plain)).apply()
        }
        return plain
    }

    fun getGeminiModel(context: Context): String =
        prefs(context).getString(KEY_GEMINI_MODEL, "gemini-2.5-flash") ?: "gemini-2.5-flash"

    fun setGeminiModel(context: Context, model: String) {
        prefs(context).edit().putString(KEY_GEMINI_MODEL, model).apply()
    }

    fun getFlagStyle(context: Context): String =
        prefs(context).getString(KEY_FLAG_STYLE, FLAG_STYLE_WAVE3D) ?: FLAG_STYLE_WAVE3D

    fun setFlagStyle(context: Context, style: String) {
        prefs(context).edit().putString(KEY_FLAG_STYLE, style).apply()
    }

    fun getAccentColorHex(context: Context): String =
        prefs(context).getString(KEY_ACCENT_HEX, ACCENT_LIME) ?: ACCENT_LIME

    fun setAccentColorHex(context: Context, hex: String) {
        prefs(context).edit().putString(KEY_ACCENT_HEX, hex).apply()
    }

    fun getAccentColorInt(context: Context): Int {
        return try {
            Color.parseColor(getAccentColorHex(context))
        } catch (e: Exception) {
                Log.w("SmartProxy", "ProxyConfig: suppressed exception", e)
                Color.parseColor(ACCENT_LIME)
            }
    }

    fun isPersianLocale(context: Context): Boolean {
        val appLocales = AppCompatDelegate.getApplicationLocales()
        if (!appLocales.isEmpty) {
            return appLocales[0]?.language == "fa"
        }
        val cfgLocale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            context.resources.configuration.locales[0]
        } else {
            @Suppress("DEPRECATION")
            context.resources.configuration.locale
        }
        return (cfgLocale?.language ?: Locale.getDefault().language) == "fa"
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

    fun getBlockedDomains(context: Context): MutableSet<String> {
        val stored = prefs(context).getStringSet(KEY_BLOCKED_DOMAINS, null)
        return if (stored != null) HashSet(stored) else hashSetOf()
    }

    fun saveBlockedDomains(context: Context, domains: Set<String>) {
        prefs(context).edit().putStringSet(KEY_BLOCKED_DOMAINS, HashSet(domains)).apply()
    }

    fun getLastNlRule(context: Context): String = prefs(context).getString(KEY_NL_RULE, "") ?: ""

    fun setLastNlRule(context: Context, rule: String) {
        prefs(context).edit().putString(KEY_NL_RULE, rule).apply()
    }

    fun resetSmartRules(context: Context) {
        prefs(context).edit()
            .remove(KEY_DIRECT_DOMAINS)
            .remove(KEY_PROXY_DOMAINS)
            .remove(KEY_BLOCKED_DOMAINS)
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
        geminiApiKey: String,
        smartFailover: Boolean = isSmartFailoverEnabled(context),
        dataSaver: Boolean = isDataSaverEnabled(context),
        threatGuard: Boolean = isThreatGuardEnabled(context)
    ) {
        prefs(context).edit()
            .putInt(KEY_PORT, port.coerceIn(1024, 65534))
            .putInt(KEY_SPEED_LIMIT_KB, speedLimitKb.coerceAtLeast(0))
            .putBoolean(KEY_AUTO_BOOT, autoBoot)
            .putBoolean(KEY_KILL_SWITCH, killSwitch)
            .putBoolean(KEY_DIRECT_SOCKET, directSocketBypass)
            .putBoolean(KEY_SMART_FAILOVER, smartFailover)
            .putBoolean(KEY_DATA_SAVER, dataSaver)
            .putBoolean(KEY_THREAT_GUARD, threatGuard)
            .putBoolean(KEY_AUTH_ENABLED, authEnabled)
            .putString(KEY_USERNAME, username)
            .putString(KEY_PASSWORD, SecretVault.encrypt(password))
            .putInt(KEY_ANOMALY_KB, anomalyThresholdKb.coerceIn(128, 100000))
            .putString(KEY_GEMINI_KEY, SecretVault.encrypt(geminiApiKey.trim()))
            .apply()
    }

    /**
     * Universal VPN detection: works with ALL Android VPNs (V2Ray/Xray, WireGuard, OpenVPN,
     * Outline, Nekobox, Windscribe, ProtonVPN, etc.) via NetworkCapabilities + interface check.
     */
    fun isVpnActive(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm != null) {
            @Suppress("DEPRECATION")
            for (network in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(network) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    return true
                }
            }
        }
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
        } catch (e: Exception) {
                Log.w("SmartProxy", "ProxyConfig: suppressed exception", e)
                false
            }
    }

    /** Pure selection logic (unit-tested): index of best VPN candidate or -1. */
    fun selectVpnCandidate(candidates: List<Triple<Boolean, Boolean, Boolean>>): Int {
        // Triple(isVpn, hasInternet, validated)
        var best = -1; var bestScore = -1
        candidates.forEachIndexed { i, (isVpn, internet, validated) ->
            if (!isVpn) return@forEachIndexed
            val score = (if (internet) 2 else 0) + (if (validated) 1 else 0)
            if (score > bestScore) { bestScore = score; best = i }
        }
        return best
    }

    /**
     * The active VPN network of ANY Android VPN app (Windscribe, WireGuard,
     * OpenVPN, V2Ray/Xray, Outline, Proton, ...), or null when no VPN is up.
     * Upstream sockets must be bound to this network explicitly: relying on
     * the process default network only worked with VPNs that also became the
     * default network for this app (e.g. Windscribe); other VPNs left proxy
     * traffic outside the tunnel.
     */
    fun getVpnNetwork(context: Context): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        @Suppress("DEPRECATION")
        val networks = cm.allNetworks.toList()
        val flags = networks.map { network ->
            val caps = cm.getNetworkCapabilities(network)
            Triple(
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true,
                caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true,
                caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            )
        }
        val idx = selectVpnCandidate(flags)
        return if (idx >= 0) networks[idx] else null
    }

    /** True when the VPN is this app's default network (app is inside the TUN). */
    fun isVpnDefaultNetwork(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val active = cm.activeNetwork ?: return false
        return cm.getNetworkCapabilities(active)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    enum class UpstreamStrategy { DIRECT_NO_VPN, TUN_DEFAULT, BIND_VPN_ONLY }

    /**
     * Pure strategy logic (unit-tested).
     * TUN_DEFAULT: app is inside the VPN TUN (e.g. WindBro/sing-box strict_route).
     * A plain socket is captured by the TUN and system DNS returns the VPN's
     * FakeIP mapping; explicitly binding to the VPN Network can be rejected
     * (EPERM) or bypass the FakeIP/sniff path, so it is only a fallback.
     * BIND_VPN_ONLY: a VPN exists but is not this app's default network, i.e.
     * SmartProxy is likely excluded from that VPN. Never fall back to direct
     * here: that would leak traffic outside the tunnel the user expects.
     */
    fun selectUpstreamStrategy(vpnPresent: Boolean, vpnIsDefault: Boolean): UpstreamStrategy = when {
        !vpnPresent -> UpstreamStrategy.DIRECT_NO_VPN
        vpnIsDefault -> UpstreamStrategy.TUN_DEFAULT
        else -> UpstreamStrategy.BIND_VPN_ONLY
    }

    enum class VpnMode { NO_VPN, INSIDE_TUN, EXCLUDED_FROM_VPN }

    /** Pure mode detection (unit-tested). */
    fun selectVpnMode(vpnPresent: Boolean, vpnIsDefault: Boolean): VpnMode = when {
        !vpnPresent -> VpnMode.NO_VPN
        vpnIsDefault -> VpnMode.INSIDE_TUN
        else -> VpnMode.EXCLUDED_FROM_VPN
    }

    fun vpnMode(context: Context): VpnMode = selectVpnMode(
        vpnPresent = getVpnNetwork(context) != null || isVpnActive(context),
        vpnIsDefault = isVpnDefaultNetwork(context)
    )

    /**
     * True when the LAN listener bind was refused by Android (EPERM): the VPN
     * does not allow bypassing its tunnel (no allowBypass / no split tunnel,
     * e.g. WindBro). No app-side trick (separate process, requestNetwork
     * NOT_VPN) can bind the underlying Wi-Fi in that state; the working
     * paths are a tether interface (hotspot/USB) or a VPN with Allow LAN.
     */
    fun isBindRefused(error: String?): Boolean =
        error != null && (error.contains("EPERM") || error.contains("Operation not permitted"))

    fun needsTetherWorkaround(mode: VpnMode, listenerError: String?): Boolean =
        mode == VpnMode.INSIDE_TUN && isBindRefused(listenerError)

    /** Tether (hotspot/USB) interface names: clients reach the phone here. */
    fun isTetherInterface(name: String): Boolean {
        val n = name.lowercase(Locale.US)
        return n.contains("ap") || n.contains("swlan") || n.contains("softap") ||
            n.startsWith("rndis") || n.startsWith("usb") || n == "wlan1" || n.startsWith("ncm")
    }

    /** IPv4 of the hotspot/USB tether interface, or null when tethering is off. */
    fun getTetherIp(): String? {
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                if (!isTetherInterface(iface.name)) continue
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (isRfc1918PrivateIpv4(ip)) return ip
                    }
                }
            }
            null
        } catch (e: Exception) {
            Log.w("SmartProxy", "ProxyConfig: tether ip failed", e)
            null
        }
    }

    /** Same /24 subnet (pure, unit-tested): LAN client vs tether client. */
    fun sameSubnet24(a: String?, b: String?): Boolean {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return false
        val pa = a.split("."); val pb = b.split(".")
        if (pa.size != 4 || pb.size != 4) return false
        return pa.take(3) == pb.take(3)
    }

    /** sing-box/WindBro FakeIP range 198.18.0.0/15 (pure, unit-tested). */
    fun isFakeIpv4(ip: String): Boolean {
        val parts = ip.split(".")
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        if (parts.any { (it.toIntOrNull() ?: -1) !in 0..255 }) return false
        return a == 198 && b in 18..19
    }

    /**
     * Order upstream candidate addresses for excluded-from-VPN mode
     * (pure, unit-tested): real IPv4 first, then FakeIP IPv4 (its domain
     * mapping may be missing when the DNS answer did not pass through the
     * VPN's FakeIP DNS, which black-holes the connection: upload flows,
     * download stays zero), then IPv6. Duplicates removed, order stable.
     */
    fun orderUpstreamAddresses(addresses: List<String>): List<String> {
        val unique = addresses.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        fun rank(ip: String): Int = when {
            ip.contains(":") -> 2
            isFakeIpv4(ip) -> 1
            else -> 0
        }
        return unique.sortedBy { rank(it) }
    }

    fun getUnderlyingDirectNetwork(context: Context): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        var cellularFallback: Network? = null
        @Suppress("DEPRECATION")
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

    /**
     * Underlying LAN network (Wi-Fi/Ethernet, never VPN) for inbound
     * listeners. Unlike [getUnderlyingDirectNetwork] this does not require
     * INTERNET capability: a Wi-Fi LAN without internet must still accept
     * proxy clients from the same network.
     */
    fun getLanNetwork(context: Context): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        @Suppress("DEPRECATION")
        for (network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(network) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            ) return network
        }
        return null
    }

    fun lanNetworkLabel(context: Context, network: Network?): String {
        if (network == null) return "all interfaces"
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.getNetworkCapabilities(network)
        return when {
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "Wi-Fi"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "Ethernet"
            else -> "LAN"
        }
    }

    fun formatListenerStatus(proto: String, ip: String?, port: Int, label: String, boundToLan: Boolean, error: String?): String {
        val addr = if (ip.isNullOrBlank()) "*:$port" else "$ip:$port"
        val bind = if (boundToLan) "bound to $label" else "NOT bound to LAN ($label)"
        val err = if (error.isNullOrBlank()) "" else " — $error"
        return "$proto $addr $bind$err"
    }

    fun isRfc1918PrivateIpv4(ip: String): Boolean {
        val parts = ip.split(".")
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        val c = parts[2].toIntOrNull() ?: return false
        val d = parts[3].toIntOrNull() ?: return false
        if (a !in 0..255 || b !in 0..255 || c !in 0..255 || d !in 0..255) return false
        return a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31)
    }

    fun getLocalHotspotIp(): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            var tetherIp: String? = null
            var lanIp: String? = null
            var fallbackIp: String? = null

            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase(Locale.US)
                if (name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("wg") ||
                    name.startsWith("utun") || name.startsWith("tap") || name.startsWith("clat") ||
                    name.startsWith("dummy") || name.contains("rmnet") || name.contains("ccmni") ||
                    name.contains("pdp")
                ) {
                    continue
                }
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (!isRfc1918PrivateIpv4(ip)) continue

                        when {
                            name.contains("ap") || name.contains("swlan") || name.contains("softap") ||
                                name.startsWith("rndis") || name.startsWith("usb") || name == "wlan1" -> {
                                tetherIp = ip
                            }
                            name.startsWith("eth") || name.startsWith("wlan") -> {
                                if (lanIp == null) lanIp = ip
                            }
                            else -> {
                                if (fallbackIp == null) fallbackIp = ip
                            }
                        }
                    }
                }
            }
            return lanIp ?: tetherIp ?: fallbackIp // Wi-Fi LAN first; tun/VPN interfaces excluded above
        } catch (e: Exception) {
                Log.w("SmartProxy", "ProxyConfig: suppressed exception", e)
                return null
            }
    }

    fun isSelfProxyTarget(host: String, port: Int, httpPort: Int, socksPort: Int): Boolean {
        if (port != httpPort && port != socksPort) return false
        val clean = host.trim().removeSurrounding("[", "]").lowercase(Locale.US)
        if (clean == "localhost" || clean == "127.0.0.1" || clean == "::1" || clean == "0.0.0.0") {
            return true
        }
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return false
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addrHost = addrs.nextElement().hostAddress
                        ?.substringBefore("%")
                        ?.lowercase(Locale.US)
                    if (addrHost == clean) return true
                }
            }
            false
        } catch (e: Exception) {
                Log.w("SmartProxy", "ProxyConfig: suppressed exception", e)
                false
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
