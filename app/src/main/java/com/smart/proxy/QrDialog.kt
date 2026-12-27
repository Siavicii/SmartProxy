package com.smart.proxy

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import java.net.URLEncoder

/** QR code dialog: setup / Apple profile / PAC / HTTP / SOCKS payloads. */
object QrDialog {
    fun show(activity: MainActivity, accentColor: Int, overshootInterpolator: OvershootInterpolator, applyTvFocusEffect: (View) -> Unit, animateButtonTap: (View) -> Unit, isTvOrLandscape: () -> Boolean, copyToClipboard: (String, String) -> Unit) {
        val ip = ProxyConfig.getLocalHotspotIp()
        if (ip == null) {
            Toast.makeText(activity, activity.getString(R.string.hotspot_missing), Toast.LENGTH_SHORT).show()
            return
        }
    
        val httpPort = ProxyConfig.getPort(activity)
        val socksPort = ProxyConfig.getSocksPort(activity)
        val authEnabled = ProxyConfig.isAuthEnabled(activity) && ProxyConfig.getUsername(activity).isNotEmpty()
        val encodedUser = if (authEnabled) URLEncoder.encode(ProxyConfig.getUsername(activity), "UTF-8") else ""
        val encodedPass = if (authEnabled) URLEncoder.encode(ProxyConfig.getPassword(activity), "UTF-8") else ""
        val authPrefix = if (authEnabled) "$encodedUser:$encodedPass@" else ""
    
        data class QrMode(
            val tabView: TextView,
            val qrContent: String,
            val displayText: String,
            val subtitle: String,
            val hasAuth: Boolean
        )
    
        val dialogView = activity.layoutInflater.inflate(R.layout.dialog_qr_code, null)
        val rootBox = dialogView.findViewById<LinearLayout>(R.id.qrDialogRoot)
        val tvSubtitle = dialogView.findViewById<TextView>(R.id.tvQrSubtitle)
        val qrFrame = dialogView.findViewById<FrameLayout>(R.id.qrFrameContainer)
        val ivQr = dialogView.findViewById<ImageView>(R.id.ivQrBitmap)
        val tvPayload = dialogView.findViewById<TextView>(R.id.tvQrPayload)
        val tvAuthNote = dialogView.findViewById<TextView>(R.id.tvQrAuthNote)
        val btnCopy = dialogView.findViewById<TextView>(R.id.btnQrCopy)
        val btnClose = dialogView.findViewById<TextView>(R.id.btnQrClose)
    
        val density = activity.resources.displayMetrics.density
        rootBox.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 22f * density
            setColor(Color.parseColor("#0D0D10"))
            setStroke((1.5f * density).toInt(), accentColor)
        }
        qrFrame.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 18f * density
            setColor(Color.WHITE)
            setStroke((2.5f * density).toInt(), accentColor)
        }
    
        val darkAccentBg = UiDrawables.darkTintOf(accentColor, 0.22f)
        btnCopy.background = UiDrawables.makeFocusRingDrawable(activity.resources.displayMetrics.density, 
            fillNormal = accentColor,
            strokeNormal = accentColor,
            fillFocused = accentColor,
            strokeFocused = Color.WHITE,
            radiusDp = 22f
        )
        btnClose.background = UiDrawables.makeFocusRingDrawable(activity.resources.displayMetrics.density, 
            fillNormal = Color.parseColor("#18181C"),
            strokeNormal = Color.parseColor("#2E2E34"),
            fillFocused = darkAccentBg,
            strokeFocused = accentColor,
            radiusDp = 22f
        )
    
        val modes = listOf(
            QrMode(
                tabView = dialogView.findViewById(R.id.btnQrTabSetup),
                qrContent = "http://$ip:$httpPort/setup",
                displayText = "http://$ip:$httpPort/setup",
                subtitle = activity.getString(R.string.qr_desc_setup),
                hasAuth = false
            ),
            QrMode(
                tabView = dialogView.findViewById(R.id.btnQrTabApple),
                qrContent = "http://$ip:$httpPort/apple.mobileconfig",
                displayText = "http://$ip:$httpPort/apple.mobileconfig",
                subtitle = activity.getString(R.string.qr_desc_apple),
                hasAuth = false
            ),
            QrMode(
                tabView = dialogView.findViewById(R.id.btnQrTabPac),
                qrContent = "http://$ip:$httpPort/proxy.pac",
                displayText = "http://$ip:$httpPort/proxy.pac",
                subtitle = activity.getString(R.string.qr_desc_pac),
                hasAuth = false
            ),
            QrMode(
                tabView = dialogView.findViewById(R.id.btnQrTabHttp),
                qrContent = "http://$authPrefix$ip:$httpPort",
                displayText = "HTTP  $ip:$httpPort",
                subtitle = activity.getString(R.string.qr_desc_http),
                hasAuth = authEnabled
            ),
            QrMode(
                tabView = dialogView.findViewById(R.id.btnQrTabSocks),
                qrContent = "socks5://$authPrefix$ip:$socksPort",
                displayText = "SOCKS5  $ip:$socksPort",
                subtitle = activity.getString(R.string.qr_desc_socks),
                hasAuth = authEnabled
            )
        )
    
        var selectedIdx = 0
        var activeBitmap: Bitmap? = null
    
        fun renderQrMode(idx: Int, animateQr: Boolean) {
            selectedIdx = idx
            val mode = modes[idx]
    
            modes.forEachIndexed { i, m ->
                val active = (i == idx)
                if (active) {
                    m.tabView.setTextColor(Color.BLACK)
                    m.tabView.background = UiDrawables.makeFocusRingDrawable(activity.resources.displayMetrics.density, 
                        fillNormal = accentColor,
                        strokeNormal = accentColor,
                        fillFocused = accentColor,
                        strokeFocused = Color.WHITE,
                        radiusDp = 12f
                    )
                } else {
                    m.tabView.setTextColor(Color.parseColor("#CCCCCC"))
                    m.tabView.background = UiDrawables.makeFocusRingDrawable(activity.resources.displayMetrics.density, 
                        fillNormal = Color.parseColor("#16161A"),
                        strokeNormal = Color.parseColor("#2A2A30"),
                        fillFocused = darkAccentBg,
                        strokeFocused = accentColor,
                        radiusDp = 12f
                    )
                }
            }
    
            tvSubtitle.text = mode.subtitle
            tvPayload.text = mode.displayText
            tvAuthNote.visibility = if (mode.hasAuth) View.VISIBLE else View.GONE
    
            val newBmp = QrCodeGenerator.generate(mode.qrContent, 560)
            val prevBmp = activeBitmap
            activeBitmap = newBmp
            ivQr.setImageBitmap(newBmp)
            if (prevBmp != null && prevBmp != newBmp && !prevBmp.isRecycled) {
                prevBmp.recycle()
            }
    
            if (animateQr) {
                ivQr.animate().cancel()
                ivQr.alpha = 0.25f
                ivQr.scaleX = 0.90f
                ivQr.scaleY = 0.90f
                ivQr.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(220L)
                    .setInterpolator(overshootInterpolator)
                    .start()
            }
        }
    
        modes.forEachIndexed { i, m ->
            applyTvFocusEffect(m.tabView)
            m.tabView.setOnClickListener { renderQrMode(i, animateQr = true) }
        }
        applyTvFocusEffect(btnCopy)
        applyTvFocusEffect(btnClose)
    
        renderQrMode(0, animateQr = false)
    
        val dialog = AlertDialog.Builder(activity)
            .setView(dialogView)
            .create()
    
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
    
        btnCopy.setOnClickListener {
            animateButtonTap(it)
            val current = modes[selectedIdx]
            copyToClipboard("SmartProxyQR", current.qrContent)
            Toast.makeText(activity, activity.getString(R.string.copied_msg, current.displayText), Toast.LENGTH_SHORT).show()
        }
    
        btnClose.setOnClickListener {
            animateButtonTap(it)
            dialog.dismiss()
        }
    
        dialog.setOnDismissListener {
            ivQr.setImageDrawable(null)
            activeBitmap?.let { bmp -> if (!bmp.isRecycled) bmp.recycle() }
            activeBitmap = null
        }
    
        dialog.show()
    
        // Smooth modal pop-in animation & focus Setup tab on Android TV
        rootBox.alpha = 0f
        rootBox.scaleX = 0.92f
        rootBox.scaleY = 0.92f
        rootBox.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(240L)
            .setInterpolator(overshootInterpolator)
            .start()
    
        if (isTvOrLandscape()) {
            modes[0].tabView.post { modes[0].tabView.requestFocus() }
        }
    }
    
}
