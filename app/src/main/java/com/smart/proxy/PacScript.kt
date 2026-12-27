package com.smart.proxy

import android.content.Context

/** Generates the PAC auto-config script from routing rules. */
object PacScript {
    fun generatePacScript(context: Context, ip: String, port: Int): String =
        buildPacScript(ProxyConfig.getDirectDomains(context), ProxyConfig.getProxyDomains(context), ProxyConfig.getBlockedDomains(context), ip, port)

    fun buildPacScript(directDomains: List<String>, proxyDomains: List<String>, blockedDomains: List<String>, ip: String, port: Int): String {

        val blockedChecks = blockedDomains
            .filter { it.isNotBlank() }
            .joinToString(" ||\n        ") { d ->
                val clean = d.replace("\"", "").trim()
                if (Regex("""^\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}$""").matches(clean) || clean.contains(":")) {
                    "host == \"$clean\""
                } else {
                    val bare = clean.removePrefix(".")
                    "dnsDomainIs(host, \".$bare\") || host == \"$bare\""
                }
            }

        val proxyChecks = proxyDomains
            .filter { it.isNotBlank() }
            .joinToString(" ||\n        ") { d ->
                val clean = d.replace("\"", "").trim()
                if (Regex("""^\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}$""").matches(clean) || clean.contains(":")) {
                    "host == \"$clean\""
                } else {
                    val bare = clean.removePrefix(".")
                    "dnsDomainIs(host, \".$bare\") || host == \"$bare\""
                }
            }

        val directChecks = directDomains
            .filter { it.isNotBlank() }
            .joinToString(" ||\n        ") { d ->
                val clean = d.replace("\"", "").trim()
                if (Regex("""^\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}$""").matches(clean) || clean.contains(":")) {
                    "host == \"$clean\""
                } else {
                    val bare = clean.removePrefix(".")
                    "dnsDomainIs(host, \".$bare\") || host == \"$bare\""
                }
            }

        val blockedBlock = if (blockedChecks.isNotEmpty()) {
            """
            if ($blockedChecks) {
                return "PROXY 127.0.0.1:9";
            }
            """.trimIndent()
        } else ""

        val proxyBlock = if (proxyChecks.isNotEmpty()) {
            """
            if ($proxyChecks) {
                return "PROXY $ip:$port; DIRECT";
            }
            """.trimIndent()
        } else ""

        val directBlock = if (directChecks.isNotEmpty()) {
            """
            if ($directChecks) {
                return "DIRECT";
            }
            """.trimIndent()
        } else ""

        return """
            function FindProxyForURL(url, host) {
                if (isPlainHostName(host) ||
                    host == "localhost" ||
                    shExpMatch(host, "127.*") ||
                    shExpMatch(host, "10.*") ||
                    shExpMatch(host, "192.168.*") ||
                    isInNet(host, "172.16.0.0", "255.240.0.0")) {
                    return "DIRECT";
                }
                $blockedBlock
                $proxyBlock
                $directBlock
                return "PROXY $ip:$port; DIRECT";
            }
        """.trimIndent()
    }

    // ==================== 5. PER-DEVICE + GLOBAL ANOMALY MONITOR ====================

    @Synchronized
}
