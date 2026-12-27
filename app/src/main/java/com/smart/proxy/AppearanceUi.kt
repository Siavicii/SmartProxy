package com.smart.proxy

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.TextView
import java.util.Locale

/** Appearance helpers: flag-style selector, accent swatches, padding-safe backgrounds. */
object AppearanceUi {

    fun setBackgroundKeepPadding(view: View, drawable: Drawable) {
        val pL = view.paddingLeft
        val pT = view.paddingTop
        val pR = view.paddingRight
        val pB = view.paddingBottom
        view.background = drawable
        view.setPadding(pL, pT, pR, pB)
    }

    fun refreshStyleSelectorUi(
        context: Context,
        density: Float,
        accentColor: Int,
        items: List<Pair<TextView, String>>
    ) {
        val currentStyle = ProxyConfig.getFlagStyle(context)
        val darkAccentBg = UiDrawables.darkTintOf(accentColor, 0.22f)
        for ((btn, key) in items) {
            val active = (key == currentStyle)
            if (active) {
                btn.setTextColor(Color.BLACK)
                btn.background = UiDrawables.makeFocusRingDrawable(density,
                    fillNormal = accentColor,
                    strokeNormal = accentColor,
                    fillFocused = accentColor,
                    strokeFocused = Color.WHITE,
                    radiusDp = 12f
                )
            } else {
                btn.setTextColor(Color.parseColor("#CCCCCC"))
                btn.background = UiDrawables.makeFocusRingDrawable(density,
                    fillNormal = Color.parseColor("#141414"),
                    strokeNormal = Color.parseColor("#2A2A2A"),
                    fillFocused = darkAccentBg,
                    strokeFocused = accentColor,
                    radiusDp = 12f
                )
            }
        }
    }

    fun refreshSwatchSelectorUi(
        context: Context,
        density: Float,
        accentSwatches: List<Pair<TextView, String>>
    ) {
        val activeHex = ProxyConfig.getAccentColorHex(context).uppercase(Locale.US)
        for ((swatch, hex) in accentSwatches) {
            val selected = isSelectedSwatch(hex, activeHex)
            val colorInt = Color.parseColor(hex)
            swatch.background = UiDrawables.makeCircleSwatchDrawable(density, colorInt, selected)
            swatch.text = if (selected) "✓" else ""
        }
    }

    /** Pure helper (unit-tested): case-insensitive hex comparison. */
    fun isSelectedSwatch(hex: String, activeHex: String): Boolean =
        hex.uppercase(Locale.US) == activeHex.uppercase(Locale.US)
}
