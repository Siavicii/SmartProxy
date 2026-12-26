package com.smart.proxy

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable

/**
 * Pure drawable builders, extracted from MainActivity.
 */
object UiDrawables {

    fun makeFocusRingDrawable(
        density: Float,
        fillNormal: Int,
        strokeNormal: Int,
        fillFocused: Int,
        strokeFocused: Int,
        radiusDp: Float,
        strokeFocusedDp: Float = 2.5f
    ): StateListDrawable {
        val d = density
        val r = radiusDp * d
        val focused = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(fillFocused)
            setStroke((strokeFocusedDp * d).toInt(), strokeFocused)
        }
        val normal = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(fillNormal)
            if (strokeNormal != Color.TRANSPARENT) {
                setStroke((1.2f * d).toInt(), strokeNormal)
            }
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_pressed), focused)
            addState(intArrayOf(), normal)
        }
    }

    fun makeCircleSwatchDrawable(density: Float, fillColor: Int, selected: Boolean): StateListDrawable {
        val d = density
        val focused = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
            setStroke((3.5f * d).toInt(), Color.WHITE)
        }
        val normal = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fillColor)
            if (selected) {
                setStroke((2.5f * d).toInt(), Color.WHITE)
            } else {
                setStroke((1f * d).toInt(), Color.parseColor("#333333"))
            }
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_pressed), focused)
            addState(intArrayOf(), normal)
        }
    }

    fun darkTintOf(color: Int, factor: Float = 0.16f): Int {
        return Color.rgb(
            (Color.red(color) * factor).toInt(),
            (Color.green(color) * factor).toInt(),
            (Color.blue(color) * factor).toInt()
        )
    }
}
