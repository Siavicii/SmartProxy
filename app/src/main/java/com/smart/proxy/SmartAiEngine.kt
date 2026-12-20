package com.smart.proxy

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ln
import kotlin.math.sqrt

object SmartAiEngine {

    enum class ErrorType {
        TIMEOUT, DNS_ERROR, CONNECT_FAIL, AUTH_407, KILL_SWITCH_503, AI_HEALED, THREAT_BLOCKED, DATA_SAVED
    }

    enum class DataSaverDecision {
        ALLOW, THROTTLE_BULK, BLOCK_TELEMETRY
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

    // Live v2.0 AI Telemetry Counters
    val autoHealedCount = AtomicInteger(0)
    val sniExtractedCount = AtomicInteger(0)
    val dataSavedHits = AtomicInteger(0)
    val threatsBlockedCount = AtomicInteger(0)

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

    private val unknownDomainsQueue: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    private val classifiedCache: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    private val learnedBulkDomains: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    private val learnedTelemetryDomains: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    private val autoClassifyRunning = AtomicBoolean(false)
    @Volatile
    private var lastAutoClassifyMs = 0L
    private val aiBgExecutor = Executors.newSingleThreadExecutor()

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
    private val sanctionedDevDomains = listOf(
        ".docker.com", ".docker.io", ".jetbrains.com", ".googleapis.com", ".pkg.dev",
        ".appspot.com", ".firebase.google.com", ".huggingface.co", ".gitlab.com", ".npmjs.org"
    )

    // AI Hotspot Data Saver signatures: Background Bulk OS/Store Updates vs Pure Telemetry/Ads
    private val bulkUpdateSuffixes = listOf(
        ".windowsupdate.com", ".delivery.mp.microsoft.com", ".update.microsoft.com",
        "download.windowsupdate.com", ".appldnld.apple.com", "mesu.apple.com",
        "updates-http.cdn-apple.com", ".steamcontent.com", "steampipe.akamaized.net",
        "ota.googlezip.net", "epicgames-download1.akamaized.net"
    )
    private val telemetryAndAdSuffixes = listOf(
        "vortex.data.microsoft.com", "watson.telemetry.microsoft.com",
        "settings-win.data.microsoft.com", "oca.telemetry.microsoft.com",
        "telemetry.mozilla.org", ".doubleclick.net", ".googlesyndication.com",
        ".googleadservices.com", ".app-measurement.com", "app.adjust.com"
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

    private fun modelRank(name: String): Double {
        val n = name.lowercase(Locale.US)
        val verMatch = Regex("""gemini-(\d+)(?:\.(\d+))?""").find(n)
        val major = verMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val minor = verMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
        var score = major * 100.0 + minor * 10.0

        if (n.contains("flash-lite")) score += 6.0
        else if (n.contains("flash")) score += 5.0
        else if (n.contains("pro")) score += 2.0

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

    // ==================== 1. SMART ROUTING & FAILOVER ====================

    private fun cleanHostOnly(rawHost: String): String {
        val cleanRaw = rawHost.trim().removeSurrounding("[", "]")
        return if (cleanRaw.count { it == ':' } == 1) {
            cleanRaw.substringBefore(":").lowercase(Locale.US).trim()
        } else {
            cleanRaw.lowercase(Locale.US).trim()
        }
    }

    private fun matchesDomainRule(host: String, rule: String): Boolean {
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

    fun shouldBypassVpn(context: Context, rawHost: String): Boolean {
        val host = cleanHostOnly(rawHost)
        if (host.isEmpty()) return false
        if (host == "localhost" || host == "::1") return true
        if (!host.contains(".") && !host.contains(":")) return true
        if (isPrivateIp(host)) return true

        // Explicit Proxy-Only rules take precedence over broader Direct rules
        val proxyRules = ProxyConfig.getProxyDomains(context)
        for (pRule in proxyRules) {
            if (matchesDomainRule(host, pRule)) return false
        }

        val directRules = ProxyConfig.getDirectDomains(context)
        for (dRule in directRules) {
            if (matchesDomainRule(host, dRule)) return true
        }

        // Queue unknown domain for Zero-Config AI Classifier (privacy-first: root domain only)
        observeUnknownDomain(context, host)
        return false
    }

    fun promoteToProxyRoute(context: Context, rawHost: String, reason: String) {
        val root = extractRootDomain(rawHost)
        if (root.isBlank() || root.endsWith(".ir") || isPrivateIp(root)) return
        val normalized = normalizeHostOrIp(root) ?: return
        val proxy = ProxyConfig.getProxyDomains(context)
        val direct = ProxyConfig.getDirectDomains(context)
        var changed = false
        if (proxy.add(normalized)) {
            ProxyConfig.saveProxyDomains(context, proxy)
            changed = true
        }
        if (direct.remove(normalized)) {
            ProxyConfig.saveDirectDomains(context, direct)
            changed = true
        }
        autoHealedCount.incrementAndGet()
        if (changed) {
            recordEvent(ErrorType.AI_HEALED, root, "Auto-routed via VPN ($reason)")
        }
    }

    fun promoteToDirectRoute(context: Context, rawHost: String, reason: String) {
        val root = extractRootDomain(rawHost)
        if (root.isBlank()) return
        val normalized = normalizeHostOrIp(root) ?: return
        val direct = ProxyConfig.getDirectDomains(context)
        val proxy = ProxyConfig.getProxyDomains(context)
        if (direct.add(normalized)) {
            ProxyConfig.saveDirectDomains(context, direct)
        }
        if (proxy.remove(normalized)) {
            ProxyConfig.saveProxyDomains(context, proxy)
        }
        autoHealedCount.incrementAndGet()
        recordEvent(ErrorType.AI_HEALED, root, "Auto-routed Direct ($reason)")
    }

    // ==================== 2. AI HOTSPOT DATA SAVER ====================

    fun evaluateDataSaver(context: Context, rawHost: String): DataSaverDecision {
        if (!ProxyConfig.isDataSaverEnabled(context)) return DataSaverDecision.ALLOW
        val host = cleanHostOnly(rawHost)
        if (host.isEmpty()) return DataSaverDecision.ALLOW

        if (telemetryAndAdSuffixes.any { matchesDomainRule(host, it) } ||
            learnedTelemetryDomains.any { matchesDomainRule(host, it) }
        ) {
            dataSavedHits.incrementAndGet()
            recordEvent(ErrorType.DATA_SAVED, host, "Blocked background telemetry/tracker")
            return DataSaverDecision.BLOCK_TELEMETRY
        }

        if (bulkUpdateSuffixes.any { matchesDomainRule(host, it) } ||
            learnedBulkDomains.any { matchesDomainRule(host, it) }
        ) {
            dataSavedHits.incrementAndGet()
            return DataSaverDecision.THROTTLE_BULK
        }

        return DataSaverDecision.ALLOW
    }

    // ==================== 3. PER-DEVICE AI THREAT & DGA MALWARE GUARD ====================

    /**
     * Evaluates whether a target host is explicitly blocked or exhibits DGA (Domain Generation Algorithm)
     * malware beacon signatures, and triggers auto-quarantine if a device exceeds threat thresholds.
     */
    fun shouldBlockThreat(context: Context, rawHost: String, clientIp: String): Boolean {
        val host = cleanHostOnly(rawHost)
        if (host.isEmpty()) return false

        // 1. User / AI explicitly blocked domains
        val blockedRules = ProxyConfig.getBlockedDomains(context)
        if (blockedRules.any { matchesDomainRule(host, it) }) {
            threatsBlockedCount.incrementAndGet()
            return true
        }

        if (!ProxyConfig.isThreatGuardEnabled(context)) return false

        // 2. DGA Malware Domain Entropy & Structure Detection
        if (!ipv4Regex.matches(host) && !host.contains(":") && isLikelyDgaDomain(host)) {
            threatsBlockedCount.incrementAndGet()
            val hits = ConnectedDevicesTracker.recordSuspiciousHit(clientIp)
            recordEvent(ErrorType.THREAT_BLOCKED, host, "AI DGA malware signature from $clientIp")
            if (hits >= 5) {
                val isFa = ProxyConfig.isPersianLocale(context)
                val reason = if (isFa) "قرنطینه خودکار AI: ترافیک مشکوک بدافزاری (DGA)" else "AI Auto-Quarantine: DGA malware activity"
                ConnectedDevicesTracker.quarantineDevice(clientIp, reason)
            }
            return true
        }
        return false
    }

    fun onClientConnectionFailure(context: Context, clientIp: String, targetHost: String) {
        if (!ProxyConfig.isThreatGuardEnabled(context)) return
        val burstFails = ConnectedDevicesTracker.recordConnectionFailure(clientIp)
        if (burstFails >= 40) {
            val isFa = ProxyConfig.isPersianLocale(context)
            val reason = if (isFa) "قرنطینه خودکار AI: اسکن شدید پورت/شبکه ($burstFails خطا)" else "AI Auto-Quarantine: Rapid host/port scan ($burstFails fails)"
            ConnectedDevicesTracker.quarantineDevice(clientIp, reason)
            threatsBlockedCount.incrementAndGet()
            recordEvent(ErrorType.THREAT_BLOCKED, targetHost.ifEmpty { clientIp }, reason)
        }
    }

    private fun isLikelyDgaDomain(host: String): Boolean {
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

    private fun shannonEntropy(s: String): Double {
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

    // ==================== 4. ZERO-CONFIG AI DOMAIN CLASSIFIER ====================

    private fun observeUnknownDomain(context: Context, host: String) {
        if (ipv4Regex.matches(host) || host.contains(":") || host.endsWith(".ir")) return
        val root = extractRootDomain(host)
        if (root.length < 4 || !root.contains(".") || classifiedCache.contains(root)) return
        if (unknownDomainsQueue.size < 60) {
            unknownDomainsQueue.add(root)
        }
        val now = System.currentTimeMillis()
        if (unknownDomainsQueue.size >= 8 &&
            now - lastAutoClassifyMs > 180_000L &&
            ProxyConfig.getGeminiApiKey(context).isNotBlank() &&
            autoClassifyRunning.compareAndSet(false, true)
        ) {
            val appCtx = context.applicationContext
            aiBgExecutor.execute {
                try {
                    lastAutoClassifyMs = System.currentTimeMillis()
                    classifyUnknownDomains(appCtx)
                } finally {
                    autoClassifyRunning.set(false)
                }
            }
        }
    }

    fun getUnknownDomainCount(): Int = unknownDomainsQueue.size

    fun classifyUnknownDomains(context: Context): String {
        val isFa = ProxyConfig.isPersianLocale(context)
        val batch = unknownDomainsQueue.take(20)
        if (batch.isEmpty()) {
            return if (isFa) {
                "دامنه ناشناس جدیدی در صف نیست؛ ابتدا چند سایت باز کنید."
            } else {
                "No unknown domains queued yet; browse a few sites first."
            }
        }

        var directAdded = 0
        var proxyAdded = 0
        var saverAdded = 0
        var usedCloud = false

        val apiKey = ProxyConfig.getGeminiApiKey(context)
        val directSet = ProxyConfig.getDirectDomains(context)
        val proxySet = ProxyConfig.getProxyDomains(context)

        if (apiKey.isNotBlank()) {
            val prompt = """
                Classify each root domain for an user in Iran into strict JSON ONLY:
                {"items":[{"domain":"example.com","cat":"GENERAL"}]}
                Allowed "cat" values:
                - "IRAN_DOMESTIC" (Iranian service, bank, gov, local company)
                - "SANCTIONED_OR_FILTERED" (Filtered social/video/news OR sanctioned developer/AI/cloud service in Iran)
                - "OS_UPDATE_BULK" (Heavy OS/game patch download CDN)
                - "AD_TELEMETRY" (Advertising or OS telemetry tracker)
                - "GENERAL"
                Domains: ${batch.joinToString(", ")}
            """.trimIndent()

            val raw = callGemini(context, apiKey, prompt, forceJson = true)
            if (!raw.isNullOrBlank()) {
                try {
                    val start = raw.indexOf('{')
                    val end = raw.lastIndexOf('}')
                    if (start != -1 && end > start) {
                        val arr = JSONObject(raw.substring(start, end + 1)).optJSONArray("items") ?: JSONArray()
                        usedCloud = true
                        for (i in 0 until arr.length()) {
                            val obj = arr.optJSONObject(i) ?: continue
                            val dom = normalizeHostOrIp(obj.optString("domain")) ?: continue
                            val cat = obj.optString("cat", "GENERAL").uppercase(Locale.US)
                            when (cat) {
                                "IRAN_DOMESTIC", "BANKING" -> {
                                    if (directSet.add(dom)) directAdded++
                                    proxySet.remove(dom)
                                }
                                "SANCTIONED_OR_FILTERED" -> {
                                    if (proxySet.add(dom)) proxyAdded++
                                    directSet.remove(dom)
                                }
                                "OS_UPDATE_BULK" -> {
                                    if (learnedBulkDomains.add(dom)) saverAdded++
                                }
                                "AD_TELEMETRY" -> {
                                    if (learnedTelemetryDomains.add(dom)) saverAdded++
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }

        if (!usedCloud) {
            // Smart offline heuristic classifier fallback
            for (d in batch) {
                val norm = normalizeHostOrIp(d) ?: continue
                when {
                    d.endsWith(".ir") || d.contains("shaparak") || d.contains("bank") ||
                        d.contains("snapp") || d.contains("digikala") || d.contains("divar") -> {
                        if (directSet.add(norm)) directAdded++
                        proxySet.remove(norm)
                    }
                    sanctionedDevDomains.any { matchesDomainRule(d, it) } ||
                        aiDomains.any { matchesDomainRule(d, it) } ||
                        socialVideoDomains.any { matchesDomainRule(d, it) } ||
                        d.contains("openai") || d.contains("claude") || d.contains("youtube") ||
                        d.contains("telegram") || d.contains("docker") || d.contains("jetbrains") -> {
                        if (proxySet.add(norm)) proxyAdded++
                        directSet.remove(norm)
                    }
                    d.contains("update") || d.contains("steam") || d.contains("cdn-apple") -> {
                        if (learnedBulkDomains.add(norm)) saverAdded++
                    }
                    d.contains("telemetry") || d.contains("adservice") || d.contains("doubleclick") -> {
                        if (learnedTelemetryDomains.add(norm)) saverAdded++
                    }
                }
            }
        }

        batch.forEach {
            unknownDomainsQueue.remove(it)
            classifiedCache.add(it)
        }
        ProxyConfig.saveDirectDomains(context, directSet)
        ProxyConfig.saveProxyDomains(context, proxySet)

        return if (isFa) {
            val engine = if (usedCloud) "Gemini AI" else "موتور آفلاین"
            "دسته‌بندی خودکار ($engine) ✓ بررسی‌شده: ${batch.size} | +$directAdded مستقیم | +$proxyAdded پروکسی | +$saverAdded صرفه‌جویی"
        } else {
            val engine = if (usedCloud) "Gemini AI" else "Offline Engine"
            "Auto-Classified ($engine) ✓ Scanned: ${batch.size} | +$directAdded direct | +$proxyAdded proxy | +$saverAdded data-saver"
        }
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
        while (recentEvents.size > 50) {
            recentEvents.pollLast() ?: break
        }
    }

    fun clearLearning(context: Context) {
        domainStats.clear()
        recentEvents.clear()
        unknownDomainsQueue.clear()
        classifiedCache.clear()
        learnedBulkDomains.clear()
        learnedTelemetryDomains.clear()
        ConnectedDevicesTracker.clearDeviceSpeedLimits()
        ProxyConfig.resetSmartRules(context)
    }

    fun generatePacScript(context: Context, ip: String, port: Int): String {
        val directDomains = ProxyConfig.getDirectDomains(context)
        val proxyDomains = ProxyConfig.getProxyDomains(context)
        val blockedDomains = ProxyConfig.getBlockedDomains(context)

        val blockedChecks = blockedDomains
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
    fun updateTrafficSample(context: Context, bytesPerSec: Long, activeConns: Int): AnomalyState {
        val thresholdBytes = ProxyConfig.getAnomalyThresholdKb(context) * 1024L
        if (speedWindow.size >= 20) speedWindow.removeFirst()
        speedWindow.addLast(bytesPerSec)

        val mean = if (speedWindow.isNotEmpty()) speedWindow.average() else 0.0
        val variance = if (speedWindow.size > 3) speedWindow.map { (it - mean) * (it - mean) }.average() else 0.0
        val stdDev = sqrt(variance)
        val zScore = if (stdDev > 10240.0) (bytesPerSec - mean) / stdDev else 0.0
        val isFa = ProxyConfig.isPersianLocale(context)

        // Inspect per-device concurrent connection anomalies
        val devices = ConnectedDevicesTracker.getDevicesSnapshot()
        val quarantinedDev = devices.firstOrNull { it.quarantineReason.isNotEmpty() && ConnectedDevicesTracker.isBlocked(it.ip) }
        val floodingDev = devices.firstOrNull { !ConnectedDevicesTracker.isBlocked(it.ip) && it.activeConns.get() >= 75 }

        if (floodingDev != null && ProxyConfig.isThreatGuardEnabled(context)) {
            val reason = if (isFa) {
                "قرنطینه خودکار AI: سیل اتصالات همزمان (${floodingDev.activeConns.get()})"
            } else {
                "AI Auto-Quarantine: Connection flood (${floodingDev.activeConns.get()} conns)"
            }
            ConnectedDevicesTracker.quarantineDevice(floodingDev.ip, reason)
            threatsBlockedCount.incrementAndGet()
            recordEvent(ErrorType.THREAT_BLOCKED, floodingDev.ip, reason)
        }

        currentAnomaly = when {
            quarantinedDev != null -> AnomalyState(
                true, 2,
                "🛡️ ${quarantinedDev.ip}: ${quarantinedDev.quarantineReason}"
            )
            activeConns >= 50 -> AnomalyState(
                true, 2,
                if (isFa) "هشدار ناهنجاری: اتصالات همزمان بالا ($activeConns)"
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
            else -> {
                val statsTail = buildString {
                    if (autoHealedCount.get() > 0) append(" • AI-Heal:${autoHealedCount.get()}")
                    if (sniExtractedCount.get() > 0) append(" • SNI:${sniExtractedCount.get()}")
                    if (dataSavedHits.get() > 0) append(" • Saved:${dataSavedHits.get()}")
                }
                AnomalyState(
                    false, 0,
                    (if (isFa) "الگوی ترافیک: عادی ✓" else "Traffic pattern: Normal ✓") + statsTail
                )
            }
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
        val countHealed = autoHealedCount.get()
        val countSni = sniExtractedCount.get()
        val countSaved = dataSavedHits.get()
        val countThreats = threatsBlockedCount.get()

        val findings = mutableListOf<String>()
        if (!running) findings.add(if (isFa) "• سرویس خاموش است؛ ابتدا دکمه اتصال را بزنید." else "• Service is offline; tap Connect first.")
        if (ip == null) findings.add(if (isFa) "• شبکه محلی (وای‌فای، کابل یا هات‌اسپات) یافت نشد." else "• No local Wi-Fi/Ethernet/Hotspot IP found.")
        if (!vpnActive) findings.add(if (isFa) "• هیچ تونل VPN فعالی روی دستگاه شناسایی نشد." else "• No active VPN tunnel detected on this device.")
        if (directNet == null) findings.add(if (isFa) "• سوکت غیر-VPN یافت نشد؛ برای سایت‌های داخلی لینک PAC یا پروفایل iOS/ویندوز را نصب کنید." else "• No non-VPN underlying network found; use PAC / Windows / iOS setup profile.")
        if (ProxyConfig.isAuthEnabled(context) && ProxyConfig.getUsername(context).isBlank()) {
            findings.add(if (isFa) "• قفل رمز عبور روشن است اما نام کاربری خالی است." else "• Proxy Auth is enabled, but Username is blank.")
        }
        if (count503 > 0) findings.add(if (isFa) "• $count503 درخواست توسط Kill Switch متوقف شد." else "• $count503 requests blocked by Kill Switch (VPN dropped).")
        if (count407 > 0) findings.add(if (isFa) "• $count407 خطای نام کاربری/رمز (407) ثبت شد." else "• $count407 Proxy Auth (407) errors recorded.")
        if (countDns > 0 || countTimeout > 2) {
            findings.add(if (isFa) "• خطای DNS/تایم‌اوت ($countDns/$countTimeout): سرور VPN یا گزینه Allow LAN را بررسی کنید." else "• DNS/Timeout errors ($countDns/$countTimeout): check your VPN server or Allow LAN.")
        }
        val quarantined = ConnectedDevicesTracker.getDevicesSnapshot().filter { it.quarantineReason.isNotEmpty() && ConnectedDevicesTracker.isBlocked(it.ip) }
        for (q in quarantined) {
            findings.add("• 🛡️ ${q.ip}: ${q.quarantineReason}")
        }

        if (findings.isEmpty()) {
            val geo = GeoIpDetector.lastDetected
            val loc = if (geo != null) "${geo.flag} ${geo.country} (${geo.ip})" else "---"
            findings.add(
                if (isFa) "• همه لایه‌ها سالم هستند. خروجی: $loc | HTTP:${ProxyConfig.getPort(context)} | SOCKS5:${ProxyConfig.getSocksPort(context)}"
                else "• All layers healthy. Exit: $loc | HTTP:${ProxyConfig.getPort(context)} | SOCKS5:${ProxyConfig.getSocksPort(context)}"
            )
        }
        findings.add(
            if (isFa) "• آمار هوشمند v2.0: تشخیص دامنه SNI: $countSni | ترمیم خودکار مسیر: $countHealed | صرفه‌جویی دیتا: $countSaved | تهدید مهارشده: $countThreats"
            else "• Smart v2.0 Telemetry: TLS SNI: $countSni | Auto-Healed: $countHealed | Data-Saver Hits: $countSaved | Threats Blocked: $countThreats"
        )

        val offlineReport = findings.joinToString("\n")
        val apiKey = ProxyConfig.getGeminiApiKey(context)
        if (apiKey.isBlank()) return offlineReport

        val langInstr = if (isFa) "Persian" else "English"
        val prompt = "You are a concise Android proxy & network security diagnostics assistant. Reply in $langInstr (max 3 short actionable bullets). Diagnosis: $offlineReport"
        val cloudReply = callGemini(context, apiKey, prompt, forceJson = false)
        return if (!cloudReply.isNullOrBlank()) "$cloudReply\n\n---\n$offlineReport" else offlineReport
    }

    // ==================== 6. FULL AI COMMAND ACTIONS (JSON SCHEMA + OFFLINE NLP) ====================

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
        val blockedSet = ProxyConfig.getBlockedDomains(context)
        val addedDirect = mutableListOf<String>()
        val addedProxy = mutableListOf<String>()
        val extraActions = mutableListOf<String>()
        var autoStopHour: Int? = null
        val isFa = ProxyConfig.isPersianLocale(context)

        val clauses = text.split("،", ",", "؛", ";", "\n")
        for (clause in clauses) {
            val isBlockIntent = clause.contains("مسدود") || clause.contains("ببند") ||
                clause.contains("بلاک") || clause.contains("block")
            val isDirectIntent = clause.contains("مستقیم") || clause.contains("بدون پروکسی") ||
                clause.contains("بدون فیلترشکن") || clause.contains("دایرکت") ||
                clause.contains("direct") || clause.contains("bypass") || clause.contains("باز بش")
            val isProxyIntent = clause.contains("پروکسی") || clause.contains("فیلترشکن") ||
                clause.contains("تونل") || clause.contains("proxy") || clause.contains("vpn")

            // Per-device or Global speed limit command (e.g. "سرعت 192.168.43.10 محدود به 500" or "limit 192.168.1.5 to 300 kb")
            if (clause.contains("سرعت") || clause.contains("محدود") || clause.contains("speed") || clause.contains("limit")) {
                val ipMatch = Regex("""\b(\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3})\b""").find(clause)
                val withoutIp = if (ipMatch != null) clause.replace(ipMatch.value, " ") else clause
                val numMatch = Regex("""\b(\d{1,6})\b""").find(withoutIp)
                val kbVal = numMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
                if (kbVal != null) {
                    val multiplier = if (clause.contains("مگ") || clause.contains("mb")) 1024 else 1
                    val finalKb = kbVal * multiplier
                    if (ipMatch != null) {
                        ConnectedDevicesTracker.setDeviceSpeedLimitKb(ipMatch.value, finalKb)
                        extraActions.add("${ipMatch.value} -> ${finalKb}KB/s")
                    } else {
                        ProxyConfig.setSpeedLimitKb(context, finalKb)
                        extraActions.add(if (isFa) "سرعت ${finalKb}KB/s" else "Speed ${finalKb}KB/s")
                    }
                    continue
                }
            }

            // Data Saver / Windows Update / Ad & Telemetry command
            if (clause.contains("آپدیت ویندوز") || clause.contains("صرفه") || clause.contains("هات‌اسپات") ||
                clause.contains("تله‌متری") || clause.contains("تبلیغ") ||
                clause.contains("windows update") || clause.contains("data saver") || clause.contains("telemetry")
            ) {
                val turnOff = clause.contains("خاموش") || clause.contains("غیرفعال") || clause.contains("disable") || clause.contains("off")
                ProxyConfig.setDataSaverEnabled(context, !turnOff)
                extraActions.add(if (isFa) "صرفه‌جویی هات‌اسپات: ${if (!turnOff) "روشن" else "خاموش"}" else "Data Saver: ${if (!turnOff) "ON" else "OFF"}")
            }

            if (clause.contains("بانک") || clause.contains("شاپرک") || clause.contains("bank")) {
                bankDomains.forEach { if (directSet.add(it)) addedDirect.add(it); proxySet.remove(it) }
            }
            if (clause.contains("ایرانی") || clause.contains("داخلی") || clause.contains("اتوماسیون") ||
                clause.contains("اداری") || clause.contains("سازمانی") || clause.contains("دولتی") ||
                clause.contains("دانشگاه") || clause.contains("office") || clause.contains("iran")
            ) {
                iranianAndOfficeDomains.forEach { if (directSet.add(it)) addedDirect.add(it); proxySet.remove(it) }
            }
            if (clause.contains("تحریم") || clause.contains("برنامه") || clause.contains("داکر") ||
                clause.contains("گیت") || clause.contains("sanction") || clause.contains("dev") || clause.contains("docker")
            ) {
                sanctionedDevDomains.forEach { if (proxySet.add(it)) addedProxy.add(it); directSet.remove(it) }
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
                when {
                    isBlockIntent -> {
                        ConnectedDevicesTracker.setBlockState(ipVal, true)
                        extraActions.add("Blocked $ipVal")
                    }
                    isDirectIntent || !isProxyIntent -> {
                        if (directSet.add(ipVal)) addedDirect.add(ipVal); proxySet.remove(ipVal)
                    }
                    else -> {
                        if (proxySet.add(ipVal)) addedProxy.add(ipVal); directSet.remove(ipVal)
                    }
                }
            }

            val domainRegex = Regex("""([a-z0-9-]+\.[a-z0-9.-]*[a-z]{2,})""")
            domainRegex.findAll(clause).forEach { match ->
                val dom = "." + match.value.removePrefix("www.")
                when {
                    isBlockIntent -> {
                        blockedSet.add(dom)
                        extraActions.add("Blocked $dom")
                    }
                    isDirectIntent && !isProxyIntent -> {
                        if (directSet.add(dom)) addedDirect.add(dom); proxySet.remove(dom)
                    }
                    isProxyIntent -> {
                        if (proxySet.add(dom)) addedProxy.add(dom); directSet.remove(dom)
                    }
                    dom.endsWith(".ir") -> {
                        if (directSet.add(dom)) addedDirect.add(dom); proxySet.remove(dom)
                    }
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
        ProxyConfig.saveBlockedDomains(context, blockedSet)

        val extrasText = if (extraActions.isNotEmpty()) " | ${extraActions.joinToString(", ")}" else ""
        val summary = if (isFa) {
            "اعمال شد ✓ (${directSet.size} مستقیم | ${proxySet.size} پروکسی)" +
                (if (autoStopHour != null) " | خاموشی $autoStopHour:00" else "") + extrasText
        } else {
            "Applied ✓ (${directSet.size} direct | ${proxySet.size} proxy)" +
                (if (autoStopHour != null) " | auto-stop $autoStopHour:00" else "") + extrasText
        }

        return ParsedRuleResult(addedDirect, addedProxy, autoStopHour, summary, false)
    }

    private fun parseRuleWithGemini(context: Context, apiKey: String, text: String): ParsedRuleResult? {
        val prompt = """
            Convert the user's natural language proxy & network command into strict JSON ONLY matching this structure:
            {
              "direct_domains": [".ir"],
              "proxy_domains": [".youtube.com"],
              "blocked_domains": [],
              "auto_stop_hour": -1,
              "global_speed_limit_kb": -1,
              "device_speed_limits": [{"ip": "192.168.43.10", "kb": 500}],
              "block_ips": [],
              "unblock_ips": [],
              "enable_data_saver": null,
              "enable_threat_guard": null,
              "enable_kill_switch": null
            }
            Rules: Use -1 or empty arrays or null for fields not mentioned by user. Convert MB/s to KB/s (*1024).
            User command: $text
        """.trimIndent()
        val raw = callGemini(context, apiKey, prompt, forceJson = true) ?: return null
        return try {
            val start = raw.indexOf('{')
            val end = raw.lastIndexOf('}')
            if (start == -1 || end <= start) return null
            val json = JSONObject(raw.substring(start, end + 1))

            val directSet = ProxyConfig.getDirectDomains(context)
            val proxySet = ProxyConfig.getProxyDomains(context)
            val blockedSet = ProxyConfig.getBlockedDomains(context)
            val addedDirect = mutableListOf<String>()
            val addedProxy = mutableListOf<String>()
            val extraActions = mutableListOf<String>()
            val isFa = ProxyConfig.isPersianLocale(context)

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
            val bArr = json.optJSONArray("blocked_domains") ?: JSONArray()
            for (i in 0 until bArr.length()) {
                val clean = normalizeHostOrIp(bArr.optString(i)) ?: continue
                if (blockedSet.add(clean)) extraActions.add("Blocked $clean")
            }

            val globalKb = json.optInt("global_speed_limit_kb", -1)
            if (globalKb >= 0) {
                ProxyConfig.setSpeedLimitKb(context, globalKb)
                extraActions.add("${globalKb}KB/s")
            }

            val devLimits = json.optJSONArray("device_speed_limits") ?: JSONArray()
            for (i in 0 until devLimits.length()) {
                val item = devLimits.optJSONObject(i) ?: continue
                val ip = item.optString("ip", "").trim()
                val kb = item.optInt("kb", -1)
                if (ipv4Regex.matches(ip) && kb >= 0) {
                    ConnectedDevicesTracker.setDeviceSpeedLimitKb(ip, kb)
                    extraActions.add("$ip:${kb}KB/s")
                }
            }

            val blockIps = json.optJSONArray("block_ips") ?: JSONArray()
            for (i in 0 until blockIps.length()) {
                val ip = blockIps.optString(i, "").trim()
                if (ipv4Regex.matches(ip)) {
                    ConnectedDevicesTracker.setBlockState(ip, true)
                    extraActions.add("Blocked $ip")
                }
            }
            val unblockIps = json.optJSONArray("unblock_ips") ?: JSONArray()
            for (i in 0 until unblockIps.length()) {
                val ip = unblockIps.optString(i, "").trim()
                if (ipv4Regex.matches(ip)) {
                    ConnectedDevicesTracker.setBlockState(ip, false)
                    extraActions.add("Unblocked $ip")
                }
            }

            if (!json.isNull("enable_data_saver")) {
                val v = json.optBoolean("enable_data_saver")
                ProxyConfig.setDataSaverEnabled(context, v)
                extraActions.add("DataSaver:${if (v) "ON" else "OFF"}")
            }
            if (!json.isNull("enable_threat_guard")) {
                val v = json.optBoolean("enable_threat_guard")
                ProxyConfig.setThreatGuardEnabled(context, v)
                extraActions.add("ThreatGuard:${if (v) "ON" else "OFF"}")
            }
            if (!json.isNull("enable_kill_switch")) {
                val v = json.optBoolean("enable_kill_switch")
                ProxyConfig.setKillSwitchEnabled(context, v)
                extraActions.add("KillSwitch:${if (v) "ON" else "OFF"}")
            }

            val stopHour = json.optInt("auto_stop_hour", -1)
            val appliedHour = if (stopHour in 0..23) {
                ProxyConfig.setAutoStopHour(context, stopHour)
                stopHour
            } else null

            ProxyConfig.saveDirectDomains(context, directSet)
            ProxyConfig.saveProxyDomains(context, proxySet)
            ProxyConfig.saveBlockedDomains(context, blockedSet)

            val modelUsed = ProxyConfig.getGeminiModel(context)
            val extrasText = if (extraActions.isNotEmpty()) " | ${extraActions.joinToString(", ")}" else ""
            val summaryText = if (isFa) {
                "هوش مصنوعی Gemini ($modelUsed) ✓ (${directSet.size} مستقیم | ${proxySet.size} پروکسی)" +
                    (if (appliedHour != null) " | خاموشی $appliedHour:00" else "") + extrasText
            } else {
                "Gemini AI ($modelUsed) ✓ (${directSet.size} direct | ${proxySet.size} proxy)" +
                    (if (appliedHour != null) " | auto-stop $appliedHour:00" else "") + extrasText
            }

            ParsedRuleResult(addedDirect, addedProxy, appliedHour, summaryText, true)
        } catch (_: Exception) {
            null
        }
    }

    private fun invokeModelOnce(
        apiKey: String,
        model: String,
        prompt: String,
        forceJson: Boolean
    ): Triple<Int, String?, String> {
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
            if (forceJson) {
                body.put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
            }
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

    private fun callGemini(context: Context, apiKey: String, prompt: String, forceJson: Boolean = false): String? {
        val currentModel = ProxyConfig.getGeminiModel(context)
        val (code, text, errMsg) = invokeModelOnce(apiKey, currentModel, prompt, forceJson)
        if (text != null) return text

        if (code == 400 && forceJson) {
            // Fallback without responseMimeType if a custom/older model doesn't support JSON mode
            val (_, plainText, _) = invokeModelOnce(apiKey, currentModel, prompt, false)
            if (plainText != null) return plainText
        }

        if (code == 404) {
            val candidates = mutableListOf<String>()
            extractSuggestedModel(errMsg, currentModel)?.let { candidates.add(it) }
            val (discovered, _) = discoverAvailableModels(apiKey)
            discovered.forEach { if (it != currentModel && !candidates.contains(it)) candidates.add(it) }
            fallbackModels.forEach { if (it != currentModel && !candidates.contains(it)) candidates.add(it) }

            for (alt in candidates.take(4)) {
                val (_, retryText, _) = invokeModelOnce(apiKey, alt, prompt, forceJson)
                if (retryText != null) {
                    ProxyConfig.setGeminiModel(context, alt)
                    return retryText
                }
            }
        }
        return null
    }

    fun extractRootDomain(rawHost: String): String {
        val clean = cleanHostOnly(rawHost)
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
