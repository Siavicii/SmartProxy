package com.smart.proxy

import android.util.Log

import android.content.Context
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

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

    private val detectingLock = AtomicBoolean(false)

    @Volatile
    private var exitNetwork: android.net.Network? = null

    private fun open(url: String): HttpURLConnection {
        val net = exitNetwork
        return (if (net != null) net.openConnection(URL(url)) else URL(url).openConnection()) as HttpURLConnection
    }

    val isDetecting: Boolean
        get() = detectingLock.get()

    fun detect(context: Context? = null): GeoInfo? {
        exitNetwork = context?.let { ProxyConfig.getVpnNetwork(it) }
        if (!detectingLock.compareAndSet(false, true)) {
            return lastDetected
        }
        try {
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
        } finally {
            detectingLock.set(false)
        }
    }

    private fun fetchFromIpWhoIs(): GeoInfo? {
        return try {
            val conn = open("https://ipwho.is/").apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("User-Agent", "SmartProxy/1.9.0")
            }
            if (conn.responseCode !in 200..299) return null
            val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val json = JSONObject(body)
            if (!json.optBoolean("success", true)) return null
            val cc = json.optString("country_code", "").uppercase(Locale.US)
            val country = json.optString("country", "Unknown")
            val city = json.optString("city", "")
            val ip = json.optString("ip", "")
            if (ip.isEmpty()) return null
            GeoInfo(ip, country, cc, city, countryCodeToFlag(cc))
        } catch (e: Exception) {
                Log.w("SmartProxy", "GeoIpDetector: suppressed exception", e)
                null
            }
    }

    private fun fetchFromIpApi(): GeoInfo? {
        return try {
            val conn = open("https://ipapi.co/json/").apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("User-Agent", "SmartProxy/1.9.0")
            }
            if (conn.responseCode !in 200..299) return null
            val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val json = JSONObject(body)
            val cc = json.optString("country_code", "").uppercase(Locale.US)
            val country = json.optString("country_name", "Unknown")
            val city = json.optString("city", "")
            val ip = json.optString("ip", "")
            if (ip.isEmpty()) return null
            GeoInfo(ip, country, cc, city, countryCodeToFlag(cc))
        } catch (e: Exception) {
                Log.w("SmartProxy", "GeoIpDetector: suppressed exception", e)
                null
            }
    }

    fun countryCodeToFlag(code: String): String {
        val clean = code.uppercase(Locale.US)
        if (clean.length != 2 || clean[0] !in 'A'..'Z' || clean[1] !in 'A'..'Z') return "🌐"
        val first = Character.codePointAt(clean, 0) - 0x41 + 0x1F1E6
        val second = Character.codePointAt(clean, 1) - 0x41 + 0x1F1E6
        return String(Character.toChars(first)) + String(Character.toChars(second))
    }
}
