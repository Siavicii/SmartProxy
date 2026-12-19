package com.smart.proxy

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

object GeoIpDetector {

    data class GeoInfo(
        val ip: String,
        val country: String,
        val countryCode: String,
        val city: String,
        val flag: String
    )

    @Volatile
    var lastDetected: GeoInfo? = null

    fun detect(): GeoInfo? {
        val primary = fetchFromIpWhoIs()
        if (primary != null) {
            lastDetected = primary
            return primary
        }
        val fallback = fetchFromIpApi()
        if (fallback != null) {
            lastDetected = fallback
            return fallback
        }
        return lastDetected
    }

    private fun fetchFromIpWhoIs(): GeoInfo? {
        return try {
            val conn = (URL("https://ipwho.is/").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("User-Agent", "SmartProxy/1.3")
            }
            if (conn.responseCode !in 200..299) return null
            val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            val json = JSONObject(body)
            if (!json.optBoolean("success", true)) return null
            val cc = json.optString("country_code", "").uppercase()
            val country = json.optString("country", "Unknown")
            val city = json.optString("city", "")
            val ip = json.optString("ip", "")
            GeoInfo(ip, country, cc, city, countryCodeToFlag(cc))
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchFromIpApi(): GeoInfo? {
        return try {
            val conn = (URL("https://ipapi.co/json/").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("User-Agent", "SmartProxy/1.3")
            }
            if (conn.responseCode !in 200..299) return null
            val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            val json = JSONObject(body)
            val cc = json.optString("country_code", "").uppercase()
            val country = json.optString("country_name", "Unknown")
            val city = json.optString("city", "")
            val ip = json.optString("ip", "")
            if (ip.isEmpty()) return null
            GeoInfo(ip, country, cc, city, countryCodeToFlag(cc))
        } catch (_: Exception) {
            null
        }
    }

    fun countryCodeToFlag(code: String): String {
        if (code.length != 2) return "🌐"
        val first = Character.codePointAt(code, 0) - 0x41 + 0x1F1E6
        val second = Character.codePointAt(code, 1) - 0x41 + 0x1F1E6
        return String(Character.toChars(first)) + String(Character.toChars(second))
    }
}
