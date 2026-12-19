package com.smart.proxy

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.sin
import kotlin.math.sqrt

class DotMatrixView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val cols = 20
    private val rows = 10
    private var isConnected = false
    private var phase = 0f

    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1D1D1D")
        style = Paint.Style.FILL
    }
    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#C6FF00")
        style = Paint.Style.FILL
    }

    fun setConnected(connected: Boolean) {
        if (isConnected != connected) {
            isConnected = connected
            invalidate()
        } else if (connected) {
            phase += 0.45f
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val padX = w * 0.05f
        val padY = h * 0.08f
        val stepX = (w - 2 * padX) / (cols - 1)
        val stepY = (h - 2 * padY) / (rows - 1)
        val radius = (minOf(stepX, stepY) * 0.30f).coerceAtLeast(3f)

        val centerX = (cols - 1) / 2f
        val centerY = (rows - 1) / 2f

        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val x = padX + c * stepX
                val y = padY + r * stepY

                if (!isConnected) {
                    canvas.drawCircle(x, y, radius, dimPaint)
                } else {
                    val dx = (c - centerX) / centerX
                    val dy = (r - centerY) / centerY
                    val dist = sqrt(dx * dx + dy * dy)
                    val wave = sin(dist * 5.0 - phase)
                    if (wave > 0.15) {
                        activePaint.alpha = (110 + (wave * 145).toInt()).coerceIn(90, 255)
                        canvas.drawCircle(x, y, radius, activePaint)
                    } else {
                        canvas.drawCircle(x, y, radius, dimPaint)
                    }
                }
            }
        }
    }
}
