package com.klangwerk84.cardeck.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Chasis exterior del autorradio 80sPlayer:
 * 1) Marco exterior de aluminio cepillado con brillo diagonal, vetas horizontales y 4 tornillos ranurados.
 * 2) Frontal interior de madera nogal/caoba con textura veteada cacheada en Bitmap (cero lag al redibujar).
 * 3) Capa opcional de atenuación nocturna ámbar cuando el usuario baja el brillo de cabina.
 */
class DeckChassisView(context: Context) : FrameLayout(context) {

    private val borderInsetPx = RetroTheme.dp(context, 10f)
    private var cachedBgBitmap: Bitmap? = null
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var nightBrightness = 0.85f
    private val dimmerPaint = Paint()

    init {
        setWillNotDraw(false)
        val pad = RetroTheme.dpInt(context, 12f)
        setPadding(pad, pad, pad, pad)
    }

    fun setNightBrightness(value: Float) {
        val clamped = value.coerceIn(0.18f, 1f)
        if (clamped != nightBrightness) {
            nightBrightness = clamped
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildCachedChassis(w, h)
    }

    private fun rebuildCachedChassis(w: Int, h: Int) {
        cachedBgBitmap?.recycle()
        cachedBgBitmap = null
        if (w <= 0 || h <= 0) return

        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val wf = w.toFloat()
        val hf = h.toFloat()

        // 1. Base de aluminio cepillado exterior
        p.shader = LinearGradient(
            0f, 0f, 0f, hf,
            intArrayOf(
                RetroTheme.ALU_TOP,
                RetroTheme.ALU_UPPER,
                RetroTheme.ALU_MID,
                RetroTheme.ALU_LOWER,
                RetroTheme.ALU_BOTTOM
            ),
            floatArrayOf(0f, 0.16f, 0.36f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, wf, hf, p)

        // Reflejo diagonal sutil de taller sobre el aluminio
        p.shader = LinearGradient(
            0f, 0f, wf * 0.85f, hf,
            intArrayOf(
                RetroTheme.ALU_SHEEN_STRONG,
                RetroTheme.ALU_SHEEN_FAINT,
                Color.TRANSPARENT,
                RetroTheme.ALU_SHEEN_SOFT,
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.28f, 0.48f, 0.70f, 0.92f),
            Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, wf, hf, p)
        p.shader = null

        // Finas líneas horizontales de cepillado metálico cada 3dp
        val step = RetroTheme.dp(context, 3f).coerceAtLeast(2f)
        p.strokeWidth = 1f
        var y = 0f
        while (y < hf) {
            p.color = RetroTheme.ALU_GRAIN_LIGHT
            c.drawLine(0f, y, wf, y, p)
            p.color = RetroTheme.ALU_GRAIN_DARK
            c.drawLine(0f, y + 1f, wf, y + 1f, p)
            y += step
        }

        // Bisel interior luminoso y borde inferior oscuro del aluminio
        p.color = RetroTheme.ALU_BEVEL_LIGHT
        p.strokeWidth = RetroTheme.dp(context, 1.5f)
        c.drawLine(0f, 1f, wf, 1f, p)
        p.color = RetroTheme.ALU_BEVEL_DARK
        c.drawLine(0f, hf - 1f, wf, hf - 1f, p)

        // 2. Frontal interior empotrado de madera nogal/caoba barnizada
        val inset = borderInsetPx
        val woodRect = RectF(inset, inset, wf - inset, hf - inset)
        val radius = RetroTheme.dp(context, 6f)

        p.shader = LinearGradient(
            0f, woodRect.top, 0f, woodRect.bottom,
            intArrayOf(
                RetroTheme.WOOD_TOP,
                RetroTheme.WOOD_UPPER,
                RetroTheme.WOOD_MID,
                RetroTheme.WOOD_LOWER,
                RetroTheme.WOOD_BOTTOM
            ),
            floatArrayOf(0f, 0.24f, 0.56f, 0.80f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawRoundRect(woodRect, radius, radius, p)
        p.shader = null

        // Vetas orgánicas onduladas + calidez central y reflejo de laca barnizada
        c.save()
        val woodClip = Path().apply { addRoundRect(woodRect, radius, radius, Path.Direction.CW) }
        c.clipPath(woodClip)

        // Resplandor cálido central típico de madera noble barnizada bajo luz de cabina
        p.shader = RadialGradient(
            woodRect.centerX(),
            woodRect.top + woodRect.height() * 0.34f,
            woodRect.width() * 0.72f,
            intArrayOf(RetroTheme.WOOD_CENTER_GLOW, Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawRect(woodRect, p)
        p.shader = null

        // Vetas curvas naturales de nogal/caoba (sin franjas rectas artificiales)
        p.style = Paint.Style.STROKE
        val grainPath = Path()
        val grainStep = RetroTheme.dp(context, 5.2f).coerceAtLeast(3.5f)
        val woodW = woodRect.width()
        var gy = woodRect.top - grainStep
        var row = 0
        while (gy < woodRect.bottom + grainStep) {
            val waveAmp = RetroTheme.dp(context, 2.2f + (row % 3) * 1.1f)
            val phase = row * 0.85f
            val yStart = gy + sin(phase.toDouble()).toFloat() * waveAmp * 0.45f
            val yC1 = gy - waveAmp * sin((phase + 1.2f).toDouble()).toFloat()
            val yC2 = gy + waveAmp * sin((phase + 2.6f).toDouble()).toFloat()
            val yEnd = gy + sin((phase + 3.8f).toDouble()).toFloat() * waveAmp * 0.55f

            grainPath.reset()
            grainPath.moveTo(woodRect.left - 4f, yStart)
            grainPath.cubicTo(
                woodRect.left + woodW * 0.33f, yC1,
                woodRect.left + woodW * 0.67f, yC2,
                woodRect.right + 4f, yEnd
            )
            p.color = if (row % 3 == 0) RetroTheme.WOOD_GRAIN_WARM else RetroTheme.WOOD_GRAIN_DARK
            p.strokeWidth = RetroTheme.dp(context, if (row % 4 == 0) 2.2f else 1.25f)
            c.drawPath(grainPath, p)

            gy += grainStep + ((row % 3) * RetroTheme.dp(context, 0.9f))
            row++
        }

        // Reflejo diagonal satinado del barniz sobre toda la superficie de madera
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(
            woodRect.left, woodRect.top,
            woodRect.right * 0.72f, woodRect.bottom * 0.82f,
            intArrayOf(
                RetroTheme.WOOD_VARNISH_SHEEN,
                Color.TRANSPARENT,
                RetroTheme.WOOD_VARNISH_SHEEN,
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.34f, 0.58f, 0.88f),
            Shader.TileMode.CLAMP
        )
        c.drawRect(woodRect, p)
        p.shader = null

        // Bisel superior luminoso barnizado y sombra interior en el rebaje
        p.style = Paint.Style.STROKE
        p.strokeWidth = RetroTheme.dp(context, 1.5f)
        p.color = RetroTheme.WOOD_VARNISH_TOP
        c.drawLine(woodRect.left + radius, woodRect.top + 1.5f, woodRect.right - radius, woodRect.top + 1.5f, p)

        p.strokeWidth = RetroTheme.dp(context, 4.5f)
        p.color = RetroTheme.WOOD_INNER_SHADOW
        c.drawRoundRect(woodRect, radius, radius, p)
        c.restore()

        // Contorno de madera oscuro
        p.style = Paint.Style.STROKE
        p.strokeWidth = RetroTheme.dp(context, 2f)
        p.color = RetroTheme.WOOD_BORDER
        c.drawRoundRect(woodRect, radius, radius, p)
        p.style = Paint.Style.FILL

        // 3. Cuatro tornillos ranurados en las esquinas del marco de aluminio
        val screwOffset = RetroTheme.dp(context, 5.5f)
        val screwRadius = RetroTheme.dp(context, 3.8f)
        val screwCenters = listOf(
            screwOffset to screwOffset,
            (wf - screwOffset) to screwOffset,
            screwOffset to (hf - screwOffset),
            (wf - screwOffset) to (hf - screwOffset)
        )
        for ((sx, sy) in screwCenters) {
            p.shader = RadialGradient(
                sx - screwRadius * 0.25f,
                sy - screwRadius * 0.25f,
                screwRadius * 1.4f,
                intArrayOf(RetroTheme.SCREW_HIGHLIGHT, RetroTheme.SCREW_MID, RetroTheme.SCREW_EDGE),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(sx, sy, screwRadius, p)
            p.shader = null
            p.style = Paint.Style.STROKE
            p.strokeWidth = RetroTheme.dp(context, 0.8f)
            p.color = RetroTheme.SCREW_SLOT
            c.drawCircle(sx, sy, screwRadius, p)
            p.strokeWidth = RetroTheme.dp(context, 1.1f)
            c.drawLine(sx - screwRadius * 0.52f, sy - screwRadius * 0.35f, sx + screwRadius * 0.52f, sy + screwRadius * 0.35f, p)
            p.style = Paint.Style.FILL
        }

        cachedBgBitmap = bmp
    }

    override fun onDraw(canvas: Canvas) {
        cachedBgBitmap?.let { canvas.drawBitmap(it, 0f, 0f, bitmapPaint) }
        super.onDraw(canvas)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        // Filtro cálido nocturno cuando se atenúa el regulador Ámbar (< 100%)
        val dimFactor = (1f - nightBrightness).coerceIn(0f, 0.82f)
        if (dimFactor > 0.02f) {
            val alpha = (dimFactor * 115f).roundToInt().coerceIn(0, 110)
            dimmerPaint.color = Color.argb(alpha, 8, 5, 2)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimmerPaint)
        }
    }

    override fun onDetachedFromWindow() {
        cachedBgBitmap?.recycle()
        cachedBgBitmap = null
        super.onDetachedFromWindow()
    }
}

/**
 * Contenedor oscuro con cristal VFD empotrado y ribete oscuro de madera.
 */
class VfdGlassPanel(context: Context, private val innerBlack: Boolean = true) : LinearLayout(context) {
    private val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val innerBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val outerRect = RectF()
    private val innerRect = RectF()

    init {
        setWillNotDraw(false)
        orientation = VERTICAL
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val rOuter = RetroTheme.dp(context, 7f)
        val stroke = RetroTheme.dp(context, 1.6f)
        outerRect.set(stroke, stroke, w - stroke, h - stroke)

        outerPaint.color = if (innerBlack) RetroTheme.HOUSING_DARK else RetroTheme.PANEL_CARD_BG
        canvas.drawRoundRect(outerRect, rOuter, rOuter, outerPaint)

        borderPaint.color = RetroTheme.HOUSING_TRIM
        borderPaint.strokeWidth = stroke
        canvas.drawRoundRect(outerRect, rOuter, rOuter, borderPaint)

        if (innerBlack) {
            val inset = RetroTheme.dp(context, 5.5f)
            val rInner = RetroTheme.dp(context, 5f)
            innerRect.set(inset, inset, w - inset, h - inset)
            innerPaint.color = RetroTheme.GLASS_BG
            canvas.drawRoundRect(innerRect, rInner, rInner, innerPaint)
            innerBorderPaint.color = RetroTheme.GLASS_BORDER
            innerBorderPaint.strokeWidth = RetroTheme.dp(context, 1f)
            canvas.drawRoundRect(innerRect, rInner, rInner, innerBorderPaint)
        }
        super.onDraw(canvas)
    }
}

/**
 * Iconos vectoriales dibujados nativamente para las teclas táctiles metálicas.
 */
enum class DeckIcon {
    NONE,
    REW,
    PLAY,
    PAUSE,
    FF,
    SHUFFLE,
    REPEAT,
    REPEAT_ONE,
    LIBRARY,
    EQ,
    BACK,
    FOLDER_OPEN,
    SCAN,
    ADD,
    RESET,
    SEARCH,
    UP,
    CHECK,
    MUTE,
    VOLUME
}

/**
 * Tecla metálica táctil estilo pletina de los años 80.
 * Soporta estado activo cálido, icono vectorial nítido y LED indicador verde o rojo.
 */
@SuppressLint("ClickableViewAccessibility")
class DeckKeyButton(context: Context) : View(context) {

    var label: String = ""
        set(value) { field = value; invalidate() }
    var icon: DeckIcon = DeckIcon.NONE
        set(value) { field = value; invalidate() }
    var isActiveKey: Boolean = false
        set(value) { field = value; invalidate() }
    var showLed: Boolean = false
        set(value) { field = value; invalidate() }
    var ledColor: Int = RetroTheme.LED_GREEN_OFF
        set(value) { field = value; invalidate() }
    var ledGlow: Boolean = false
        set(value) { field = value; invalidate() }
    var iconTint: Int = RetroTheme.KEY_TEXT
        set(value) { field = value; invalidate() }
    var textSizeSp: Float = 12f
        set(value) { field = value; textPaint.textSize = value * resources.displayMetrics.scaledDensity; invalidate() }

    private var pressedDown = false

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 1f }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = RetroTheme.KEY_TEXT
        typeface = RetroTheme.FONT_DISPLAY
        textSize = 12f * resources.displayMetrics.scaledDensity
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ledPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val path = Path()

    init {
        isClickable = true
        isFocusable = true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressedDown = true
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pressedDown = false
                invalidate()
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val pressOffset = if (pressedDown) RetroTheme.dp(context, 1.5f) else 0f
        val r = RetroTheme.dp(context, 5f)
        val pad = RetroTheme.dp(context, 1f)
        rect.set(pad, pad + pressOffset, w - pad, h - pad)

        // Degradado metálico aluminio / cálido activo
        bgPaint.shader = LinearGradient(
            0f, rect.top, 0f, rect.bottom,
            if (isActiveKey) {
                intArrayOf(RetroTheme.KEY_ACT_TOP, RetroTheme.KEY_ACT_UPPER, RetroTheme.KEY_ACT_LOWER, RetroTheme.KEY_ACT_BOTTOM)
            } else {
                intArrayOf(RetroTheme.KEY_TOP, RetroTheme.KEY_UPPER, RetroTheme.KEY_LOWER, RetroTheme.KEY_BOTTOM)
            },
            floatArrayOf(0f, 0.25f, 0.70f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, r, r, bgPaint)
        bgPaint.shader = null

        // Finas líneas de aluminio cepillado
        val step = RetroTheme.dp(context, 3f).coerceAtLeast(2f)
        var ly = rect.top + 2f
        while (ly < rect.bottom - 2f) {
            linePaint.color = RetroTheme.KEY_BRUSH_LINE
            canvas.drawLine(rect.left + 2f, ly, rect.right - 2f, ly, linePaint)
            ly += step
        }

        // Borde y brillo superior interior
        linePaint.color = if (pressedDown) RetroTheme.KEY_TOP_BEVEL_PRESSED else RetroTheme.KEY_TOP_BEVEL
        canvas.drawLine(rect.left + r, rect.top + 1f, rect.right - r, rect.top + 1f, linePaint)

        borderPaint.color = if (isActiveKey) RetroTheme.KEY_ACT_BORDER else RetroTheme.ALU_BORDER
        borderPaint.strokeWidth = RetroTheme.dp(context, 1f)
        canvas.drawRoundRect(rect, r, r, borderPaint)

        // Contenido centrado: LED + Icono + Texto
        val cy = rect.centerY()
        val iconSize = if (label.isEmpty()) {
            (h * 0.44f).coerceIn(RetroTheme.dp(context, 16f), RetroTheme.dp(context, 32f))
        } else {
            (textPaint.textSize * 1.12f).coerceIn(RetroTheme.dp(context, 13f), RetroTheme.dp(context, 22f))
        }
        val ledR = RetroTheme.dp(context, 3.3f)
        val gap = RetroTheme.dp(context, 6f)
        val textW = if (label.isNotEmpty()) textPaint.measureText(label) else 0f

        var contentW = 0f
        if (showLed) contentW += ledR * 2f + if (icon != DeckIcon.NONE || textW > 0f) gap else 0f
        if (icon != DeckIcon.NONE) contentW += iconSize + if (textW > 0f) gap else 0f
        contentW += textW

        var curX = (w - contentW) * 0.5f

        if (showLed) {
            val ledCx = curX + ledR
            if (ledGlow) {
                ledPaint.color = Color.argb(90, Color.red(ledColor), Color.green(ledColor), Color.blue(ledColor))
                canvas.drawCircle(ledCx, cy, ledR * 1.9f, ledPaint)
            }
            ledPaint.color = ledColor
            canvas.drawCircle(ledCx, cy, ledR, ledPaint)
            curX += ledR * 2f + gap
        }

        if (icon != DeckIcon.NONE) {
            drawVectorIcon(canvas, icon, curX + iconSize * 0.5f, cy, iconSize, iconTint)
            curX += iconSize + gap
        }

        if (label.isNotEmpty()) {
            textPaint.color = if (isEnabled) RetroTheme.KEY_TEXT else RetroTheme.KEY_TEXT_DISABLED
            val fm = textPaint.fontMetrics
            val baseline = cy - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(label, curX, baseline, textPaint)
        }
    }

    private fun drawVectorIcon(canvas: Canvas, icon: DeckIcon, cx: Float, cy: Float, size: Float, color: Int) {
        val half = size * 0.5f
        iconPaint.color = color
        iconPaint.style = Paint.Style.FILL
        iconPaint.strokeWidth = RetroTheme.dp(context, 1.8f)
        iconPaint.strokeCap = Paint.Cap.ROUND
        iconPaint.strokeJoin = Paint.Join.ROUND

        when (icon) {
            DeckIcon.PLAY -> {
                path.reset()
                path.moveTo(cx - half * 0.48f, cy - half * 0.72f)
                path.lineTo(cx + half * 0.72f, cy)
                path.lineTo(cx - half * 0.48f, cy + half * 0.72f)
                path.close()
                canvas.drawPath(path, iconPaint)
            }
            DeckIcon.PAUSE -> {
                val barW = half * 0.34f
                val barH = half * 0.74f
                canvas.drawRoundRect(cx - half * 0.55f, cy - barH, cx - half * 0.55f + barW, cy + barH, 2f, 2f, iconPaint)
                canvas.drawRoundRect(cx + half * 0.20f, cy - barH, cx + half * 0.20f + barW, cy + barH, 2f, 2f, iconPaint)
            }
            DeckIcon.REW -> {
                // Barra izquierda + triángulo hacia izquierda
                canvas.drawRect(cx - half * 0.74f, cy - half * 0.65f, cx - half * 0.52f, cy + half * 0.65f, iconPaint)
                path.reset()
                path.moveTo(cx + half * 0.66f, cy - half * 0.65f)
                path.lineTo(cx - half * 0.45f, cy)
                path.lineTo(cx + half * 0.66f, cy + half * 0.65f)
                path.close()
                canvas.drawPath(path, iconPaint)
            }
            DeckIcon.FF -> {
                canvas.drawRect(cx + half * 0.52f, cy - half * 0.65f, cx + half * 0.74f, cy + half * 0.65f, iconPaint)
                path.reset()
                path.moveTo(cx - half * 0.66f, cy - half * 0.65f)
                path.lineTo(cx + half * 0.45f, cy)
                path.lineTo(cx - half * 0.66f, cy + half * 0.65f)
                path.close()
                canvas.drawPath(path, iconPaint)
            }
            DeckIcon.SHUFFLE -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawLine(cx - half * 0.75f, cy + half * 0.42f, cx + half * 0.65f, cy - half * 0.42f, iconPaint)
                canvas.drawLine(cx - half * 0.75f, cy - half * 0.42f, cx + half * 0.65f, cy + half * 0.42f, iconPaint)
                iconPaint.style = Paint.Style.FILL
            }
            DeckIcon.REPEAT, DeckIcon.REPEAT_ONE -> {
                iconPaint.style = Paint.Style.STROKE
                val rBox = RectF(cx - half * 0.72f, cy - half * 0.46f, cx + half * 0.72f, cy + half * 0.46f)
                canvas.drawRoundRect(rBox, half * 0.35f, half * 0.35f, iconPaint)
                if (icon == DeckIcon.REPEAT_ONE) {
                    iconPaint.style = Paint.Style.FILL
                    canvas.drawCircle(cx, cy, RetroTheme.dp(context, 1.8f), iconPaint)
                }
                iconPaint.style = Paint.Style.FILL
            }
            DeckIcon.LIBRARY -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawLine(cx - half * 0.6f, cy - half * 0.55f, cx - half * 0.6f, cy + half * 0.55f, iconPaint)
                canvas.drawLine(cx - half * 0.1f, cy - half * 0.55f, cx - half * 0.1f, cy + half * 0.55f, iconPaint)
                canvas.drawLine(cx + half * 0.35f, cy - half * 0.55f, cx + half * 0.7f, cy + half * 0.55f, iconPaint)
                iconPaint.style = Paint.Style.FILL
            }
            DeckIcon.EQ -> {
                iconPaint.style = Paint.Style.STROKE
                for (row in -1..1) {
                    val y = cy + row * half * 0.5f
                    canvas.drawLine(cx - half * 0.7f, y, cx + half * 0.7f, y, iconPaint)
                    canvas.drawCircle(cx + row * half * 0.32f, y, RetroTheme.dp(context, 1.8f), iconPaint)
                }
                iconPaint.style = Paint.Style.FILL
            }
            DeckIcon.BACK -> {
                iconPaint.style = Paint.Style.STROKE
                canvas.drawLine(cx + half * 0.65f, cy, cx - half * 0.6f, cy, iconPaint)
                canvas.drawLine(cx - half * 0.1f, cy - half * 0.5f, cx - half * 0.6f, cy, iconPaint)
                canvas.drawLine(cx - half * 0.1f, cy + half * 0.5f, cx - half * 0.6f, cy, iconPaint)
                iconPaint.style = Paint.Style.FILL
            }
            DeckIcon.FOLDER_OPEN, DeckIcon.SCAN, DeckIcon.ADD, DeckIcon.RESET, DeckIcon.UP, DeckIcon.CHECK -> {
                iconPaint.style = Paint.Style.STROKE
                when (icon) {
                    DeckIcon.ADD -> {
                        canvas.drawLine(cx - half * 0.55f, cy, cx + half * 0.55f, cy, iconPaint)
                        canvas.drawLine(cx, cy - half * 0.55f, cx, cy + half * 0.55f, iconPaint)
                    }
                    DeckIcon.CHECK -> {
                        canvas.drawLine(cx - half * 0.6f, cy, cx - half * 0.12f, cy + half * 0.5f, iconPaint)
                        canvas.drawLine(cx - half * 0.12f, cy + half * 0.5f, cx + half * 0.65f, cy - half * 0.48f, iconPaint)
                    }
                    DeckIcon.UP -> {
                        canvas.drawLine(cx, cy + half * 0.6f, cx, cy - half * 0.55f, iconPaint)
                        canvas.drawLine(cx - half * 0.45f, cy - half * 0.1f, cx, cy - half * 0.55f, iconPaint)
                        canvas.drawLine(cx + half * 0.45f, cy - half * 0.1f, cx, cy - half * 0.55f, iconPaint)
                    }
                    else -> {
                        canvas.drawRoundRect(
                            cx - half * 0.7f, cy - half * 0.45f,
                            cx + half * 0.7f, cy + half * 0.55f,
                            2f, 2f, iconPaint
                        )
                    }
                }
                iconPaint.style = Paint.Style.FILL
            }
            else -> Unit
        }
    }
}

/**
 * Deslizador mecánico de aluminio cepillado (horizontal o vertical).
 * - [StyleMode.PROGRESO]: Pomo grande horizontal sobre placa de aluminio grabada.
 * - [StyleMode.VOLUME]: Pomo ancho cuadrado de volumen maestro.
 * - [StyleMode.EQ_VERTICAL]: Pomo vertical para las 7 bandas del ecualizador con barra ámbar.
 * - [StyleMode.COMPACT]: Deslizador compacto horizontal (para brillo nocturno ámbar).
 */
@SuppressLint("ClickableViewAccessibility")
class RetroSliderView(context: Context) : View(context) {

    enum class StyleMode { PROGRESO, VOLUME, EQ_VERTICAL, COMPACT }

    var styleMode: StyleMode = StyleMode.PROGRESO
        set(value) { field = value; invalidate() }
    var minValue: Float = 0f
    var maxValue: Float = 1f
    var value: Float = 0f
        set(v) {
            val clamped = v.coerceIn(minValue, maxValue)
            if (clamped != field) {
                field = clamped
                invalidate()
            }
        }
    var nightBrightness: Float = 0.85f
        set(v) { field = v; invalidate() }

    var onValueChanged: ((newValue: Float, fromUser: Boolean) -> Unit)? = null
    var onDragFinished: ((finalValue: Float) -> Unit)? = null

    private var isDragging = false

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val slotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = RetroTheme.SLIDER_SHADOW }
    private val rect = RectF()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                isDragging = true
                updateFromTouch(event)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging) updateFromTouch(event)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (isDragging) {
                    updateFromTouch(event)
                    isDragging = false
                    onDragFinished?.invoke(value)
                }
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateFromTouch(event: MotionEvent) {
        val w = width.toFloat()
        val h = height.toFloat()
        val thumbHalf = if (styleMode == StyleMode.VOLUME) {
            RetroTheme.dp(context, 18f)
        } else if (styleMode == StyleMode.PROGRESO) {
            RetroTheme.dp(context, 16f)
        } else {
            RetroTheme.dp(context, 12f)
        }

        val norm = if (styleMode == StyleMode.EQ_VERTICAL) {
            val usable = (h - thumbHalf * 2f).coerceAtLeast(1f)
            (1f - ((event.y - thumbHalf) / usable)).coerceIn(0f, 1f)
        } else {
            val usable = (w - thumbHalf * 2f).coerceAtLeast(1f)
            ((event.x - thumbHalf) / usable).coerceIn(0f, 1f)
        }

        val mapped = minValue + norm * (maxValue - minValue)
        value = mapped
        onValueChanged?.invoke(mapped, true)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val span = (maxValue - minValue).coerceAtLeast(0.0001f)
        val norm = ((value - minValue) / span).coerceIn(0f, 1f)

        if (styleMode == StyleMode.EQ_VERTICAL) {
            drawVerticalEq(canvas, w, h, norm)
            return
        }

        val thumbW = when (styleMode) {
            StyleMode.VOLUME -> (h * 0.85f).coerceIn(RetroTheme.dp(context, 34f), RetroTheme.dp(context, 48f))
            StyleMode.PROGRESO -> RetroTheme.dp(context, 30f)
            else -> RetroTheme.dp(context, 24f)
        }
        val thumbH = when (styleMode) {
            StyleMode.VOLUME -> (h * 0.78f).coerceIn(RetroTheme.dp(context, 28f), RetroTheme.dp(context, 44f))
            StyleMode.PROGRESO -> (h * 0.84f).coerceIn(RetroTheme.dp(context, 24f), RetroTheme.dp(context, 34f))
            else -> RetroTheme.dp(context, 21f)
        }

        val padX = thumbW * 0.5f + RetroTheme.dp(context, 2f)
        val trackLeft = padX
        val trackRight = w - padX
        val cy = h * 0.5f
        val trackH = RetroTheme.dp(context, if (styleMode == StyleMode.COMPACT) 7f else 9f)

        // Marcas grabadas superior e inferior (como una pletina analógica real)
        tickPaint.color = if (styleMode == StyleMode.PROGRESO) RetroTheme.SLIDER_TICK_PROGRESO else RetroTheme.SLIDER_TICK_DEFAULT
        tickPaint.strokeWidth = RetroTheme.dp(context, 1.2f)
        val tickStep = RetroTheme.dp(context, if (styleMode == StyleMode.PROGRESO) 18f else 12f)
        var tx = trackLeft
        while (tx <= trackRight) {
            canvas.drawLine(tx, cy - trackH - RetroTheme.dp(context, 4f), tx, cy - trackH, tickPaint)
            canvas.drawLine(tx, cy + trackH, tx, cy + trackH + RetroTheme.dp(context, 4f), tickPaint)
            tx += tickStep
        }

        // Ranura profunda oscura
        rect.set(trackLeft, cy - trackH * 0.5f, trackRight, cy + trackH * 0.5f)
        trackPaint.color = RetroTheme.SLIDER_TRACK_BG
        canvas.drawRoundRect(rect, trackH * 0.5f, trackH * 0.5f, trackPaint)
        borderPaint.color = RetroTheme.SLIDER_TRACK_BORDER
        borderPaint.strokeWidth = RetroTheme.dp(context, 1f)
        canvas.drawRoundRect(rect, trackH * 0.5f, trackH * 0.5f, borderPaint)

        // Barra ámbar sutil dentro de la ranura hasta la posición del fader
        val cx = trackLeft + norm * (trackRight - trackLeft)
        if (cx > trackLeft + 2f) {
            fillPaint.color = RetroTheme.amberWithBrightness(nightBrightness, RetroTheme.SLIDER_FILL_PROGRESO)
            canvas.drawRoundRect(trackLeft + 1f, rect.top + 1.5f, cx, rect.bottom - 1.5f, trackH * 0.4f, trackH * 0.4f, fillPaint)
        }

        // Sombra y pomo mecanizado de aluminio cepillado
        val tLeft = cx - thumbW * 0.5f
        val tRight = cx + thumbW * 0.5f
        val tTop = cy - thumbH * 0.5f
        val tBot = cy + thumbH * 0.5f
        val rThumb = RetroTheme.dp(context, if (styleMode == StyleMode.VOLUME) 4.5f else 3f)

        canvas.drawRoundRect(tLeft + 2f, tTop + 3f, tRight + 2f, tBot + 3f, rThumb, rThumb, shadowPaint)

        thumbPaint.shader = LinearGradient(
            tLeft, 0f, tRight, 0f,
            intArrayOf(
                RetroTheme.SLIDER_KNOB_1,
                RetroTheme.SLIDER_KNOB_2,
                RetroTheme.SLIDER_KNOB_3,
                RetroTheme.SLIDER_KNOB_4,
                RetroTheme.SLIDER_KNOB_5,
                RetroTheme.SLIDER_KNOB_6
            ),
            floatArrayOf(0f, 0.18f, 0.42f, 0.58f, 0.82f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(tLeft, tTop, tRight, tBot, rThumb, rThumb, thumbPaint)
        thumbPaint.shader = null

        borderPaint.color = RetroTheme.SLIDER_KNOB_BORDER
        borderPaint.strokeWidth = RetroTheme.dp(context, 1f)
        canvas.drawRoundRect(tLeft, tTop, tRight, tBot, rThumb, rThumb, borderPaint)

        // Ranura central negra de puntero
        slotPaint.color = RetroTheme.SLIDER_KNOB_SLOT
        slotPaint.strokeWidth = RetroTheme.dp(context, if (styleMode == StyleMode.VOLUME) 2.5f else 3f)
        canvas.drawLine(cx, tTop + RetroTheme.dp(context, 2.5f), cx, tBot - RetroTheme.dp(context, 2.5f), slotPaint)
    }

    private fun drawVerticalEq(canvas: Canvas, w: Float, h: Float, norm: Float) {
        val cx = w * 0.5f
        val thumbW = RetroTheme.dp(context, 22f).coerceAtMost(w - 4f)
        val thumbH = RetroTheme.dp(context, 16f)
        val padY = thumbH * 0.5f + RetroTheme.dp(context, 4f)
        val trackTop = padY
        val trackBot = h - padY
        val trackW = RetroTheme.dp(context, 7f)

        // Ranura vertical
        rect.set(cx - trackW * 0.5f, trackTop, cx + trackW * 0.5f, trackBot)
        trackPaint.color = RetroTheme.SLIDER_EQ_TRACK_BG
        canvas.drawRoundRect(rect, trackW * 0.5f, trackW * 0.5f, trackPaint)
        borderPaint.color = RetroTheme.SLIDER_EQ_TRACK_BORDER
        borderPaint.strokeWidth = RetroTheme.dp(context, 1f)
        canvas.drawRoundRect(rect, trackW * 0.5f, trackW * 0.5f, borderPaint)

        // Línea central de 0 dB
        tickPaint.color = RetroTheme.SLIDER_EQ_ZERO_TICK
        tickPaint.strokeWidth = RetroTheme.dp(context, 1f)
        canvas.drawLine(cx - thumbW * 0.55f, h * 0.5f, cx + thumbW * 0.55f, h * 0.5f, tickPaint)

        // Relleno ámbar desde abajo hasta el fader
        val cy = trackBot - norm * (trackBot - trackTop)
        fillPaint.color = RetroTheme.amberWithBrightness(nightBrightness, RetroTheme.SLIDER_EQ_FILL)
        canvas.drawRoundRect(rect.left + 1.5f, cy, rect.right - 1.5f, rect.bottom - 1f, trackW * 0.4f, trackW * 0.4f, fillPaint)

        // Pomo metálico horizontal
        val tLeft = cx - thumbW * 0.5f
        val tRight = cx + thumbW * 0.5f
        val tTop = cy - thumbH * 0.5f
        val tBot = cy + thumbH * 0.5f
        val rThumb = RetroTheme.dp(context, 2.5f)

        canvas.drawRoundRect(tLeft + 1.5f, tTop + 2f, tRight + 1.5f, tBot + 2f, rThumb, rThumb, shadowPaint)
        thumbPaint.shader = LinearGradient(
            0f, tTop, 0f, tBot,
            intArrayOf(RetroTheme.SLIDER_EQ_KNOB_TOP, RetroTheme.SLIDER_EQ_KNOB_MID, RetroTheme.SLIDER_EQ_KNOB_BOTTOM),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(tLeft, tTop, tRight, tBot, rThumb, rThumb, thumbPaint)
        thumbPaint.shader = null
        canvas.drawRoundRect(tLeft, tTop, tRight, tBot, rThumb, rThumb, borderPaint)

        slotPaint.color = RetroTheme.SLIDER_KNOB_SLOT
        slotPaint.strokeWidth = RetroTheme.dp(context, 2f)
        canvas.drawLine(tLeft + RetroTheme.dp(context, 2f), cy, tRight - RetroTheme.dp(context, 2f), cy, slotPaint)
    }
}
