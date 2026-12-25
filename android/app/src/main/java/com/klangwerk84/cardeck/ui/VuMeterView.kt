package com.klangwerk84.cardeck.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Doble vúmetro analógico L/R de aguja móvil iluminado en ámbar cálido incandescente.
 *
 * Optimizado para autorradios a 60 fps reales:
 * - La carátula completa (escala -20..+3 dB, arcos rojos de sobrecarga, brillo radial ámbar,
 *   etiquetas "L"/"R"/"dB" y reflejo de cristal) se dibuja UNA sola vez en un Bitmap cacheado.
 * - En cada fotograma solo se redibuja la aguja rotando suavemente y el LED rojo de pico.
 * - Cuando está pausado y las agujas llegan a reposo (-20 dB), el bucle de animación se detiene por
 *   completo para consumir 0% de CPU.
 */
class VuMeterView(context: Context) : View(context) {

    var levelProvider: (() -> com.klangwerk84.cardeck.model.StereoVuLevels)? = null

    private var isPlaying = false
    private var nightBrightness = 0.85f
    private var runningAnim = false

    private var normL = 0f
    private var normR = 0f
    private var peakL = false
    private var peakR = false

    private var staticDialsBitmap: Bitmap? = null
    private var lastCachedWidth = 0
    private var lastCachedHeight = 0
    private var lastCachedBrightness = -1f

    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val needleShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = RetroTheme.VU_NEEDLE_SHADOW
        strokeCap = Paint.Cap.ROUND
    }
    private val needlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = RetroTheme.VU_NEEDLE_BODY
        strokeCap = Paint.Cap.ROUND
    }
    private val needleTipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = RetroTheme.VU_NEEDLE_TIP
        strokeCap = Paint.Cap.ROUND
    }
    private val pivotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = RetroTheme.VU_PIVOT_BG
    }
    private val pivotBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = RetroTheme.VU_PIVOT_BORDER
    }
    private val pivotCenterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = RetroTheme.VU_PIVOT_CENTER
    }
    private val ledPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!runningAnim) return
            val levels = levelProvider?.invoke()
            if (levels != null) {
                val changed = abs(levels.leftNorm - normL) > 0.001f ||
                    abs(levels.rightNorm - normR) > 0.001f ||
                    levels.leftPeak != peakL ||
                    levels.rightPeak != peakR

                normL = levels.leftNorm
                normR = levels.rightNorm
                peakL = levels.leftPeak
                peakR = levels.rightPeak

                if (changed) invalidate()

                if (isPlaying || normL > 0.002f || normR > 0.002f) {
                    postOnAnimation(this)
                } else {
                    runningAnim = false
                }
            } else {
                runningAnim = false
            }
        }
    }

    fun setPlaybackActive(playing: Boolean) {
        isPlaying = playing
        if (playing && !runningAnim) {
            runningAnim = true
            postOnAnimation(frameRunnable)
        }
    }

    fun setNightBrightness(value: Float) {
        val clamped = value.coerceIn(0.18f, 1f)
        if (abs(clamped - nightBrightness) > 0.01f) {
            nightBrightness = clamped
            rebuildStaticCacheIfNeeded(force = true)
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildStaticCacheIfNeeded(force = true)
    }

    override fun onDetachedFromWindow() {
        runningAnim = false
        removeCallbacks(frameRunnable)
        staticDialsBitmap?.recycle()
        staticDialsBitmap = null
        super.onDetachedFromWindow()
    }

    private fun rebuildStaticCacheIfNeeded(force: Boolean) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        if (!force && staticDialsBitmap != null && w == lastCachedWidth && h == lastCachedHeight &&
            abs(nightBrightness - lastCachedBrightness) < 0.01f
        ) {
            return
        }

        staticDialsBitmap?.recycle()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)

        val gap = RetroTheme.dp(context, 8f)
        val dialW = (w.toFloat() - gap) * 0.5f
        val leftDial = RectF(0f, 0f, dialW, h.toFloat())
        val rightDial = RectF(dialW + gap, 0f, w.toFloat(), h.toFloat())

        drawSingleStaticDial(c, leftDial, "L")
        drawSingleStaticDial(c, rightDial, "R")

        staticDialsBitmap = bmp
        lastCachedWidth = w
        lastCachedHeight = h
        lastCachedBrightness = nightBrightness
    }

    private fun drawSingleStaticDial(canvas: Canvas, bounds: RectF, channel: String) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val rOuter = RetroTheme.dp(context, 5f)
        val pad = RetroTheme.dp(context, 3f)

        // Carcasa oscura de cada reloj
        p.color = RetroTheme.VU_CASE_BG
        canvas.drawRoundRect(bounds, rOuter, rOuter, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = RetroTheme.dp(context, 1f)
        p.color = RetroTheme.VU_CASE_BORDER
        canvas.drawRoundRect(bounds, rOuter, rOuter, p)
        p.style = Paint.Style.FILL

        val glass = RectF(bounds.left + pad, bounds.top + pad, bounds.right - pad, bounds.bottom - pad)
        val rInner = RetroTheme.dp(context, 3f)
        val glowAlpha = 0.30f + nightBrightness * 0.70f

        // Fondo radial cremoso ámbar incandescente
        val cxGlow = glass.centerX()
        val cyGlow = glass.top + glass.height() * 0.88f
        p.shader = RadialGradient(
            cxGlow, cyGlow, glass.width() * 0.72f,
            intArrayOf(
                Color.argb((250 * glowAlpha).roundToInt(), RetroTheme.VU_GLOW_CENTER_RGB[0], RetroTheme.VU_GLOW_CENTER_RGB[1], RetroTheme.VU_GLOW_CENTER_RGB[2]),
                Color.argb((244 * glowAlpha).roundToInt(), RetroTheme.VU_GLOW_MID_RGB[0], RetroTheme.VU_GLOW_MID_RGB[1], RetroTheme.VU_GLOW_MID_RGB[2]),
                Color.argb((245 * glowAlpha).roundToInt(), RetroTheme.VU_GLOW_OUTER_RGB[0], RetroTheme.VU_GLOW_OUTER_RGB[1], RetroTheme.VU_GLOW_OUTER_RGB[2]),
                RetroTheme.VU_GLOW_EDGE
            ),
            floatArrayOf(0f, 0.44f, 0.80f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(glass, rInner, rInner, p)
        p.shader = null

        // Geometría calibrada de la escala VU (-50° a +50°, 0 dB en +14°)
        val cx = glass.centerX()
        val cy = glass.bottom + glass.height() * 0.14f
        val arcR = min(glass.width() * 0.56f, glass.height() * 0.96f)
        val arcBox = RectF(cx - arcR, cy - arcR, cx + arcR, cy + arcR)
        val outerRedBox = RectF(cx - arcR - 4f, cy - arcR - 4f, cx + arcR + 4f, cy + arcR + 4f)
        val innerGuideBox = RectF(cx - arcR * 0.88f, cy - arcR * 0.88f, cx + arcR * 0.88f, cy + arcR * 0.88f)

        canvas.save()
        canvas.clipRect(glass)

        // Arco guía interior sutil
        p.style = Paint.Style.STROKE
        p.color = RetroTheme.VU_GUIDE_ARC
        p.strokeWidth = RetroTheme.dp(context, 0.8f)
        canvas.drawArc(innerGuideBox, -90f + START_ANGLE, END_ANGLE - START_ANGLE, false, p)

        // Arco negro (-20 a 0 dB) y arco rojo carmesí (0 a +3 dB)
        p.color = RetroTheme.VU_SCALE_NORMAL
        p.strokeWidth = RetroTheme.dp(context, 2f)
        canvas.drawArc(arcBox, -90f + START_ANGLE, ZERO_ANGLE - START_ANGLE, false, p)

        p.color = RetroTheme.VU_SCALE_OVERLOAD
        p.strokeWidth = RetroTheme.dp(context, 2.8f)
        canvas.drawArc(arcBox, -90f + ZERO_ANGLE, END_ANGLE - ZERO_ANGLE, false, p)
        p.strokeWidth = RetroTheme.dp(context, 1.3f)
        canvas.drawArc(outerRedBox, -90f + ZERO_ANGLE, END_ANGLE - ZERO_ANGLE, false, p)

        // Submarcas finas
        for (angle in MINOR_ANGLES) {
            val rad = ((angle - 90f) * PI) / 180.0
            val r1 = arcR - RetroTheme.dp(context, 4f)
            val r2 = arcR + RetroTheme.dp(context, 1.5f)
            p.color = if (angle > ZERO_ANGLE) RetroTheme.VU_TICK_OVERLOAD else RetroTheme.VU_TICK_MINOR_NORMAL
            p.strokeWidth = RetroTheme.dp(context, 1f)
            canvas.drawLine(
                cx + (r1 * cos(rad)).toFloat(), cy + (r1 * sin(rad)).toFloat(),
                cx + (r2 * cos(rad)).toFloat(), cy + (r2 * sin(rad)).toFloat(),
                p
            )
        }

        // Marcas principales + números dB
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = RetroTheme.FONT_MONO
            textSize = (glass.height() * 0.095f)
                .coerceAtLeast(RetroTheme.dp(context, 9f))
                .coerceAtMost(RetroTheme.dp(context, 15f))
        }
        val labelInset = maxOf(RetroTheme.dp(context, 14f), arcR * 0.145f)
        for ((angle, label, isRed) in MAJOR_TICKS) {
            val rad = ((angle - 90f) * PI) / 180.0
            val r1 = arcR - RetroTheme.dp(context, 7f)
            val r2 = arcR + RetroTheme.dp(context, 2.8f)
            p.color = if (isRed) RetroTheme.VU_TICK_OVERLOAD else RetroTheme.VU_TICK_MAJOR_NORMAL
            p.strokeWidth = RetroTheme.dp(context, if (label == "0") 2.1f else 1.4f)
            canvas.drawLine(
                cx + (r1 * cos(rad)).toFloat(), cy + (r1 * sin(rad)).toFloat(),
                cx + (r2 * cos(rad)).toFloat(), cy + (r2 * sin(rad)).toFloat(),
                p
            )
            val rt = arcR - labelInset
            labelPaint.color = if (isRed) RetroTheme.VU_LABEL_OVERLOAD else RetroTheme.VU_LABEL_NORMAL
            canvas.drawText(label, cx + (rt * cos(rad)).toFloat(), cy + (rt * sin(rad)).toFloat() + labelPaint.textSize * 0.35f, labelPaint)
        }

        // Etiqueta "L" / "R" y "dB"
        labelPaint.typeface = RetroTheme.FONT_BODY_BOLD
        labelPaint.textSize = (glass.height() * 0.125f)
            .coerceIn(RetroTheme.dp(context, 11f), RetroTheme.dp(context, 19f))
        labelPaint.color = RetroTheme.VU_CHANNEL_LABEL
        canvas.drawText(channel, glass.left + glass.width() * 0.11f, glass.bottom - glass.height() * 0.24f, labelPaint)
        canvas.drawText("dB", cx, glass.bottom - glass.height() * 0.21f, labelPaint)

        // Brillo curvo sutil del cristal
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(
            glass.left, glass.top, glass.right * 0.5f, glass.bottom * 0.65f,
            intArrayOf(RetroTheme.VU_GLASS_GLARE_1, RetroTheme.VU_GLASS_GLARE_2, Color.TRANSPARENT),
            floatArrayOf(0f, 0.30f, 0.55f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(glass, rInner, rInner, p)
        p.shader = null

        canvas.restore()

        p.style = Paint.Style.STROKE
        p.strokeWidth = RetroTheme.dp(context, 1f)
        p.color = RetroTheme.VU_GLASS_BORDER
        canvas.drawRoundRect(glass, rInner, rInner, p)
    }

    override fun onDraw(canvas: Canvas) {
        rebuildStaticCacheIfNeeded(force = false)
        staticDialsBitmap?.let { canvas.drawBitmap(it, 0f, 0f, bmpPaint) }

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val gap = RetroTheme.dp(context, 8f)
        val dialW = (w - gap) * 0.5f
        drawDynamicNeedleAndPeak(canvas, RectF(0f, 0f, dialW, h), normL, peakL)
        drawDynamicNeedleAndPeak(canvas, RectF(dialW + gap, 0f, w, h), normR, peakR)
    }

    private fun drawDynamicNeedleAndPeak(canvas: Canvas, bounds: RectF, norm: Float, isPeak: Boolean) {
        val pad = RetroTheme.dp(context, 3f)
        val glass = RectF(bounds.left + pad, bounds.top + pad, bounds.right - pad, bounds.bottom - pad)
        val cx = glass.centerX()
        val cy = glass.bottom + glass.height() * 0.14f
        val arcR = min(glass.width() * 0.56f, glass.height() * 0.96f)
        val angleDeg = START_ANGLE + norm.coerceIn(0f, 1f) * (END_ANGLE - START_ANGLE)
        val rad = ((angleDeg - 90f) * PI) / 180.0
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()

        // LED rojo indicador de pico arriba a la derecha
        val ledCx = glass.right - RetroTheme.dp(context, 9f)
        val ledCy = glass.top + RetroTheme.dp(context, 8f)
        val ledR = RetroTheme.dp(context, 3.3f)
        if (isPeak) {
            ledPaint.color = RetroTheme.VU_LED_RED_HALO
            canvas.drawCircle(ledCx, ledCy, ledR * 2.1f, ledPaint)
        }
        ledPaint.color = if (isPeak) RetroTheme.LED_RED_ON else RetroTheme.LED_RED_OFF
        canvas.drawCircle(ledCx, ledCy, ledR, ledPaint)

        canvas.save()
        canvas.clipRect(glass)

        val tipLen = arcR + RetroTheme.dp(context, 4f)
        val redStart = arcR - RetroTheme.dp(context, 6f)
        val shadowOff = RetroTheme.dp(context, 1.5f)
        val needleStroke = RetroTheme.dp(context, 1.9f)

        needleShadowPaint.strokeWidth = needleStroke + 0.5f
        needlePaint.strokeWidth = needleStroke
        needleTipPaint.strokeWidth = needleStroke

        // Sombra proyectada de la aguja
        canvas.drawLine(
            cx + shadowOff, cy,
            cx + shadowOff + cosA * tipLen, cy + sinA * tipLen,
            needleShadowPaint
        )
        // Cuerpo negro de la aguja
        canvas.drawLine(cx, cy, cx + cosA * tipLen, cy + sinA * tipLen, needlePaint)
        // Punta roja de precisión
        canvas.drawLine(cx + cosA * redStart, cy + sinA * redStart, cx + cosA * tipLen, cy + sinA * tipLen, needleTipPaint)

        // Capuchón pivotante inferior
        val capY = glass.bottom - RetroTheme.dp(context, 1f)
        val capR = RetroTheme.dp(context, 10f)
        canvas.drawCircle(cx, capY, capR, pivotPaint)
        pivotBorderPaint.strokeWidth = RetroTheme.dp(context, 1.4f)
        canvas.drawCircle(cx, capY, capR, pivotBorderPaint)
        canvas.drawCircle(cx, capY, RetroTheme.dp(context, 3.8f), pivotCenterPaint)

        canvas.restore()
    }

    companion object {
        private const val START_ANGLE = -50f
        private const val ZERO_ANGLE = 14f
        private const val END_ANGLE = 50f

        private val MAJOR_TICKS = listOf(
            Triple(-50f, "-20", false),
            Triple(-35f, "-10", false),
            Triple(-23f, "-7", false),
            Triple(-11f, "-5", false),
            Triple(1.5f, "-3", false),
            Triple(14f, "0", false),
            Triple(26f, "+1", true),
            Triple(38f, "+2", true),
            Triple(50f, "+3", true)
        )

        private val MINOR_ANGLES = floatArrayOf(-42.5f, -29f, -17f, -4.5f, 8f, 20f, 32f, 44f)
    }
}
