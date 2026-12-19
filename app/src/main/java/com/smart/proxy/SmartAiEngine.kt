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
        val level: Int, // 0=normal, 1=warning, 2=critical
        val message: String
    )

    data class ParsedRuleResult(
        val addedDirect: List<String>,
        val addedProxy: List<String>,
        val autoStopHour: Int?,
        val summary: String,
        val usedCloudAi: Boolean
    )

    private val domainStats = ConcurrentHashMap<String, DomainStat>()
    private val recentEvents = ConcurrentLinkedDeque<DiagnosticEvent>()
    private val speedWindow = ArrayDeque<Long>()

    @Volatile
    var currentAnomaly: AnomalyState = AnomalyState(false, 0, "الگوی ترافیک: عادی ✓")

    private val bankDomains = listOf(
        ".shaparak.ir", ".bmi.ir", ".bankmellat.ir", ".tejaratbank.ir",
        ".bsi.ir", ".bpi.ir", ".samanbank.ir", ".blu.bank", ".sep.ir"
    )
    private val aiDomains = listOf(
        ".openai.com", ".chatgpt.com", ".claude.ai", ".anthropic.com",
        ".gemini.google.com", ".perplexity.ai", ".copilot.microsoft.com"
    )
    private val socialVideoDomains = listOf(
        ".youtube.com", ".googlevideo.com", ".youtu.be", ".instagram.com",
        ".cdninstagram.com", ".t.me", ".telegram.org", ".x.com", ".twitter.com"
    )

    // 1. Auto-PAC / Self-Learning Routing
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
        if (success) {
            stat.success++
            stat.avgLatencyMs = if (stat.avgLatencyMs == 0L) latencyMs else (stat.avgLatencyMs + latencyMs) / 2
            if (host.endsWith(".ir") || host.endsWith(".local")) {
                val direct = ProxyConfig.getDirectDomains(context)
                if (direct.add(".$host")) {
                    ProxyConfig.saveDirectDomains(context, direct)
                }
            }
        } else {
            stat.failures++
            if (errorType != null) {
                recordEvent(errorType, host, errorDetail)
            }
            // If a non-local domain fails or times out, auto-learn it for proxy routing
            if (!host.endsWith(".ir") && stat.failures >= 2) {
                val proxy = ProxyConfig.getProxyDomains(context)
                if (proxy.add(".$host")) {
                    ProxyConfig.saveProxyDomains(context, proxy)
                }
            }
        }
    }

    fun recordEvent(type: ErrorType, host: String, detail: String) {
        recentEvents.addFirst(DiagnosticEvent(System.currentTimeMillis(), type, host, detail))
        while (recentEvents.size > 40) {
            recentEvents.removeLast()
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
                val clean = d.replace("\"", "")
                "dnsDomainIs(host, \"$clean\") || host == \"${clean.removePrefix(".")}\""
            }

        val proxyChecks = proxyDomains
            .filter { it.isNotBlank() }
            .joinToString(" ||\n        ") { d ->
                val clean = d.replace("\"", "")
                "dnsDomainIs(host, \"$clean\") || host == \"${clean.removePrefix(".")}\""
            }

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
                    shExpMatch(host, "127.*") ||
                    shExpMatch(host, "10.*") ||
                    shExpMatch(host, "192.168.*") ||
                    shExpMatch(host, "172.16.*")) {
                    return "DIRECT";
                }
                $proxyBlock
                $directBlock
                return "PROXY $ip:$port; DIRECT";
            }
        """.trimIndent()
    }

    // 2. On-Device Traffic Anomaly Detection
    @Synchronized
    fun updateTrafficSample(context: Context, bytesPerSec: Long, activeConns: Int): AnomalyState {
        val thresholdBytes = ProxyConfig.getAnomalyThresholdKb(context) * 1024L

        if (speedWindow.size >= 20) {
            speedWindow.removeFirst()
        }
        speedWindow.addLast(bytesPerSec)

        val mean = if (speedWindow.isNotEmpty()) speedWindow.average() else 0.0
        val variance = if (speedWindow.size > 3) {
            speedWindow.map { (it - mean) * (it - mean) }.average()
        } else 0.0
        val stdDev = sqrt(variance)
        val zScore = if (stdDev > 10240.0) (bytesPerSec - mean) / stdDev else 0.0

        currentAnomaly = when {
            activeConns >= 50 -> AnomalyState(
                true, 2,
                "هشدار ناهنجاری: تعداد اتصالات غیرعادی ($activeConns اتصال هم‌زمان)"
            )
            bytesPerSec >= thresholdBytes -> AnomalyState(
                true, 2,
                "هشدار مصرف بالا: سرعت ${ProxyConfig.formatBytes(bytesPerSec)}/s (احتمال آپدیت پس‌زمینه یا دانلود سنگین)"
            )
            speedWindow.size >= 8 && zScore > 2.6 && bytesPerSec > 512 * 1024 -> AnomalyState(
                true, 1,
                "جهش ناگهانی ترافیک تشخیص داده شد (${ProxyConfig.formatBytes(bytesPerSec)}/s)"
            )
            else -> AnomalyState(false, 0, "الگوی ترافیک: عادی ✓")
        }
        return currentAnomaly
    }

    // 3. AI Network Doctor (Offline Heuristic + Optional Gemini Cloud Enhancement)
    fun runNetworkDoctor(context: Context): String {
        val vpnActive = ProxyConfig.isVpnActive(context)
        val ip = ProxyConfig.getLocalHotspotIp()
        val running = ProxyService.isRunning
        val killSwitch = ProxyConfig.isKillSwitchEnabled(context)
        val auth = ProxyConfig.isAuthEnabled(context)

        val now = System.currentTimeMillis()
        val recent = recentEvents.filter { now - it.timestamp < 5 * 60 * 1000 }
        val count407 = recent.count { it.type == ErrorType.AUTH_407 }
        val count503 = recent.count { it.type == ErrorType.KILL_SWITCH_503 }
        val countTimeout = recent.count { it.type == ErrorType.TIMEOUT }
        val countDns = recent.count { it.type == ErrorType.DNS_ERROR }

        val findings = mutableListOf<String>()

        if (!running) {
            findings.add("• سرویس Smart Proxy خاموش است؛ ابتدا دکمه «شروع اشتراک‌گذاری» را بزنید.")
        }
        if (ip == null) {
            findings.add("• هات‌اسپات گوشی خاموش یا بدون IP محلی است؛ Mobile Hotspot را روشن کنید.")
        }
        if (!vpnActive) {
            findings.add("• اتصال VPN (Windscribe) شناسایی نشد؛ اگر Kill Switch روشن باشد ترافیک دستگاه دوم مسدود می‌شود.")
        }
        if (count503 > 0) {
            findings.add("• $count503 درخواست توسط Kill Switch متوقف شد چون VPN در لحظه درخواست قطع بود.")
        }
        if (count407 > 0) {
            findings.add("• $count407 خطای احراز هویت (407) ثبت شد؛ نام کاربری یا رمز عبور پروکسی در دستگاه دوم اشتباه است.")
        }
        if (countDns > 0) {
            findings.add("• $countDns خطای DNS ثبت شد؛ اتصال اینترنت سیم‌کارت یا سرور Windscribe را تغییر دهید.")
        }
        if (countTimeout > 2) {
            findings.add("• $countTimeout خطای تایم‌اوت ثبت شد؛ سرور Windscribe کند است یا Allow LAN traffic را در Windscribe بررسی کنید.")
        }

        if (findings.isEmpty()) {
            findings.add("• همه لایه‌ها سالم هستند (VPN متصل، IP محلی $ip، خطای بحرانی ثبت نشده).")
            if (ProxyService.totalBytes.get() == 0L && running) {
                findings.add("• نکته: هنوز ترافیکی از دستگاه دوم دریافت نشده؛ مطمئن شوید روی دستگاه دوم IP و پورت ${ProxyConfig.getPort(context)} یا لینک PAC ست شده و Allow LAN در Windscribe روشن است.")
            }
        }

        val offlineReport = findings.joinToString("\n")
        val apiKey = ProxyConfig.getGeminiApiKey(context)
        if (apiKey.isBlank()) {
            return offlineReport
        }

        val prompt = """
            You are an Android network diagnostics assistant. Reply concisely in Persian (max 4 short bullet points).
            State: serviceRunning=$running, vpnActive=$vpnActive, hotspotIp=$ip, killSwitch=$killSwitch, authEnabled=$auth,
            totalBytes=${ProxyService.totalBytes.get()}, activeConns=${ProxyService.activeConnections.get()},
            recentErrors(407=$count407, 503=$count503, timeout=$countTimeout, dns=$countDns).
            Offline diagnosis: $offlineReport
            Give the clearest root cause and next fix step.
        """.trimIndent()

        val cloudReply = callGemini(apiKey, prompt)
        return if (!cloudReply.isNullOrBlank()) {
            "$cloudReply\n\n--- بررسی محلی ---\n$offlineReport"
        } else {
            offlineReport
        }
    }

    // 4. Natural Language Rules Parser (Offline NLP + Optional Gemini)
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

        // Split clauses by Persian/English punctuation or conjunctions
        val clauses = text.split("،", ",", "؛", ";", "\n", " و ")

        for (clause in clauses) {
            val isDirectIntent = clause.contains("مستقیم") || clause.contains("بدون پروکسی") ||
                clause.contains("دایرکت") || clause.contains("direct") || clause.contains("bypass")
            val isProxyIntent = clause.contains("پروکسی") || clause.contains("فیلترشکن") ||
                clause.contains("تونل") || clause.contains("proxy") || clause.contains("vpn")

            if (clause.contains("بانک") || clause.contains("شاپرک") || clause.contains("bank")) {
                bankDomains.forEach { if (directSet.add(it)) addedDirect.add(it) }
            }
            if (clause.contains("ایرانی") || clause.contains(".ir") || clause.contains("داخلی")) {
                if (directSet.add(".ir")) addedDirect.add(".ir")
            }
            if (clause.contains("هوش مصنوعی") || clause.contains("چت جی") || clause.contains("chatgpt") ||
                clause.contains("gemini") || clause.contains("ai")
            ) {
                aiDomains.forEach { if (proxySet.add(it)) addedProxy.add(it) }
            }
            if (clause.contains("یوتیوب") || clause.contains("youtube") ||
                clause.contains("اینستا") || clause.contains("تلگرام")
            ) {
                socialVideoDomains.forEach { if (proxySet.add(it)) addedProxy.add(it) }
            }

            // Extract explicit domains like example.com or digikala.com
            val domainRegex = Regex("""([a-z0-9-]+\.[a-z]{2,})""")
            domainRegex.findAll(clause).forEach { match ->
                val dom = "." + match.value.removePrefix("www.")
                if (isDirectIntent && !isProxyIntent) {
                    if (directSet.add(dom)) addedDirect.add(dom)
                } else if (isProxyIntent) {
                    if (proxySet.add(dom)) addedProxy.add(dom)
                }
            }
        }

        // Parse auto-stop time e.g. "ساعت 23 خاموش" or "ساعت 12 شب"
        if (text.contains("خاموش") || text.contains("توقف") || text.contains("بسته") || text.contains("stop")) {
            val hourRegex = Regex("""(?:ساعت|hour|at)\s*(\d{1,2})""")
            val match = hourRegex.find(text)
            if (match != null) {
                var hr = match.groupValues[1].toIntOrNull()
                if (hr != null) {
                    if (hr == 12 && (text.contains("شب") || text.contains("بامداد"))) {
                        hr = 0
                    } else if (hr in 1..11 && text.contains("شب")) {
                        hr += 12
                    }
                    if (hr in 0..23) {
                        autoStopHour = hr
                        ProxyConfig.setAutoStopHour(context, hr)
                    }
                }
            }
        }

        ProxyConfig.saveDirectDomains(context, directSet)
        ProxyConfig.saveProxyDomains(context, proxySet)

        val summaryParts = mutableListOf<String>()
        if (addedDirect.isNotEmpty()) summaryParts.add("${addedDirect.size} دامنه مستقیم اضافه شد")
        if (addedProxy.isNotEmpty()) summaryParts.add("${addedProxy.size} دامنه پروکسی اضافه شد")
        if (autoStopHour != null) summaryParts.add("خاموشی خودکار روی ساعت $autoStopHour:00 تنظیم شد")
        if (summaryParts.isEmpty()) summaryParts.add("قوانین به‌روزرسانی شد (کل: ${directSet.size} مستقیم، ${proxySet.size} پروکسی)")

        return ParsedRuleResult(
            addedDirect = addedDirect,
            addedProxy = addedProxy,
            autoStopHour = autoStopHour,
            summary = summaryParts.joinToString(" | "),
            usedCloudAi = false
        )
    }

    private fun parseRuleWithGemini(context: Context, apiKey: String, text: String): ParsedRuleResult? {
        val prompt = """
            Convert this user proxy rule into strict JSON ONLY (no markdown, no explanation):
            {"direct_domains":[".ir"], "proxy_domains":[".youtube.com"], "auto_stop_hour": -1}
            Rules: use leading dot for domains; auto_stop_hour is 0-23 or -1 if not mentioned.
            User input: $text
        """.trimIndent()

        val raw = callGemini(apiKey, prompt) ?: return null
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
                val d = dArr.optString(i).trim()
                if (d.isNotEmpty() && directSet.add(if (d.startsWith(".")) d else ".$d")) {
                    addedDirect.add(d)
                }
            }

            val pArr = json.optJSONArray("proxy_domains") ?: JSONArray()
            for (i in 0 until pArr.length()) {
                val p = pArr.optString(i).trim()
                if (p.isNotEmpty() && proxySet.add(if (p.startsWith(".")) p else ".$p")) {
                    addedProxy.add(p)
                }
            }

            val stopHour = json.optInt("auto_stop_hour", -1)
            val appliedHour = if (stopHour in 0..23) {
                ProxyConfig.setAutoStopHour(context, stopHour)
                stopHour
            } else null

            ProxyConfig.saveDirectDomains(context, directSet)
            ProxyConfig.saveProxyDomains(context, proxySet)

            ParsedRuleResult(
                addedDirect = addedDirect,
                addedProxy = addedProxy,
                autoStopHour = appliedHour,
                summary = "اعمال با Gemini AI: ${addedDirect.size} مستقیم، ${addedProxy.size} پروکسی" +
                    (if (appliedHour != null) " | خاموشی ساعت $appliedHour:00" else ""),
                usedCloudAi = true
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun callGemini(apiKey: String, prompt: String): String? {
        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 15000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }

            val body = JSONObject().put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", prompt))
                    )
                )
            )

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
            if (conn.responseCode !in 200..299) return null

            val responseText = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val json = JSONObject(responseText)
            json.getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
                .trim()
        } catch (_: Exception) {
            null
        }
    }

    private fun extractRootDomain(host: String): String {
        val clean = host.substringBefore(":").lowercase(Locale.US).trim()
        val parts = clean.split(".")
        return if (parts.size >= 2) "${parts[parts.size - 2]}.${parts[parts.size - 1]}" else clean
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
