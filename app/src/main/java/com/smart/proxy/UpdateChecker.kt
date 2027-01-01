package com.smart.proxy

import android.util.Log

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Checks GitHub releases for a newer SmartProxy version. */
object UpdateChecker {
    /** Installed versionName from the package itself — never a hardcoded copy that can go stale. */
    fun currentVersion(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"
    } catch (e: Exception) { "0" }
    private const val API = "https://api.github.com/repos/Siavicii/SmartProxy/releases/latest"
    private const val RELEASES = "https://github.com/Siavicii/SmartProxy/releases/latest"
    @Volatile private var checked = false

    fun isNewer(latest: String, current: String): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v").removePrefix("V")
            .substringBefore("-").substringBefore("+")
            .split(".").map { it.filter { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val a = parts(latest); val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** Automatic check is gentle and silent on network errors; manual check reports the result. */
    fun check(context: Context, force: Boolean = false, manual: Boolean = false) {
        if (checked && !force) return
        checked = true
        thread {
            try {
                val conn = (URL(API).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000; readTimeout = 8000
                    setRequestProperty("Accept", "application/vnd.github+json")
                }
                if (conn.responseCode != 200) {
                    if (manual) toast(context, false)
                    return@thread
                }
                val json = JSONObject(conn.inputStream.bufferedReader().readText())
                val tag = json.optString("tag_name")
                val releaseUrl = json.optString("html_url").ifEmpty { RELEASES }
                if (tag.isNotEmpty() && isNewer(tag, currentVersion(context))) {
                    (context as? android.app.Activity)?.runOnUiThread {
                        val fa = ProxyConfig.isPersianLocale(context)
                        AlertDialog.Builder(context)
                            .setTitle(if (fa) "نسخه جدید SmartProxy" else "SmartProxy update")
                            .setMessage(if (fa) "نسخه $tag منتشر شده است. دانلود می‌کنید؟" else "Version $tag is available. Download?")
                            .setPositiveButton(if (fa) "دانلود" else "Download") { _, _ ->
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(releaseUrl)))
                            }
                            .setNegativeButton(if (fa) "بعداً" else "Later", null)
                            .show()
                    }
                } else if (manual) {
                    toast(context, true)
                }
            } catch (e: Exception) {
                Log.w("SmartProxy", "UpdateChecker: suppressed exception", e)
                if (manual) toast(context, false)
            }
        }
    }

    private fun toast(context: Context, upToDate: Boolean) {
        (context as? android.app.Activity)?.runOnUiThread {
            val fa = ProxyConfig.isPersianLocale(context)
            val msg = when {
                upToDate && fa -> "SmartProxy به‌روز است (نسخه ${currentVersion(context)})"
                upToDate -> "SmartProxy is up to date (${currentVersion(context)})"
                fa -> "بررسی آپدیت ممکن نشد؛ اینترنت را بررسی کنید"
                else -> "Could not check for updates; check your connection"
            }
            android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
        }
    }
}
