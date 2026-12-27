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
    const val CURRENT_VERSION = "2.4.0"
    private const val API = "https://api.github.com/repos/Siavicii/SmartProxy/releases/latest"
    private const val RELEASES = "https://github.com/Siavicii/SmartProxy/releases/latest"
    @Volatile private var checked = false

    fun isNewer(latest: String, current: String = CURRENT_VERSION): Boolean {
        val a = latest.removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        val b = current.removePrefix("v").split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    fun check(context: Context, force: Boolean = false) {
        if (checked && !force) return
        checked = true
        thread {
            try {
                val conn = (URL(API).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000; readTimeout = 8000
                    setRequestProperty("Accept", "application/vnd.github+json")
                }
                if (conn.responseCode != 200) return@thread
                val tag = JSONObject(conn.inputStream.bufferedReader().readText()).optString("tag_name")
                if (tag.isNotEmpty() && isNewer(tag)) {
                    (context as? android.app.Activity)?.runOnUiThread {
                        val fa = ProxyConfig.isPersianLocale(context)
                        AlertDialog.Builder(context)
                            .setTitle(if (fa) "نسخه جدید SmartProxy" else "SmartProxy update")
                            .setMessage(if (fa) "نسخه $tag منتشر شده است. دانلود می‌کنید؟" else "Version $tag is available. Download?")
                            .setPositiveButton(if (fa) "دانلود" else "Download") { _, _ ->
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES)))
                            }
                            .setNegativeButton(if (fa) "بعداً" else "Later", null)
                            .show()
                    }
                }
            } catch (e: Exception) { Log.w("SmartProxy", "UpdateChecker: suppressed exception", e) }
        }
    }
}
