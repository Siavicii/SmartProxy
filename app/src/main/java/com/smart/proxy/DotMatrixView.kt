package com.smart.proxy

import android.util.Log

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class DotMatrixView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val cols = 21
    private val rows = 11
    private var isConnected = false
    private var countryCode: String = ""
    private var flagStyle: String = ProxyConfig.FLAG_STYLE_WAVE3D
    private var accentColor: Int = Color.parseColor(ProxyConfig.ACCENT_LIME)
    private var speedBps: Long = 0L

    private var phase = 0f
    private var lastFrameMs = 0L

    private var cachedFlagCode: String = ""
    private var flagGrid: Array<IntArray>? = null

    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1D1D1D")
        style = Paint.Style.FILL
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    fun setAccentColor(color: Int) {
        if (accentColor != color) {
            accentColor = color
            if (cachedFlagCode.isNotEmpty() && !isBuiltInFlag(cachedFlagCode)) {
                flagGrid = buildFlagMatrix(cachedFlagCode)
            }
            invalidate()
        }
    }

    fun setFlagStyle(style: String) {
        if (flagStyle != style) {
            flagStyle = style
            lastFrameMs = 0L
            invalidate()
        }
    }

    fun setState(connected: Boolean, detectedCountryCode: String?, currentSpeedBps: Long = 0L) {
        val code = (detectedCountryCode ?: "").uppercase(Locale.US)
        val changed = (isConnected != connected) || (countryCode != code)
        isConnected = connected
        countryCode = code
        speedBps = currentSpeedBps.coerceAtLeast(0L)

        if (connected && code.length == 2 && code != cachedFlagCode) {
            cachedFlagCode = code
            flagGrid = buildFlagMatrix(code)
        } else if (!connected) {
            cachedFlagCode = ""
            flagGrid = null
            lastFrameMs = 0L
        }

        if (changed || (connected && flagStyle != ProxyConfig.FLAG_STYLE_STATIC)) {
            invalidate()
        }
    }

    private fun shouldAnimateContinuously(): Boolean {
        return isConnected &&
            flagStyle != ProxyConfig.FLAG_STYLE_STATIC &&
            isAttachedToWindow &&
            windowVisibility == VISIBLE &&
            visibility == VISIBLE
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val now = SystemClock.uptimeMillis()
        if (shouldAnimateContinuously()) {
            val dtSec = if (lastFrameMs == 0L) 0.033f else ((now - lastFrameMs).coerceIn(8L, 100L) / 1000f)
            lastFrameMs = now
            // Smoothly accelerate wave slightly with live throughput
            val speedBoost = (speedBps / (1024f * 1024f)).coerceIn(0f, 1.8f)
            phase += dtSec * (2.6f + speedBoost * 1.4f)
            if (phase > 6283f) phase -= 6283f
        } else {
            lastFrameMs = 0L
        }

        val padX = w * 0.06f
        val padY = h * 0.11f
        val stepX = (w - 2 * padX) / (cols - 1)
        val stepY = (h - 2 * padY) / (rows - 1)
        val baseRadius = (minOf(stepX, stepY) * 0.31f).coerceAtLeast(3f)

        val centerX = (cols - 1) / 2f
        val centerY = (rows - 1) / 2f
        val grid = flagGrid

        val isWave3d = flagStyle == ProxyConfig.FLAG_STYLE_WAVE3D
        val isStatic = flagStyle == ProxyConfig.FLAG_STYLE_STATIC
        val waveAmpY = stepY * 0.34f

        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val baseX = padX + c * stepX
                val baseY = padY + r * stepY

                if (!isConnected) {
                    canvas.drawCircle(baseX, baseY, baseRadius, dimPaint)
                } else if (grid != null) {
                    val baseColor = grid[r][c]
                    if (baseColor == 0) {
                        canvas.drawCircle(baseX, baseY, baseRadius, dimPaint)
                    } else if (isStatic) {
                        dotPaint.color = baseColor
                        dotPaint.alpha = 245
                        canvas.drawCircle(baseX, baseY, baseRadius, dotPaint)
                    } else if (isWave3d) {
                        val angle = c * 0.36f + r * 0.18f - phase
                        val wave = sin(angle.toDouble()).toFloat()
                        val depth = cos(angle.toDouble()).toFloat()
                        // Anchor left flagpole side slightly more than free-flying right edge
                        val clothFactor = 0.35f + 0.65f * (c.toFloat() / (cols - 1))
                        val drawY = baseY + wave * waveAmpY * clothFactor
                        val drawX = baseX + depth * (stepX * 0.08f) * clothFactor
                        val r3d = baseRadius * (1f + 0.18f * depth * clothFactor)

                        dotPaint.color = shadeColor(baseColor, 1f + 0.22f * depth * clothFactor)
                        dotPaint.alpha = (228 + (depth * 27f).toInt()).coerceIn(175, 255)
                        canvas.drawCircle(drawX, drawY, r3d, dotPaint)
                    } else {
                        // Classic matrix shimmer
                        val shimmer = (sin(c * 0.35 - phase) * 24).toInt()
                        dotPaint.color = baseColor
                        dotPaint.alpha = (230 + shimmer).coerceIn(185, 255)
                        canvas.drawCircle(baseX, baseY, baseRadius, dotPaint)
                    }
                } else {
                    val dx = (c - centerX) / centerX
                    val dy = (r - centerY) / centerY
                    val dist = sqrt(dx * dx + dy * dy)
                    if (isStatic) {
                        if (dist < 0.72f) {
                            dotPaint.color = accentColor
                            dotPaint.alpha = (235 - (dist * 140).toInt()).coerceIn(100, 255)
                            canvas.drawCircle(baseX, baseY, baseRadius, dotPaint)
                        } else {
                            canvas.drawCircle(baseX, baseY, baseRadius, dimPaint)
                        }
                    } else {
                        val wave = sin(dist * 5.0 - phase)
                        if (wave > 0.15) {
                            dotPaint.color = accentColor
                            val radiusScale = if (isWave3d) (0.9f + 0.22f * wave.toFloat()) else 1f
                            dotPaint.alpha = (110 + (wave * 145).toInt()).coerceIn(90, 255)
                            canvas.drawCircle(baseX, baseY, baseRadius * radiusScale, dotPaint)
                        } else {
                            canvas.drawCircle(baseX, baseY, baseRadius, dimPaint)
                        }
                    }
                }
            }
        }

        if (shouldAnimateContinuously()) {
            postInvalidateDelayed(33L)
        }
    }

    private fun shadeColor(color: Int, brightness: Float): Int {
        val r = (Color.red(color) * brightness).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * brightness).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * brightness).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    private fun isBuiltInFlag(code: String): Boolean {
        return code in setOf(
            "IE", "FR", "IT", "BE", "RO", "TD", "MD", "NG", "PE", "MX",
            "DE", "NL", "LU", "RU", "AT", "HU", "BG", "EE", "LT", "ES",
            "IR", "IN", "UA", "PL", "ID", "MC", "SG", "US", "GB", "UK",
            "CH", "CA", "JP", "TR", "SE", "FI", "NO", "DK", "AE", "CZ", "BR"
        )
    }

    private fun buildFlagMatrix(code: String): Array<IntArray> {
        val g = Array(rows) { IntArray(cols) { Color.parseColor("#2A2A2A") } }

        val WHITE = Color.parseColor("#F5F5F5")
        val BLACK = Color.parseColor("#2E2E32")
        val RED = Color.parseColor("#FF3B30")
        val DARK_RED = Color.parseColor("#D32F2F")
        val GREEN = Color.parseColor("#169B62")
        val BRIGHT_GREEN = Color.parseColor("#2ECC71")
        val ORANGE = Color.parseColor("#FF883E")
        val BLUE = Color.parseColor("#0055A4")
        val LIGHT_BLUE = Color.parseColor("#2196F3")
        val NAVY = Color.parseColor("#1A237E")
        val YELLOW = Color.parseColor("#FFCC00")

        fun vTri(c1: Int, c2: Int, c3: Int) {
            for (r in 0 until rows) for (c in 0 until cols) {
                g[r][c] = when {
                    c < 7 -> c1
                    c < 14 -> c2
                    else -> c3
                }
            }
        }

        fun hTri(c1: Int, c2: Int, c3: Int) {
            for (r in 0 until rows) for (c in 0 until cols) {
                g[r][c] = when {
                    r < 4 -> c1
                    r < 7 -> c2
                    else -> c3
                }
            }
        }

        fun hBi(top: Int, bottom: Int) {
            for (r in 0 until rows) for (c in 0 until cols) {
                g[r][c] = if (r < 5) top else bottom
            }
        }

        when (code) {
            "IE" -> vTri(GREEN, WHITE, ORANGE)
            "FR" -> vTri(BLUE, WHITE, RED)
            "IT" -> vTri(GREEN, WHITE, RED)
            "BE" -> vTri(BLACK, YELLOW, RED)
            "RO", "TD", "MD" -> vTri(BLUE, YELLOW, RED)
            "NG" -> vTri(GREEN, WHITE, GREEN)
            "PE" -> vTri(RED, WHITE, RED)
            "MX" -> { vTri(GREEN, WHITE, RED); g[5][10] = Color.parseColor("#8D6E63") }
            "DE" -> hTri(BLACK, RED, YELLOW)
            "NL", "LU" -> hTri(RED, WHITE, BLUE)
            "RU" -> hTri(WHITE, BLUE, RED)
            "AT" -> hTri(RED, WHITE, RED)
            "HU" -> hTri(RED, WHITE, GREEN)
            "BG" -> hTri(WHITE, GREEN, RED)
            "EE" -> hTri(LIGHT_BLUE, BLACK, WHITE)
            "LT" -> hTri(YELLOW, GREEN, RED)
            "ES" -> {
                for (r in 0 until rows) for (c in 0 until cols) g[r][c] = if (r in 3..7) YELLOW else RED
                g[5][6] = DARK_RED
            }
            "IR" -> { hTri(BRIGHT_GREEN, WHITE, RED); g[5][10] = RED }
            "IN" -> { hTri(ORANGE, WHITE, GREEN); g[5][10] = NAVY }
            "UA" -> hBi(LIGHT_BLUE, YELLOW)
            "PL" -> hBi(WHITE, RED)
            "ID", "MC" -> hBi(RED, WHITE)
            "SG" -> { hBi(RED, WHITE); g[2][4] = WHITE; g[2][5] = WHITE; g[3][4] = WHITE }
            "US" -> {
                for (r in 0 until rows) for (c in 0 until cols) {
                    if (r < 6 && c < 9) {
                        g[r][c] = if ((r + c) % 2 == 0 && r in 1..4 && c in 1..7) WHITE else NAVY
                    } else {
                        g[r][c] = if (r % 2 == 0) RED else WHITE
                    }
                }
            }
            "GB", "UK" -> {
                for (r in 0 until rows) for (c in 0 until cols) {
                    val isCross = (r == 5 || c == 10)
                    val isCrossBorder = (r in 4..6 || c in 9..11)
                    val isDiag = kotlin.math.abs(r * 2 - c) <= 1 || kotlin.math.abs(r * 2 - (cols - 1 - c)) <= 1
                    g[r][c] = when {
                        isCross -> RED
                        isCrossBorder -> WHITE
                        isDiag -> RED
                        else -> NAVY
                    }
                }
            }
            "CH" -> {
                for (r in 0 until rows) for (c in 0 until cols) {
                    val isWhiteCross = (r in 4..6 && c in 7..13) || (r in 2..8 && c in 9..11)
                    g[r][c] = if (isWhiteCross) WHITE else RED
                }
            }
            "CA" -> {
                for (r in 0 until rows) for (c in 0 until cols) {
                    g[r][c] = when {
                        c < 5 || c >= 16 -> RED
                        (r in 3..7 && c in 9..11) || (r in 4..6 && c in 8..12) || (r == 8 && c == 10) -> RED
                        else -> WHITE
                    }
                }
            }
            "JP" -> {
                val cx = 10f; val cy = 5f
                for (r in 0 until rows) for (c in 0 until cols) {
                    val dist = sqrt((c - cx) * (c - cx) * 0.55f + (r - cy) * (r - cy))
                    g[r][c] = if (dist <= 2.6f) RED else WHITE
                }
            }
            "TR" -> {
                for (r in 0 until rows) for (c in 0 until cols) g[r][c] = RED
                listOf(3 to 8, 4 to 7, 5 to 7, 6 to 7, 7 to 8, 3 to 9, 7 to 9).forEach { (r, c) -> g[r][c] = WHITE }
                g[5][11] = WHITE
            }
            "SE" -> for (r in 0 until rows) for (c in 0 until cols) g[r][c] = if (r in 4..6 || c in 6..8) YELLOW else BLUE
            "FI" -> for (r in 0 until rows) for (c in 0 until cols) g[r][c] = if (r in 4..6 || c in 6..8) BLUE else WHITE
            "NO" -> for (r in 0 until rows) for (c in 0 until cols) g[r][c] = when {
                r == 5 || c == 7 -> NAVY
                r in 4..6 || c in 6..8 -> WHITE
                else -> RED
            }
            "DK" -> for (r in 0 until rows) for (c in 0 until cols) g[r][c] = if (r == 5 || c == 7) WHITE else RED
            "AE" -> for (r in 0 until rows) for (c in 0 until cols) g[r][c] = when {
                c < 5 -> RED; r < 4 -> GREEN; r < 7 -> WHITE; else -> BLACK
            }
            "CZ" -> for (r in 0 until rows) for (c in 0 until cols) {
                val triLimit = if (r <= 5) r * 2 else (rows - 1 - r) * 2
                g[r][c] = when { c <= triLimit -> BLUE; r < 5 -> WHITE; else -> RED }
            }
            "BR" -> for (r in 0 until rows) for (c in 0 until cols) {
                val manhattan = kotlin.math.abs(r - 5) * 2 + kotlin.math.abs(c - 10)
                g[r][c] = when { manhattan <= 3 -> BLUE; manhattan <= 8 -> YELLOW; else -> BRIGHT_GREEN }
            }
            else -> return rasterizeFlagEmoji(code)
        }
        return g
    }

    private fun rasterizeFlagEmoji(code: String): Array<IntArray> {
        val g = Array(rows) { IntArray(cols) { accentColor } }
        return try {
            val emoji = GeoIpDetector.countryCodeToFlag(code)
            val bmpW = 64; val bmpH = 40
            val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.TRANSPARENT)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 36f; textAlign = Paint.Align.CENTER }
            val fm = p.fontMetrics
            c.drawText(emoji, bmpW / 2f, (bmpH / 2f) - ((fm.ascent + fm.descent) / 2f), p)

            var minX = bmpW; var maxX = 0; var minY = bmpH; var maxY = 0
            for (y in 0 until bmpH) for (x in 0 until bmpW) {
                if (Color.alpha(bmp.getPixel(x, y)) > 40) {
                    if (x < minX) minX = x; if (x > maxX) maxX = x
                    if (y < minY) minY = y; if (y > maxY) maxY = y
                }
            }
            if (maxX > minX && maxY > minY) {
                for (r in 0 until rows) for (col in 0 until cols) {
                    val sx = minX + ((col + 0.5f) / cols * (maxX - minX)).toInt().coerceIn(0, maxX - minX)
                    val sy = minY + ((r + 0.5f) / rows * (maxY - minY)).toInt().coerceIn(0, maxY - minY)
                    val px = bmp.getPixel(sx, sy)
                    g[r][col] = if (Color.alpha(px) > 40) Color.rgb(Color.red(px), Color.green(px), Color.blue(px)) else Color.parseColor("#2A2A2A")
                }
            }
            bmp.recycle()
            g
        } catch (e: Exception) { Log.w("SmartProxy", "DotMatrixView: suppressed exception", e); g }
    }
}
