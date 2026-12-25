package com.klangwerk84.cardeck

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pantalla de arranque nativa acelerada por hardware que se muestra instantáneamente al abrir
 * la app mientras se inicializa el motor de audio Media3 y los ajustes guardados.
 * Dibuja un casete blanco clásico de los años 80 con bobinas dentadas giratorias y "80'S PLAYER".
 */
class CassetteSplashView(context: Context) : View(context) {

    private var rotationDeg = 0f
    private var animator: ValueAnimator? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shellPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shellBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#CFC7B8")
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(135, 0, 0, 0)
    }
    private val stripePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val darkPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tapeSpoolPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2A1B12")
    }
    private val whiteReelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F7F5F0")
    }
    private val screwPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#B6BEC9")
    }
    private val screwSlotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#4F5763")
        strokeCap = Paint.Cap.ROUND
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#181B22")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val subLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#73512B")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val statusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFB627")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }

    private val shellRect = RectF()
    private val labelRect = RectF()
    private val windowRect = RectF()
    private val bridgePath = Path()

    fun start() {
        if (animator != null) return
        animator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 2200L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                rotationDeg = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun stop() {
        animator?.cancel()
        animator = null
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Background
        bgPaint.color = Color.parseColor("#08090C")
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        val cx = w * 0.5f
        val cy = h * 0.47f

        // Subtle warm studio spotlight behind white cassette
        val cassW = minOf(w * 0.64f, h * 0.88f, 540f)
        val cassH = cassW * 0.635f
        glowPaint.shader = RadialGradient(
            cx,
            cy,
            cassW * 0.85f,
            intArrayOf(
                Color.argb(65, 255, 182, 56),
                Color.argb(18, 255, 150, 20),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, cassW * 0.85f, glowPaint)

        val left = cx - cassW * 0.5f
        val top = cy - cassH * 0.5f
        val right = cx + cassW * 0.5f
        val bottom = cy + cassH * 0.5f
        val cornerR = cassW * 0.038f

        // Drop shadow
        shellRect.set(left + cassW * 0.012f, top + cassW * 0.022f, right + cassW * 0.012f, bottom + cassW * 0.022f)
        canvas.drawRoundRect(shellRect, cornerR, cornerR, shadowPaint)

        // White vintage cassette body
        shellRect.set(left, top, right, bottom)
        shellPaint.shader = LinearGradient(
            left, top, left, bottom,
            Color.parseColor("#FAF8F4"),
            Color.parseColor("#E3DED2"),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(shellRect, cornerR, cornerR, shellPaint)
        shellBorderPaint.strokeWidth = maxOf(2f, cassW * 0.005f)
        canvas.drawRoundRect(shellRect, cornerR, cornerR, shellBorderPaint)

        // 4 corner screws + 1 bottom center screw
        val screwInset = cassW * 0.045f
        val screwR = cassW * 0.016f
        val screws = listOf(
            left + screwInset to top + screwInset,
            right - screwInset to top + screwInset,
            left + screwInset to bottom - screwInset,
            right - screwInset to bottom - screwInset,
            cx to bottom - cassH * 0.08f
        )
        screwSlotPaint.strokeWidth = maxOf(1.5f, screwR * 0.35f)
        for ((sx, sy) in screws) {
            canvas.drawCircle(sx, sy, screwR, screwPaint)
            canvas.drawLine(sx - screwR * 0.55f, sy - screwR * 0.35f, sx + screwR * 0.55f, sy + screwR * 0.35f, screwSlotPaint)
        }

        // Inner label area on the white cassette
        val lblL = left + cassW * 0.085f
        val lblR = right - cassW * 0.085f
        val lblT = top + cassH * 0.11f
        val lblB = bottom - cassH * 0.25f
        labelRect.set(lblL, lblT, lblR, lblB)

        darkPaint.color = Color.parseColor("#EAE4D7")
        canvas.drawRoundRect(labelRect, cornerR * 0.6f, cornerR * 0.6f, darkPaint)

        // Classic 80s horizontal retro tri-stripes across middle of label
        val stripeH = cassH * 0.032f
        val stripeY = lblT + (lblB - lblT) * 0.27f
        stripePaint.color = Color.parseColor("#F59E0B")
        canvas.drawRect(lblL, stripeY, lblR, stripeY + stripeH, stripePaint)
        stripePaint.color = Color.parseColor("#EA580C")
        canvas.drawRect(lblL, stripeY + stripeH, lblR, stripeY + stripeH * 2f, stripePaint)
        stripePaint.color = Color.parseColor("#B91C1C")
        canvas.drawRect(lblL, stripeY + stripeH * 2f, lblR, stripeY + stripeH * 3f, stripePaint)

        // Center Title: "80'S PLAYER" cleanly above the tape window
        titlePaint.textSize = cassH * 0.128f
        titlePaint.letterSpacing = 0.08f
        canvas.drawText("80'S PLAYER", cx, lblT + cassH * 0.155f, titlePaint)

        // Top small tape specification line
        subLabelPaint.textSize = cassH * 0.044f
        subLabelPaint.letterSpacing = 0.14f
        canvas.drawText("HIGH BIAS CrO2  ·  C-90", cx, lblT + cassH * 0.055f, subLabelPaint)

        // Recessed smoked center tape window containing the two spinning white reels
        val winW = cassW * 0.64f
        val winH = cassH * 0.27f
        val winL = cx - winW * 0.5f
        val winT = lblT + (lblB - lblT) * 0.45f
        val winR = cx + winW * 0.5f
        val winB = winT + winH
        windowRect.set(winL, winT, winR, winB)

        darkPaint.color = Color.parseColor("#14171E")
        canvas.drawRoundRect(windowRect, winH * 0.26f, winH * 0.26f, darkPaint)

        val reelCy = (winT + winB) * 0.5f
        val reelOffset = winW * 0.27f
        val leftReelX = cx - reelOffset
        val rightReelX = cx + reelOffset
        val tapeRadius = winH * 0.44f
        val hubRadius = winH * 0.31f

        // Magnetic tape wound on left & right hubs
        canvas.drawCircle(leftReelX, reelCy, tapeRadius, tapeSpoolPaint)
        canvas.drawCircle(rightReelX, reelCy, tapeRadius * 0.86f, tapeSpoolPaint)

        // Center transparent window scale ticks
        darkPaint.color = Color.parseColor("#6B7280")
        val tickCenterL = cx - winW * 0.09f
        val tickCenterR = cx + winW * 0.09f
        for (i in 0..4) {
            val tx = tickCenterL + (tickCenterR - tickCenterL) * (i / 4f)
            canvas.drawRect(tx - 1f, reelCy - winH * 0.18f, tx + 1f, reelCy + winH * 0.18f, darkPaint)
        }

        // Draw spinning white toothed reels
        drawSpinningReel(canvas, leftReelX, reelCy, hubRadius, rotationDeg)
        drawSpinningReel(canvas, rightReelX, reelCy, hubRadius, rotationDeg)

        // Trapezoidal bottom magnetic head bridge
        val brTopW = cassW * 0.56f
        val brBotW = cassW * 0.64f
        val brTop = bottom - cassH * 0.19f
        bridgePath.reset()
        bridgePath.moveTo(cx - brTopW * 0.5f, brTop)
        bridgePath.lineTo(cx + brTopW * 0.5f, brTop)
        bridgePath.lineTo(cx + brBotW * 0.5f, bottom)
        bridgePath.lineTo(cx - brBotW * 0.5f, bottom)
        bridgePath.close()
        darkPaint.color = Color.parseColor("#DAD3C5")
        canvas.drawPath(bridgePath, darkPaint)

        // Guide holes on bottom bridge
        darkPaint.color = Color.parseColor("#1D2028")
        val holeY = bottom - cassH * 0.075f
        canvas.drawCircle(cx - cassW * 0.18f, holeY, cassW * 0.02f, darkPaint)
        canvas.drawCircle(cx + cassW * 0.18f, holeY, cassW * 0.02f, darkPaint)
        canvas.drawCircle(cx - cassW * 0.09f, holeY - cassH * 0.02f, cassW * 0.013f, darkPaint)
        canvas.drawCircle(cx + cassW * 0.09f, holeY - cassH * 0.02f, cassW * 0.013f, darkPaint)

        // Bottom startup status text
        statusPaint.textSize = maxOf(20f, cassH * 0.068f)
        statusPaint.letterSpacing = 0.16f
        canvas.drawText("CARGANDO SISTEMA DE AUDIO...", cx, bottom + cassH * 0.19f, statusPaint)
    }

    private fun drawSpinningReel(
        canvas: Canvas,
        rx: Float,
        ry: Float,
        radius: Float,
        angleDeg: Float
    ) {
        // Outer white hub ring
        canvas.drawCircle(rx, ry, radius, whiteReelPaint)

        // Inner dark spindle hole
        darkPaint.color = Color.parseColor("#14171E")
        canvas.drawCircle(rx, ry, radius * 0.56f, darkPaint)

        // 6 rotating white drive teeth inside the spindle hole
        val toothInner = radius * 0.34f
        val toothOuter = radius * 0.58f
        val toothStroke = maxOf(2f, radius * 0.16f)
        whiteReelPaint.strokeWidth = toothStroke
        whiteReelPaint.strokeCap = Paint.Cap.BUTT
        for (i in 0 until 6) {
            val rad = Math.toRadians((angleDeg + i * 60f).toDouble())
            val x1 = rx + (cos(rad) * toothInner).toFloat()
            val y1 = ry + (sin(rad) * toothInner).toFloat()
            val x2 = rx + (cos(rad) * toothOuter).toFloat()
            val y2 = ry + (sin(rad) * toothOuter).toFloat()
            canvas.drawLine(x1, y1, x2, y2, whiteReelPaint)
        }

        // Subtle outer reel rotation spoke marks on the white ring
        darkPaint.color = Color.parseColor("#B5AEA0")
        darkPaint.strokeWidth = maxOf(1.5f, radius * 0.08f)
        for (i in 0 until 3) {
            val rad = Math.toRadians((angleDeg + i * 120f).toDouble())
            val x1 = rx + (cos(rad) * (radius * 0.70f)).toFloat()
            val y1 = ry + (sin(rad) * (radius * 0.70f)).toFloat()
            val x2 = rx + (cos(rad) * (radius * 0.94f)).toFloat()
            val y2 = ry + (sin(rad) * (radius * 0.94f)).toFloat()
            canvas.drawLine(x1, y1, x2, y2, darkPaint)
        }
    }
}
