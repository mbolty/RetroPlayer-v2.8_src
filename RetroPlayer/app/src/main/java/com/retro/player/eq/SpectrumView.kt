package com.retro.player.eq

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import com.retro.player.R
import kotlin.math.max

/** Lightweight ten-band display. Frames are scheduled only while playback is active. */
class SpectrumView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    companion object {
        private const val NUM_BANDS = 10
        private const val GRAVITY = 0.055f
        private const val PEAK_GRAVITY = 0.018f
    }

    enum class Mode { PLAYING, PAUSED, IDLE }

    private val levels = FloatArray(NUM_BANDS)
    private val peaks = FloatArray(NUM_BANDS)
    private var mode = Mode.IDLE
    private var lastFrameNanos = 0L

    private val bandColors = intArrayOf(
        context.getColor(R.color.cyan_bright), context.getColor(R.color.cyan_bright),
        context.getColor(R.color.cyan_bright), context.getColor(R.color.cyan_glow),
        context.getColor(R.color.cyan_glow), context.getColor(R.color.cyan_glow),
        context.getColor(R.color.cyan_glow), context.getColor(R.color.chrome_light),
        context.getColor(R.color.chrome_light), context.getColor(R.color.chrome_light)
    )
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val peakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = context.getColor(R.color.chrome_light)
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density
        color = context.getColor(R.color.chrome_dark)
    }

    fun setPlaying(playing: Boolean) = setMode(if (playing) Mode.PLAYING else Mode.PAUSED)

    fun setMode(newMode: Mode) {
        if (mode == newMode) return
        mode = newMode
        if (newMode == Mode.IDLE) {
            levels.fill(0f)
            peaks.fill(0f)
        }
        lastFrameNanos = 0L
        invalidate()
    }

    /** Receives a normalized amplitude from the audio visualizer callback. */
    fun pulse(level: Float) {
        if (level < 0f) {
            setMode(Mode.IDLE)
            return
        }
        if (mode != Mode.PLAYING) mode = Mode.PLAYING
        val amplitude = level.coerceIn(0f, 1f)
        for (i in 0 until NUM_BANDS) {
            // Slightly different response per band, without random-number generation.
            val weight = 1f - (i * 0.045f)
            levels[i] = max(levels[i], amplitude * weight)
        }
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        for (line in 1..3) {
            val y = h * line / 4f
            canvas.drawLine(0f, y, w, y, gridPaint)
        }

        val gap = 4f * resources.displayMetrics.density
        val barWidth = ((w - gap * (NUM_BANDS - 1)) / NUM_BANDS).coerceAtLeast(1f)
        for (i in 0 until NUM_BANDS) {
            val left = i * (barWidth + gap) + 1f
            val right = left + barWidth - 2f
            val top = h - (levels[i] * h).coerceIn(0f, h)
            barPaint.color = bandColors[i]
            canvas.drawRect(left, top, right, h, barPaint)
            if (peaks[i] > 0f) {
                val peakY = h - peaks[i] * h
                canvas.drawRect(left, peakY - 1f, right, peakY + 1f, peakPaint)
            }
        }

        if (mode == Mode.PLAYING) {
            val now = System.nanoTime()
            val dt = if (lastFrameNanos == 0L) 0.05f
                else ((now - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.1f)
            lastFrameNanos = now
            for (i in 0 until NUM_BANDS) {
                levels[i] = max(0f, levels[i] - GRAVITY * (dt / 0.05f))
                peaks[i] = if (levels[i] > peaks[i]) levels[i]
                    else max(0f, peaks[i] - PEAK_GRAVITY * (dt / 0.05f))
            }
            postInvalidateOnAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        lastFrameNanos = 0L
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(0),
            MeasureSpec.getSize(heightMeasureSpec).coerceAtLeast(0)
        )
    }
}
