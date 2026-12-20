package com.smart.proxy

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import kotlin.math.sqrt

object SmartAiEngine {

    enum class ErrorType {
        TIMEOUT, DNS_ERROR, CONNECT_FAIL, AUTH_407, KILL_SWITCH_503
    }

    data class DomainStat(
        var success: Int = 0,
        var failures: Int = 0,
        var avgLatencyMs: Long = 0
    )

    data class DiagnosticEvent(
        val timestamp: Long,
        val type: ErrorType,
        val host: String,
        val detail: String
    )

    data class AnomalyState(
        val isAnomalous: Boolean,
        val level: Int,
        val message: String
    )

    data class ParsedRuleResult(
        val addedDirect: List<String>,
        val addedProxy: List<String>,
        val autoStopHour: Int?,
        val summary: String,
        val usedCloudAi: Boolean
    )

    data class AiConnectionTestResult(
        val success: Boolean,
        val modelName: String,
        val latencyMs: Long,
        val message: String
    )

    private val fallbackModels = listOf(
        "gemini-2.5-flash",
        "gemini-2.5-flash-lite",
        "gemini-3-flash-preview",
        "gemini-2.0-flash"
    )

    private val multiPartCcTlds = setOf(
        "co.ir", "ac.ir", "gov.ir", "org.ir", "net.ir", "sch.ir", "id.ir",
        "co.uk", "org.uk", "ac.uk", "gov.uk",
        "com.au", "net.au", "org.au",
        "com.tr", "org.tr", "gov.tr",
        "co.jp", "co.kr", "com.br", "com.cn"
    )

    private val ipv4Regex = Regex("""^\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}$""")
    private val wordAiRegex = Regex("""(?<![a-z0-9])ai(?![a-z0-9])""")

    private val domainStats = ConcurrentHashMap<String, DomainStat>()
    private val recentEvents = ConcurrentLinkedDeque<DiagnosticEvent>()
    private val speedWindow = ArrayDeque<Long>()

    @Volatile
    var currentAnomaly: AnomalyState = AnomalyState(false, 0, "Traffic pattern: Normal ✓")

    private val bankDomains = listOf(
        ".shaparak.ir", ".bmi.ir", ".bankmellat.ir", ".tejaratbank.ir",
        ".bsi.ir", ".bpi.ir", ".samanbank.ir", ".blu.bank", ".sep.ir", ".pec.ir"
    )
    private val iranianAndOfficeDomains = listOf(
        ".ir", ".gov.ir", ".org.ir", ".ac.ir", ".co.ir", ".local", ".lan", ".intranet",
        ".digikala.com", ".snapp.ir", ".divar.ir", ".aparat.com", ".varzesh3.com", ".my.gov.ir"
    )
    private val aiDomains = listOf(
        ".openai.com", ".chatgpt.com", ".claude.ai", ".anthropic.com",
        ".gemini.google.com", ".perplexity.ai", ".copilot.microsoft.com"
    )
    private val socialVideoDomains = listOf(
        ".youtube.com", ".googlevideo.com", ".youtu.be", ".instagram.com",
        ".cdninstagram.com", ".t.me", ".telegram.org", ".x.com", ".twitter.com"
    )

    private fun extractApiErrorMessage(conn: HttpURLConnection): String {
        return try {
            val stream = conn.errorStream ?: return ""
            val errBody = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            JSONObject(errBody).optJSONObject("error")?.optString("message") ?: errBody.take(180)
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * Extracts response text from Gemini candidates while skipping internal thinking parts ("thought": true).
     */
    private fun extractCandidateText(json: JSONObject): String? {
        val candidates = json.optJSONArray("candidates") ?: return null
        if (candidates.length() == 0) return null
        val parts = candidates.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: return null
        val sb = StringBuilder()
        var fallbackFirstText: String? = null
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            val t = part.optString("text", "")
            if (t.isNotEmpty()) {
                if (fallbackFirstText == null) fallbackFirstText = t
                if (!part.optBoolean("thought", false)) {
                    if (sb.isNotEmpty()) sb.append("\n")
                    sb.append(t)
                }
            }
        }
        val result = if (sb.isNotEmpty()) sb.toString().trim() else fallbackFirstText?.trim()
        return result?.takeIf { it.isNotEmpty() }
    }

    /**
     * Dynamically scores Gemini models so the NEWEST active generation
     * is prioritized over legacy models.
     */
    private fun modelRank(name: String): Double {
        val n = name.lowercase(Locale.US)
        val verMatch = Regex("""gemini-(\d+)(?:\.(\d+))?""").find(n)
        val major = verMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val minor = verMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
        var score = major * 100.0 + minor * 10.0

        // Prefer fast flash / flash-lite models for proxy rules & diagnostics
        if (n.contains("flash-lite")) score += 6.0
        else if (n.contains("flash")) score += 5.0
        else if (n.contains("pro")) score += 2.0

        // Prefer stable over preview/exp/latest aliases with date suffixes
        if (n.contains("preview") || n.contains("exp")) score -= 3.0
        if (Regex("""-\d{3,}$""").containsMatchIn(n)) score -= 1.0

        return score
    }

    private fun extractSuggestedModel(errorMessage: String, failedModel: String): String? {
        val matches = Regex("""models/([a-zA-Z0-9._-]+)""").findAll(errorMessage)
            .map { it.groupValues[1].trim().trimEnd('.', ',', ';') }
            .filter { it.isNotEmpty() && !it.equals(failedModel, ignoreCase = true) }
            .toList()
        return matches.firstOrNull()
    }

    private fun discoverAvailableModels(apiKey: String): Pair<List<String>, String?> {
        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models?key=$apiKey")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 10000
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                val msg = extractApiErrorMessage(conn)
                return emptyList<String>() to "HTTP $code${if (msg.isNotEmpty()) ": $msg" else ""}"
            }

            val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val arr = JSONObject(body).optJSONArray("models") ?: JSONArray()
            val blockedKeywords = listOf(
                "embedding", "aqa", "imagen", "veo", "tts", "audio",
                "robotics", "computer-use", "deep-research", "vision", "gemma", "live"
            )

            val discovered = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val methods = item.optJSONArray("supportedGenerationMethods") ?: continue
                var supportsGenerate = false
                for (m in 0 until methods.length()) {
                    if (methods.optString(m) == "generateContent") {
                        supportsGenerate = true
                        break
                    }
                }
                if (!supportsGenerate) continue

                val shortName = item.optString("name", "").removePrefix("models/").trim()
                val lower = shortName.lowercase(Locale.US)
                if (!lower.startsWith("gemini")) continue
                if (blockedKeywords.any { lower.contains(it) }) continue
                discovered.add(shortName)
            }

            val sorted = discovered.distinct().sortedWith(
                compareByDescending<String> { modelRank(it) }.thenBy { it.length }
            )
            sorted to null
        } catch (e: Exception) {
            emptyList<String>() to (e.message ?: "Network error")
        }
    }

    fun testGeminiConnection(context: Context, apiKey: String): AiConnectionTestResult {
        val key = apiKey.trim()
        val isFa = ProxyConfig.isPersianLocale(context)
        if (key.isEmpty()) {
            return AiConnectionTestResult(false, "", 0, if (isFa) "کلید API وارد نشده است." else "API key is empty.")
        }

        val (discoveredModels, listError) = discoverAvailableModels(key)
        if (discoveredModels.isEmpty() && listError != null) {
            if (listError.startsWith("HTTP 400") || listError.startsWith("HTTP 401") || listError.startsWith("HTTP 403")) {
                val failMsg = if (isFa) "اتصال ناموفق ✗\n$listError" else "Connection Failed ✗\n$listError"
                return AiConnectionTestResult(false, "", 0, failMsg)
            }
        }

        val queue = ArrayDeque<String>()
        val seen = HashSet<String>()
        fun enqueue(m: String, toFront: Boolean = false) {
            val clean = m.trim()
            if (clean.isEmpty() || !seen.add(clean)) return
            if (toFront) queue.addFirst(clean) else queue.addLast(clean)
        }

        discoveredModels.take(10).forEach { enqueue(it) }
        fallbackModels.forEach { enqueue(it) }

        val attemptErrors = mutableListOf<String>()
        var attempts = 0
        while (queue.isNotEmpty() && attempts < 12) {
            val model = queue.removeFirst()
            attempts++
            val start = System.currentTimeMillis()
            try {
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$key")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8000
                    readTimeout = 10000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                }
                val body = JSONObject().put(
                    "contents",
                    JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", "Reply with OK only."))))
                )
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
                val code = conn.responseCode
                val latency = System.currentTimeMillis() - start

                if (code in 200..299) {
                    val responseText = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
                    val json = JSONObject(responseText)
                    val reportedModel = json.optString("modelVersion", model).ifBlank { model }
                    ProxyConfig.setGeminiModel(context, model)
                    val msg = if (isFa) {
                        "اتصال موفق ✓\nمدل فعال: $reportedModel\nپینگ: ${latency}ms" +
                            if (discoveredModels.isNotEmpty()) "\nمدل‌های در دسترس: ${discoveredModels.size}" else ""
                    } else {
                        "Connected ✓\nActive Model: $reportedModel\nLatency: ${latency}ms" +
                            if (discoveredModels.isNotEmpty()) "\nAvailable Models: ${discoveredModels.size}" else ""
                    }
                    return AiConnectionTestResult(true, reportedModel, latency, msg)
                } else {
                    val apiMsg = extractApiErrorMessage(conn)
                    val suggested = extractSuggestedModel(apiMsg, model)
                    if (suggested != null) {
                        enqueue(suggested, toFront = true)
                    }
                    attemptErrors.add("$model -> HTTP $code${if (apiMsg.isNotEmpty()) ": ${apiMsg.take(140)}" else ""}")
                    if (code == 400 || code == 401 || code == 403) break
                }
            } catch (e: Exception) {
                attemptErrors.add("$model -> ${e.message ?: "Network error"}")
                break
            }
        }

        val detail = if (attemptErrors.isNotEmpty()) {
            attemptErrors.take(2).joinToString("\n")
        } else {
            listError ?: "Unknown error"
        }
        val failMsg = if (isFa) "اتصال ناموفق ✗\n$detail" else "Connection Failed ✗\n$detail"
        return AiConnectionTestResult(false, "", 0, failMsg)
    }

    fun shouldBypassVpn(context: Context, rawHost: String): Boolean {
        val cleanRaw = rawHost.trim().removeSurrounding("[", "]")
        val host = if (cleanRaw.count { it == ':' } == 1) {
            cleanRaw.substringBefore(":").lowercase(Locale.US).trim()
        } else {
            cleanRaw.lowercase(Locale.US).trim()
        }
        if (host.isEmpty()) return false
        if (host == "localhost" || host == "::1") return true
        if (!host.contains(".") && !host.contains(":")) return true
        if (isPrivateIp(host)) return true

        val directRules = ProxyConfig.getDirectDomains(context)
        for (rule in directRules) {
            val clean = rule.lowercase(Locale.US).trim()
            if (clean.isEmpty()) continue
            if (ipv4Regex.matches(clean)) {
                if (host == clean) return true
            } else if (clean.startsWith(".")) {
                val bare = clean.removePrefix(".")
                if (host == bare || host.endsWith(clean)) return true
            } else {
                if (host == clean || host.endsWith(".$clean")) return true
            }
        }
        return false
    }

    private fun isPrivateIp(host: String): Boolean {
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

    fun addDirectEntry(context: Context, rawEntry: String): String? {
        val cleaned = normalizeHostOrIp(rawEntry) ?: return null
        val direct = ProxyConfig.getDirectDomains(context)
        val proxy = ProxyConfig.getProxyDomains(context)
        direct.add(cleaned)
        proxy.remove(cleaned)
        proxy.remove(cleaned.removePrefix("."))
        ProxyConfig.saveDirectDomains(context, direct)
        ProxyConfig.saveProxyDomains(context, proxy)
        return cleaned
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

    fun recordDomainResult(
        context: Context,
        rawHost: String,
        success: Boolean,
        latencyMs: Long,
        errorType: ErrorType? = null,
        errorDetail: String = ""
    ) {
        val host = extractRootDomain(rawHost)
        if (host.isBlank()) return
        val stat = domainStats.getOrPut(host) { DomainStat() }
        var shouldAutoAddProxy = false
        synchronized(stat) {
            if (success) {
                stat.success++
                stat.avgLatencyMs = if (stat.avgLatencyMs == 0L) latencyMs else (stat.avgLatencyMs + latencyMs) / 2
            } else {
                stat.failures++
                if (stat.failures >= 2) {
                    shouldAutoAddProxy = true
                }
            }
        }
        if (!success) {
            if (errorType != null) recordEvent(errorType, host, errorDetail)
            if (shouldAutoAddProxy && !shouldBypassVpn(context, host) && !host.endsWith(".ir")) {
                val normalized = normalizeHostOrIp(host)
                if (normalized != null) {
                    val proxy = ProxyConfig.getProxyDomains(context)
                    if (proxy.add(normalized)) ProxyConfig.saveProxyDomains(context, proxy)
                }
            }
        }
    }

    fun recordEvent(type: ErrorType, host: String, detail: String) {
        recentEvents.addFirst(DiagnosticEvent(System.currentTimeMillis(), type, host, detail))
        while (recentEvents.size > 40) {
            recentEvents.pollLast() ?: break
        }
    }

    fun clearLearning(context: Context) {
        domainStats.clear()
        recentEvents.clear()
        ProxyConfig.resetSmartRules(context)
    }

    fun generatePacScript(context: Context, ip: String, port: Int): String {
        val directDomains = ProxyConfig.getDirectDomains(context)
        val proxyDomains = ProxyConfig.getProxyDomains(context)

        val directChecks = directDomains
            .filter { it.isNotBlank() }
            .joinToString(" ||\n        ") { d ->
                val clean = d.replace("\"", "").trim()
                if (ipv4Regex.matches(clean) || clean.contains(":")) {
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
                if (ipv4Regex.matches(clean) || clean.contains(":")) {
                    "host == \"$clean\""
                } else {
                    val bare = clean.removePrefix(".")
                    "dnsDomainIs(host, \".$bare\") || host == \"$bare\""
                }
            }

        val directBlock = if (directChecks.isNotEmpty()) {
            """
            if ($directChecks) {
                return "DIRECT";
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
                $directBlock
                $proxyBlock
                return "PROXY $ip:$port; DIRECT";
            }
        """.trimIndent()
    }

    @Synchronized
    fun updateTrafficSample(context: Context, bytesPerSec: Long, activeConns: Int): AnomalyState {
        val thresholdBytes = ProxyConfig.getAnomalyThresholdKb(context) * 1024L
        if (speedWindow.size >= 20) speedWindow.removeFirst()
        speedWindow.addLast(bytesPerSec)

        val mean = if (speedWindow.isNotEmpty()) speedWindow.average() else 0.0
        val variance = if (speedWindow.size > 3) speedWindow.map { (it - mean) * (it - mean) }.average() else 0.0
        val stdDev = sqrt(variance)
        val zScore = if (stdDev > 10240.0) (bytesPerSec - mean) / stdDev else 0.0
        val isFa = ProxyConfig.isPersianLocale(context)

        currentAnomaly = when {
            activeConns >= 50 -> AnomalyState(
                true, 2,
                if (isFa) "هشدار ناهنجاری: تعداد اتصالات همزمان بالا ($activeConns)"
                else "Anomaly: High concurrent connections ($activeConns)"
            )
            bytesPerSec >= thresholdBytes -> AnomalyState(
                true, 2,
                if (isFa) "هشدار مصرف پهنای باند بالا: ${ProxyConfig.formatBytes(bytesPerSec)}/s"
                else "High Bandwidth Alert: ${ProxyConfig.formatBytes(bytesPerSec)}/s"
            )
            speedWindow.size >= 8 && zScore > 2.6 && bytesPerSec > 512 * 1024 -> AnomalyState(
                true, 1,
                if (isFa) "جهش ناگهانی ترافیک شناسایی شد: ${ProxyConfig.formatBytes(bytesPerSec)}/s"
                else "Traffic Spike Detected: ${ProxyConfig.formatBytes(bytesPerSec)}/s"
            )
            else -> AnomalyState(
                false, 0,
                if (isFa) "الگوی ترافیک: عادی ✓" else "Traffic pattern: Normal ✓"
            )
        }
        return currentAnomaly
    }

    fun runNetworkDoctor(context: Context): String {
        val vpnActive = ProxyConfig.isVpnActive(context)
        val directNet = ProxyConfig.getUnderlyingDirectNetwork(context)
        val ip = ProxyConfig.getLocalHotspotIp()
        val running = ProxyService.isRunning
        val isFa = ProxyConfig.isPersianLocale(context)

        val now = System.currentTimeMillis()
        val recent = recentEvents.filter { now - it.timestamp < 5 * 60 * 1000 }
        val count407 = recent.count { it.type == ErrorType.AUTH_407 }
        val count503 = recent.count { it.type == ErrorType.KILL_SWITCH_503 }
        val countTimeout = recent.count { it.type == ErrorType.TIMEOUT }
        val countDns = recent.count { it.type == ErrorType.DNS_ERROR }

        val findings = mutableListOf<String>()
        if (!running) findings.add(if (isFa) "• سرویس خاموش است؛ ابتدا دکمه اتصال را بزنید." else "• Service is offline; tap Connect first.")
        if (ip == null) findings.add(if (isFa) "• شبکه محلی (وای‌فای، کابل یا هات‌اسپات) یافت نشد." else "• No local Wi-Fi/Ethernet/Hotspot IP found.")
        if (!vpnActive) findings.add(if (isFa) "• هیچ تونل VPN فعالی روی دستگاه شناسایی نشد." else "• No active VPN tunnel detected on this device.")
        if (directNet == null) findings.add(if (isFa) "• سوکت غیر-VPN یافت نشد؛ برای سایت‌های داخلی حتماً لینک PAC را در ویندوز ست کنید." else "• No non-VPN underlying network found; use PAC URL on Windows for local/office sites.")
        if (ProxyConfig.isAuthEnabled(context) && ProxyConfig.getUsername(context).isBlank()) {
            findings.add(if (isFa) "• قفل رمز عبور روشن است اما نام کاربری خالی است (احراز هویت غیرفعال می‌ماند)." else "• Proxy Auth is enabled, but Username is blank (auth will be skipped).")
        }
        if (count503 > 0) findings.add(if (isFa) "• $count503 درخواست توسط Kill Switch متوقف شد." else "• $count503 requests blocked by Kill Switch (VPN dropped).")
        if (count407 > 0) findings.add(if (isFa) "• $count407 خطای نام کاربری/رمز (407) ثبت شد." else "• $count407 Proxy Auth (407) errors recorded.")
        if (countDns > 0 || countTimeout > 2) {
            findings.add(if (isFa) "• خطای DNS/تایم‌اوت ($countDns/$countTimeout): سرور VPN یا گزینه Allow LAN را در اپ VPN بررسی کنید." else "• DNS/Timeout errors ($countDns/$countTimeout): check your VPN server or Allow LAN setting.")
        }
        if (findings.isEmpty()) {
            val geo = GeoIpDetector.lastDetected
            val loc = if (geo != null) "${geo.flag} ${geo.country} (${geo.ip})" else "---"
            findings.add(
                if (isFa) "• همه لایه‌ها سالم هستند. خروجی فعلی: $loc | پورت HTTP: ${ProxyConfig.getPort(context)} | پورت SOCKS5: ${ProxyConfig.getSocksPort(context)}"
                else "• All layers healthy. Exit: $loc | HTTP: ${ProxyConfig.getPort(context)} | SOCKS5: ${ProxyConfig.getSocksPort(context)}"
            )
        }

        val offlineReport = findings.joinToString("\n")
        val apiKey = ProxyConfig.getGeminiApiKey(context)
        if (apiKey.isBlank()) return offlineReport

        val langInstr = if (isFa) "Persian" else "English"
        val prompt = "You are a concise Android proxy diagnostics assistant. Reply in $langInstr (max 3 short bullets). Diagnosis: $offlineReport"
        val cloudReply = callGemini(context, apiKey, prompt)
        return if (!cloudReply.isNullOrBlank()) "$cloudReply\n\n---\n$offlineReport" else offlineReport
    }

    fun parseAndApplyNaturalLanguageRule(context: Context, input: String): ParsedRuleResult {
        val text = input.trim()
        ProxyConfig.setLastNlRule(context, text)

        val apiKey = ProxyConfig.getGeminiApiKey(context)
        if (apiKey.isNotBlank()) {
            val cloudResult = parseRuleWithGemini(context, apiKey, text)
            if (cloudResult != null) return cloudResult
        }
        return parseRuleOffline(context, text)
    }

    private fun parseRuleOffline(context: Context, rawText: String): ParsedRuleResult {
        val text = normalizePersianDigits(rawText).lowercase(Locale.ROOT)
        val directSet = ProxyConfig.getDirectDomains(context)
        val proxySet = ProxyConfig.getProxyDomains(context)
        val addedDirect = mutableListOf<String>()
        val addedProxy = mutableListOf<String>()
        var autoStopHour: Int? = null

        val clauses = text.split("،", ",", "؛", ";", "\n")
        for (clause in clauses) {
            val isDirectIntent = clause.contains("مستقیم") || clause.contains("بدون پروکسی") ||
                clause.contains("بدون فیلترشکن") || clause.contains("دایرکت") ||
                clause.contains("direct") || clause.contains("bypass") || clause.contains("باز بش")
            val isProxyIntent = clause.contains("پروکسی") || clause.contains("فیلترشکن") ||
                clause.contains("تونل") || clause.contains("proxy") || clause.contains("vpn")

            if (clause.contains("بانک") || clause.contains("شاپرک") || clause.contains("bank")) {
                bankDomains.forEach { if (directSet.add(it)) addedDirect.add(it); proxySet.remove(it) }
            }
            if (clause.contains("ایرانی") || clause.contains("داخلی") || clause.contains("اتوماسیون") ||
                clause.contains("اداری") || clause.contains("سازمانی") || clause.contains("دولتی") ||
                clause.contains("office") || clause.contains("iran")
            ) {
                iranianAndOfficeDomains.forEach { if (directSet.add(it)) addedDirect.add(it); proxySet.remove(it) }
            }
            if (clause.contains("هوش مصنوعی") || clause.contains("chatgpt") ||
                clause.contains("gemini") || clause.contains("claude") || wordAiRegex.containsMatchIn(clause)
            ) {
                aiDomains.forEach { if (proxySet.add(it)) addedProxy.add(it); directSet.remove(it) }
            }
            if (clause.contains("یوتیوب") || clause.contains("youtube") ||
                clause.contains("اینستا") || clause.contains("instagram") ||
                clause.contains("تلگرام") || clause.contains("telegram")
            ) {
                socialVideoDomains.forEach { if (proxySet.add(it)) addedProxy.add(it); directSet.remove(it) }
            }

            val ipRegex = Regex("""\b(\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3})\b""")
            ipRegex.findAll(clause).forEach { m ->
                val ipVal = m.value
                if (isDirectIntent || !isProxyIntent) {
                    if (directSet.add(ipVal)) addedDirect.add(ipVal); proxySet.remove(ipVal)
                } else {
                    if (proxySet.add(ipVal)) addedProxy.add(ipVal); directSet.remove(ipVal)
                }
            }

            val domainRegex = Regex("""([a-z0-9-]+\.[a-z0-9.-]*[a-z]{2,})""")
            domainRegex.findAll(clause).forEach { match ->
                val dom = "." + match.value.removePrefix("www.")
                if (isDirectIntent && !isProxyIntent) {
                    if (directSet.add(dom)) addedDirect.add(dom); proxySet.remove(dom)
                } else if (isProxyIntent) {
                    if (proxySet.add(dom)) addedProxy.add(dom); directSet.remove(dom)
                } else if (dom.endsWith(".ir")) {
                    if (directSet.add(dom)) addedDirect.add(dom); proxySet.remove(dom)
                }
            }
        }

        if (text.contains("خاموش") || text.contains("توقف") || text.contains("stop")) {
            val hourRegex = Regex("""(?:ساعت|hour|at)\s*(\d{1,2})""")
            val match = hourRegex.find(text)
            if (match != null) {
                var hr = match.groupValues[1].toIntOrNull()
                if (hr != null) {
                    if (hr == 12 && (text.contains("شب") || text.contains("بامداد"))) hr = 0
                    else if (hr in 1..11 && text.contains("شب")) hr += 12
                    if (hr in 0..23) {
                        autoStopHour = hr
                        ProxyConfig.setAutoStopHour(context, hr)
                    }
                }
            }
        }

        ProxyConfig.saveDirectDomains(context, directSet)
        ProxyConfig.saveProxyDomains(context, proxySet)

        val isFa = ProxyConfig.isPersianLocale(context)
        val summary = if (isFa) {
            "اعمال شد ✓ (${directSet.size} مستقیم | ${proxySet.size} پروکسی)" +
                if (autoStopHour != null) " | خاموشی $autoStopHour:00" else ""
        } else {
            "Applied ✓ (${directSet.size} direct | ${proxySet.size} proxy)" +
                if (autoStopHour != null) " | auto-stop $autoStopHour:00" else ""
        }

        return ParsedRuleResult(addedDirect, addedProxy, autoStopHour, summary, false)
    }

    private fun parseRuleWithGemini(context: Context, apiKey: String, text: String): ParsedRuleResult? {
        val prompt = """
            Convert this proxy rule into strict JSON ONLY:
            {"direct_domains":[".ir"], "proxy_domains":[".youtube.com"], "auto_stop_hour": -1}
            User input: $text
        """.trimIndent()
        val raw = callGemini(context, apiKey, prompt) ?: return null
        return try {
            val start = raw.indexOf('{')
            val end = raw.lastIndexOf('}')
            if (start == -1 || end <= start) return null
            val json = JSONObject(raw.substring(start, end + 1))

            val directSet = ProxyConfig.getDirectDomains(context)
            val proxySet = ProxyConfig.getProxyDomains(context)
            val addedDirect = mutableListOf<String>()
            val addedProxy = mutableListOf<String>()

            val dArr = json.optJSONArray("direct_domains") ?: JSONArray()
            for (i in 0 until dArr.length()) {
                val clean = normalizeHostOrIp(dArr.optString(i)) ?: continue
                if (directSet.add(clean)) addedDirect.add(clean)
                proxySet.remove(clean)
            }
            val pArr = json.optJSONArray("proxy_domains") ?: JSONArray()
            for (i in 0 until pArr.length()) {
                val clean = normalizeHostOrIp(pArr.optString(i)) ?: continue
                if (proxySet.add(clean)) addedProxy.add(clean)
                directSet.remove(clean)
            }
            val stopHour = json.optInt("auto_stop_hour", -1)
            val appliedHour = if (stopHour in 0..23) {
                ProxyConfig.setAutoStopHour(context, stopHour)
                stopHour
            } else null

            ProxyConfig.saveDirectDomains(context, directSet)
            ProxyConfig.saveProxyDomains(context, proxySet)

            val isFa = ProxyConfig.isPersianLocale(context)
            val modelUsed = ProxyConfig.getGeminiModel(context)
            val summaryText = if (isFa) {
                "هوش مصنوعی Gemini ($modelUsed) ✓ (${directSet.size} مستقیم | ${proxySet.size} پروکسی)" +
                    if (appliedHour != null) " | خاموشی $appliedHour:00" else ""
            } else {
                "Gemini AI ($modelUsed) ✓ (${directSet.size} direct | ${proxySet.size} proxy)" +
                    if (appliedHour != null) " | auto-stop $appliedHour:00" else ""
            }

            ParsedRuleResult(addedDirect, addedProxy, appliedHour, summaryText, true)
        } catch (_: Exception) {
            null
        }
    }

    private fun invokeModelOnce(apiKey: String, model: String, prompt: String): Triple<Int, String?, String> {
        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 15000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            val body = JSONObject().put(
                "contents",
                JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", prompt))))
            )
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val errMsg = extractApiErrorMessage(conn)
                return Triple(code, null, errMsg)
            }
            val responseText = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val text = extractCandidateText(JSONObject(responseText))
            Triple(code, text, "")
        } catch (e: Exception) {
            Triple(-1, null, e.message ?: "")
        }
    }

    private fun callGemini(context: Context, apiKey: String, prompt: String): String? {
        val currentModel = ProxyConfig.getGeminiModel(context)
        val (code, text, errMsg) = invokeModelOnce(apiKey, currentModel, prompt)
        if (text != null) return text

        // Auto-recover if the saved model was deprecated/not found (404)
        if (code == 404) {
            val candidates = mutableListOf<String>()
            extractSuggestedModel(errMsg, currentModel)?.let { candidates.add(it) }
            val (discovered, _) = discoverAvailableModels(apiKey)
            discovered.forEach { if (it != currentModel && !candidates.contains(it)) candidates.add(it) }
            fallbackModels.forEach { if (it != currentModel && !candidates.contains(it)) candidates.add(it) }

            for (alt in candidates.take(4)) {
                val (_, retryText, _) = invokeModelOnce(apiKey, alt, prompt)
                if (retryText != null) {
                    ProxyConfig.setGeminiModel(context, alt)
                    return retryText
                }
            }
        }
        return null
    }

    private fun extractRootDomain(rawHost: String): String {
        val cleanRaw = rawHost.trim().removeSurrounding("[", "]")
        val clean = if (cleanRaw.count { it == ':' } == 1) {
            cleanRaw.substringBefore(":").lowercase(Locale.US).trim()
        } else {
            cleanRaw.lowercase(Locale.US).trim()
        }
        if (clean.isEmpty() || ipv4Regex.matches(clean) || clean.contains(":")) return clean
        val parts = clean.split(".")
        if (parts.size < 2) return clean
        val lastTwo = "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
        return if (parts.size >= 3 && lastTwo in multiPartCcTlds) {
            "${parts[parts.size - 3]}.$lastTwo"
        } else {
            lastTwo
        }
    }

    private fun normalizePersianDigits(input: String): String {
        val persian = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')
        val arabic = charArrayOf('٠', '١', '٢', '٣', '٤', '٥', '٦', '٧', '٨', '٩')
        var result = input
        for (i in 0..9) {
            result = result.replace(persian[i], ('0'.code + i).toChar())
            result = result.replace(arabic[i], ('0'.code + i).toChar())
        }
        return result
    }
}
