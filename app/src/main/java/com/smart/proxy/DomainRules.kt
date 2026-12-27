package com.smart.proxy

import java.util.Locale
import kotlin.math.ln

/**
 * Pure domain/IP rule helpers, extracted from SmartAiEngine so they can be
 * unit-tested without Android. No Context, no I/O.
 */
object DomainRules {
    private val ipv4Regex = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    fun cleanHostOnly(rawHost: String): String {
        val cleanRaw = rawHost.trim().removeSurrounding("[", "]")
        return if (cleanRaw.count { it == ':' } == 1) {
            cleanRaw.substringBefore(":").lowercase(Locale.US).trim()
        } else {
            cleanRaw.lowercase(Locale.US).trim()
        }
    }

    fun matchesDomainRule(host: String, rule: String): Boolean {
        val clean = rule.lowercase(Locale.US).trim()
        if (clean.isEmpty()) return false
        return if (ipv4Regex.matches(clean) || clean.contains(":")) {
            host == clean
        } else if (clean.startsWith(".")) {
            val bare = clean.removePrefix(".")
            host == bare || host.endsWith(clean)
        } else {
            host == clean || host.endsWith(".$clean")
        }
    }

    fun isLikelyDgaDomain(host: String): Boolean {
        val parts = host.split(".")
        if (parts.size < 2) return false
        val mainLabel = parts[parts.size - 2]
        if (mainLabel.length < 17 || mainLabel.contains("-") || mainLabel.contains("_")) return false
        // Skip common legitimate CDN patterns
        if (mainLabel.contains("cloudflare") || mainLabel.contains("akamai") ||
            mainLabel.contains("amazonaws") || mainLabel.contains("googleusercontent") ||
            mainLabel.contains("microsoft") || mainLabel.contains("instagram") ||
            mainLabel.contains("whatsapp") || mainLabel.contains("telegram") ||
            mainLabel.contains("digikala") || mainLabel.contains("shaparak")
        ) return false

        val vowels = mainLabel.count { it in "aeiou" }
        val digits = mainLabel.count { it.isDigit() }
        val vowelRatio = vowels.toDouble() / mainLabel.length
        val entropy = shannonEntropy(mainLabel)

        return (entropy >= 3.85 && vowelRatio < 0.17) || (mainLabel.length >= 20 && entropy >= 3.95 && digits >= 4 && vowelRatio < 0.20)
    }

    // Iranian office-automation / ERP systems often live on .com/.net subdomains
    // (e.g. automation.company.com, didgah, chargoon, hamkaran) and must go direct.
    private val officeAutomationKeywords = listOf(
        "automation", "edari", "didgah", "chargoon", "hamkaran", "faragostar",
        "gamaelectronic", "behsad", "rayvarz", "bpms",
        "mizito", "payvast", "tadbir", "rahkaran", "sepand"
    )
    fun isOfficeAutomationHost(host: String): Boolean {
        val h = cleanHostOnly(host)
        return officeAutomationKeywords.any { h.contains(it) }
    }

    fun shannonEntropy(s: String): Double {
        if (s.isEmpty()) return 0.0
        val counts = IntArray(128)
        for (ch in s) {
            if (ch.code < 128) counts[ch.code]++
        }
        var entropy = 0.0
        val len = s.length.toDouble()
        for (c in counts) {
            if (c > 0) {
                val p = c / len
                entropy -= p * (ln(p) / ln(2.0))
            }
        }
        return entropy
    }

    fun isPrivateIp(host: String): Boolean {
        if (host == "::1" || host.startsWith("fe80:") || host.startsWith("fc") || host.startsWith("fd")) return true
        val parts = host.split(".")
        if (parts.size != 4) return false
        val a = parts[0].toIntOrNull() ?: return false
        val b = parts[1].toIntOrNull() ?: return false
        val c = parts[2].toIntOrNull() ?: return false
        val d = parts[3].toIntOrNull() ?: return false
        if (a !in 0..255 || b !in 0..255 || c !in 0..255 || d !in 0..255) return false
        return a == 127 || a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31)
    }

    fun normalizeHostOrIp(raw: String): String? {
        var s = raw.trim().lowercase(Locale.US)
        s = s.removePrefix("https://").removePrefix("http://")
        s = s.substringBefore("/").substringBefore("?")
        if (s.startsWith("[")) {
            s = s.substringAfter("[").substringBefore("]")
        } else if (s.count { it == ':' } == 1) {
            s = s.substringBefore(":")
        }
        s = s.removePrefix("www.").trim()
        if (s.isEmpty()) return null
        return if (isPrivateIp(s) || ipv4Regex.matches(s) || s.contains(":")) {
            s
        } else {
            if (s.startsWith(".")) s else ".$s"
        }
    }
}
