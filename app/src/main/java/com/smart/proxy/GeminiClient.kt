package com.smart.proxy

import android.util.Log

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Gemini API client, extracted from SmartAiEngine: model discovery,
 * connection test and response parsing.
 */
object GeminiClient {
    val fallbackModels = listOf(
        "gemini-2.5-flash",
        "gemini-2.5-flash-lite",
        "gemini-3-flash-preview",
        "gemini-2.0-flash"
    )

    fun extractApiErrorMessage(conn: HttpURLConnection): String {
        return try {
            val stream = conn.errorStream ?: return ""
            val errBody = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            JSONObject(errBody).optJSONObject("error")?.optString("message") ?: errBody.take(180)
        } catch (e: Exception) {
                Log.w("SmartProxy", "GeminiClient: suppressed exception", e)
                ""
            }
    }

    fun extractCandidateText(json: JSONObject): String? {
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

    fun modelRank(name: String): Double {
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

    fun extractSuggestedModel(errorMessage: String, failedModel: String): String? {
        val matches = Regex("""models/([a-zA-Z0-9._-]+)""").findAll(errorMessage)
            .map { it.groupValues[1].trim().trimEnd('.', ',', ';') }
            .filter { it.isNotEmpty() && !it.equals(failedModel, ignoreCase = true) }
            .toList()
        return matches.firstOrNull()
    }

    fun discoverAvailableModels(apiKey: String): Pair<List<String>, String?> {
        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("x-goog-api-key", apiKey)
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

    fun testConnection(context: Context, apiKey: String): SmartAiEngine.AiConnectionTestResult {
        val key = apiKey.trim()
        val isFa = ProxyConfig.isPersianLocale(context)
        if (key.isEmpty()) {
            return SmartAiEngine.AiConnectionTestResult(false, "", 0, if (isFa) "کلید API وارد نشده است." else "API key is empty.")
        }

        val (discoveredModels, listError) = discoverAvailableModels(key)
        if (discoveredModels.isEmpty() && listError != null) {
            if (listError.startsWith("HTTP 400") || listError.startsWith("HTTP 401") || listError.startsWith("HTTP 403")) {
                val failMsg = if (isFa) "اتصال ناموفق ✗\n$listError" else "Connection Failed ✗\n$listError"
                return SmartAiEngine.AiConnectionTestResult(false, "", 0, failMsg)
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
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8000
                    readTimeout = 10000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("x-goog-api-key", key)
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
                    return SmartAiEngine.AiConnectionTestResult(true, reportedModel, latency, msg)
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
        return SmartAiEngine.AiConnectionTestResult(false, "", 0, failMsg)
    }
}
