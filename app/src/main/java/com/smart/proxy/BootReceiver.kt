package com.smart.proxy

import android.util.Log

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == "android.intent.action.QUICKBOOT_POWERON") {
            if (ProxyConfig.isAutoStartOnBoot(context)) {
                try {
                    val serviceIntent = Intent(context, ProxyService::class.java)
                    ContextCompat.startForegroundService(context, serviceIntent)
                } catch (e: Exception) { Log.w("SmartProxy", "BootReceiver: suppressed exception", e) }
            }
        }
    }
}
