package com.klangwerk84.cardeck.audio

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.klangwerk84.cardeck.model.AnalogEffectsState
import com.klangwerk84.cardeck.model.DeckCatalog
import com.klangwerk84.cardeck.model.StereoVuLevels
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Procesador DSP nativo en tiempo real conectado directamente dentro de ExoPlayer (AudioSink).
 *
 * Sustituye por completo a la antigua cadena WebAudioContext sin consumo de Chromium ni bloqueos:
 * 1) Ecualizador gráfico Biquad de 7 bandas (60Hz..15KHz) con suavizado sin clics.
 * 2) Saturación armónica magnética (curva cálida estilo cinta).
 * 3) Wow & Flutter mecánico del cabrestante (pequeño ring-buffer modulado por LFO de 1.8 Hz).
 * 4) Amplitud Estéreo (retardo Haas cruzado de 11 ms para efecto cabina años 80).
 * 5) Ruido sutil de cinta (CrO2 Hiss) filtrado paso banda.
 * 6) Medición real L/R sample-a-sample para los vúmetros analógicos IEC-60268 sin pedir
 *    permiso RECORD_AUDIO y sincronizada con la latencia del búfer de salida.
 */
@OptIn(UnstableApi::class)
class RetroDspAudioProcessor : BaseAudioProcessor() {

    private var currentSampleRate = 44100
    private var currentChannels = 2
    private var currentEncoding = C.ENCODING_PCM_16BIT

    // Estado del ecualizador y efectos (leídos desde hilo de audio, escritos desde UI)
    private val eqGainsDb = FloatArray(7) { 0f }
    @Volatile
    private var eqDirty = true

    @Volatile
    private var effects = AnalogEffectsState()

    @Volatile
    private var masterVolume = 0.85f
    @Volatile
    private var isMuted = false
    @Volatile
    private var isPlaybackRunning = false

    // Filtros Biquad independientes por canal (L=0, R=1) para cada una de las 7 bandas
    private val biquads = Array(2) { Array(7) { BiquadState() } }

    // Ring-buffer compartido para Wow & Flutter y Amplitud Estéreo Haas (hasta ~60 ms a 192kHz)
    private val delayCapacity = 16384
    private val delayBufL = FloatArray(delayCapacity)
    private val delayBufR = FloatArray(delayCapacity)
    private val wideBufL = FloatArray(delayCapacity)
    private var delayWritePos = 0
    private var flutterPhase = 0.0

    // Generador ligero de ruido rosa/cinta (CrO2 hiss)
    private var hissSeed = 918273L
    private var hissB0 = 0f
    private var hissB1 = 0f
    private var hissB2 = 0f
    private var hissBpPrevX = 0f
    private var hissBpPrevY = 0f

    // Búfer circular temporal para alinear las agujas de los vúmetros con la salida de altavoces
    private data class VuFrame(val timeMs: Long, val left: Float, val right: Float)
    private val vuHistoryLock = Any()
    private val vuHistory = ArrayDeque<VuFrame>(64)

    @Volatile
    private var latestRawLeftNorm = 0f
    @Volatile
    private var latestRawRightNorm = 0f
    @Volatile
    private var latestSampleTimeMs = 0L

    // Balística analógica suave de las agujas L/R (solo se actualiza desde el hilo UI a 60fps)
    private var lastVuUiUpdateMs = 0L
    private var smoothTargetL = 0f
    private var smoothTargetR = 0f
    private var needleL = 0f
    private var needleR = 0f
    private var peakHoldUntilL = 0L
    private var peakHoldUntilR = 0L

    fun setEqBands(bandsDb: FloatArray) {
        for (i in 0 until min(7, bandsDb.size)) {
            eqGainsDb[i] = bandsDb[i].coerceIn(-12f, 12f)
        }
        eqDirty = true
    }

    fun setEffects(next: AnalogEffectsState) {
        effects = next
    }

    fun setVolume(volume: Float, muted: Boolean) {
        masterVolume = volume.coerceIn(0f, 1f)
        isMuted = muted
    }

    fun setPlaybackRunning(running: Boolean) {
        isPlaybackRunning = running
        if (!running) {
            synchronized(vuHistoryLock) {
                vuHistory.clear()
            }
            latestRawLeftNorm = 0f
            latestRawRightNorm = 0f
        }
    }

    // -------------------------------------------------------------------------
    // Ciclo de vida BaseAudioProcessor (ExoPlayer Media3)
    // -------------------------------------------------------------------------

    @Throws(AudioProcessor.UnhandledAudioFormatException::class)
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        currentSampleRate = inputAudioFormat.sampleRate.coerceAtLeast(8000)
        currentChannels = inputAudioFormat.channelCount.coerceIn(1, 8)
        currentEncoding = inputAudioFormat.encoding
        eqDirty = true
        resetDspState()
        return inputAudioFormat
    }

    override fun onFlush() {
        resetDspState()
        synchronized(vuHistoryLock) {
            vuHistory.clear()
        }
    }

    override fun onReset() {
        resetDspState()
        synchronized(vuHistoryLock) {
            vuHistory.clear()
        }
    }

    private fun resetDspState() {
        for (ch in 0 until 2) {
            for (b in 0 until 7) {
                biquads[ch][b].resetFilterMemory()
            }
        }
        delayBufL.fill(0f)
        delayBufR.fill(0f)
        wideBufL.fill(0f)
        delayWritePos = 0
        hissB0 = 0f
        hissB1 = 0f
        hissB2 = 0f
        hissBpPrevX = 0f
        hissBpPrevY = 0f
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        if (eqDirty) {
            recomputeEqCoefficients()
            eqDirty = false
        }

        val isFloat = currentEncoding == C.ENCODING_PCM_FLOAT
        val bytesPerSample = if (isFloat) 4 else 2
        val frameBytes = bytesPerSample * currentChannels
        val numFrames = remaining / frameBytes
        if (numFrames <= 0) return
        val bytesToConsume = numFrames * frameBytes

        val out = replaceOutputBuffer(bytesToConsume)
        out.order(ByteOrder.LITTLE_ENDIAN)

        val fx = effects
        val satAmt = fx.saturation.coerceIn(0f, 1f)
        val satK = satAmt * 6.5f
        val satWet = satAmt * 0.65f
        val satDry = 1f - satAmt * 0.35f

        val flutterAmt = fx.flutter.coerceIn(0f, 1f)
        val useFlutter = flutterAmt > 0.02f
        val baseDelaySamples = 0.014f * currentSampleRate
        val flutterDepthSamples = flutterAmt * 0.0020f * currentSampleRate
        val lfoStep = (2.0 * PI * 1.8) / currentSampleRate

        val wideAmt = fx.stereoWide.coerceIn(0f, 1f)
        val wideDelaySamples = (0.011f * currentSampleRate).toInt().coerceIn(1, delayCapacity - 2)
        val wideMix = wideAmt * 0.32f

        val hissLevel = if (fx.hiss > 0.02f) fx.hiss * 0.028f else 0f
        val mask = delayCapacity - 1

        var sumSqL = 0.0
        var sumSqR = 0.0
        var peakL = 0f
        var peakR = 0f
        var frameCount = 0

        val inOrder = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)

        for (f in 0 until numFrames) {
            var sL: Float
            var sR: Float

            if (isFloat) {
                sL = inOrder.getFloat()
                sR = if (currentChannels >= 2) inOrder.getFloat() else sL
                for (extra in 2 until currentChannels) {
                    inOrder.getFloat()
                }
            } else {
                sL = inOrder.getShort() / 32768f
                sR = if (currentChannels >= 2) inOrder.getShort() / 32768f else sL
                for (extra in 2 until currentChannels) {
                    inOrder.getShort()
                }
            }

            // 1. Cadena EQ de 7 bandas
            val chL = biquads[0]
            val chR = biquads[1]
            for (b in 0 until 7) {
                val band = chL[b]
                if (!band.isBypass) {
                    sL = band.process(sL)
                    sR = chR[b].process(sR)
                }
            }

            // 2. Saturación armónica de cinta (dry/wet paralelo sin sobrecarga CPU)
            if (satAmt > 0.02f) {
                val wetL = tanh((sL * (1f + satK * 0.45f)).toDouble()).toFloat()
                val wetR = tanh((sR * (1f + satK * 0.45f)).toDouble()).toFloat()
                sL = sL * satDry + wetL * satWet
                sR = sR * satDry + wetR * satWet
            }

            // 3. Wow & Flutter (oscilación suave del motor del cabrestante)
            delayBufL[delayWritePos] = sL
            delayBufR[delayWritePos] = sR
            if (useFlutter) {
                flutterPhase += lfoStep
                if (flutterPhase > 2.0 * PI) flutterPhase -= 2.0 * PI
                val d = baseDelaySamples + sin(flutterPhase).toFloat() * flutterDepthSamples
                val dInt = d.toInt()
                val frac = d - dInt
                val idx0 = (delayWritePos - dInt) and mask
                val idx1 = (delayWritePos - dInt - 1) and mask
                sL = delayBufL[idx0] * (1f - frac) + delayBufL[idx1] * frac
                sR = delayBufR[idx0] * (1f - frac) + delayBufR[idx1] * frac
            }

            // 4. Amplitud estéreo Haas de cabina
            wideBufL[delayWritePos] = sL
            if (wideMix > 0.005f) {
                val wIdx = (delayWritePos - wideDelaySamples) and mask
                sR = (sR + wideBufL[wIdx] * wideMix).coerceIn(-1f, 1f)
            }
            delayWritePos = (delayWritePos + 1) and mask

            // 5. Medición PRE-fader para que los vúmetros respondan según música + volumen suavizado
            val aL = abs(sL)
            val aR = abs(sR)
            sumSqL += sL * sL
            sumSqR += sR * sR
            if (aL > peakL) peakL = aL
            if (aR > peakR) peakR = aR
            frameCount++

            // 6. Ruido de cinta (CrO2 hiss) si está activo
            if (hissLevel > 0f) {
                hissSeed = (hissSeed * 16807L) % 2147483647L
                val white = ((hissSeed / 2147483647f) * 2f - 1f)
                hissB0 = 0.997f * hissB0 + white * 0.029f
                hissB1 = 0.985f * hissB1 + white * 0.032f
                hissB2 = 0.950f * hissB2 + white * 0.048f
                val pink = (hissB0 + hissB1 + hissB2 + white * 0.06f) * 0.25f
                val hp = 0.68f * (hissBpPrevY + pink - hissBpPrevX)
                hissBpPrevX = pink
                hissBpPrevY = hp
                val h = hp * hissLevel
                sL += h
                sR -= h * 0.85f
            }

            // Limitar suavemente al rango PCM [-1, 1]
            val outL = sL.coerceIn(-0.995f, 0.995f)
            val outR = sR.coerceIn(-0.995f, 0.995f)

            if (isFloat) {
                out.putFloat(outL)
                if (currentChannels >= 2) out.putFloat(outR)
                for (extra in 2 until currentChannels) {
                    out.putFloat(0f)
                }
            } else {
                val iL = (outL * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                val iR = (outR * 32767f).toInt().coerceIn(-32768, 32767).toShort()
                out.putShort(iL)
                if (currentChannels >= 2) out.putShort(iR)
                for (extra in 2 until currentChannels) {
                    out.putShort(0)
                }
            }
        }

        // Registrar energía RMS/Pico para los vúmetros analógicos
        if (frameCount > 0) {
            val rmsL = sqrt(sumSqL / frameCount).toFloat()
            val rmsR = sqrt(sumSqR / frameCount).toFloat()
            val driveL = rmsL * 0.88f + peakL * 0.12f
            val driveR = rmsR * 0.88f + peakR * 0.12f

            // Escalado suave con el volumen de cabina (evita que esté siempre al máximo en volumen bajo)
            val volScale = if (isMuted || masterVolume <= 0.01f) 0f else {
                0.22f + 0.78f * masterVolume.toDouble().pow(0.75).toFloat()
            }
            val levelL = driveL * volScale
            val levelR = driveR * volScale

            // Calibración 0 VU = -11.5 dBFS RMS para música moderna
            val vuDbL = (20.0 * log10(max(1e-5f, levelL).toDouble()) + 11.5).toFloat()
            val vuDbR = (20.0 * log10(max(1e-5f, levelR).toDouble()) + 11.5).toFloat()
            val normL = mapVuDbToDialNorm(vuDbL)
            val normR = mapVuDbToDialNorm(vuDbR)
            val nowMs = SystemClock.elapsedRealtime()

            latestRawLeftNorm = normL
            latestRawRightNorm = normR
            latestSampleTimeMs = nowMs

            synchronized(vuHistoryLock) {
                vuHistory.addLast(VuFrame(nowMs, normL, normR))
                while (vuHistory.size > 48) {
                    vuHistory.removeFirst()
                }
            }
        }

        out.flip()
        inputBuffer.position(inputBuffer.position() + bytesToConsume)
    }

    /**
     * Calcula los ángulos normalizados [0f..1f] para las agujas L/R con amortiguamiento
     * crítico IEC-60268 y compensación del retardo del búfer AudioTrack (~85 ms).
     */
    fun sampleSmoothedVuLevels(): StereoVuLevels {
        val now = SystemClock.elapsedRealtime()
        val dt = if (lastVuUiUpdateMs > 0L) {
            ((now - lastVuUiUpdateMs) / 1000f).coerceIn(0.004f, 0.05f)
        } else {
            0.016f
        }
        lastVuUiUpdateMs = now

        if (!isPlaybackRunning || isMuted || masterVolume <= 0.01f) {
            val decay = exp(-9.5 * dt).toFloat()
            smoothTargetL *= decay
            smoothTargetR *= decay
            val follow = 1f - exp(-10f * dt)
            needleL += (smoothTargetL - needleL) * follow
            needleR += (smoothTargetR - needleR) * follow
            if (needleL < 0.002f) needleL = 0f
            if (needleR < 0.002f) needleR = 0f
            return StereoVuLevels(needleL, needleR, leftPeak = false, rightPeak = false)
        }

        // Compensación del búfer de salida AudioTrack (~85 ms) para que la aguja vaya exacta al ritmo
        val targetTime = now - 85L
        var targetL = latestRawLeftNorm
        var targetR = latestRawRightNorm
        synchronized(vuHistoryLock) {
            while (vuHistory.size > 2 && vuHistory[1].timeMs <= targetTime) {
                vuHistory.removeFirst()
            }
            val frame = vuHistory.firstOrNull()
            if (frame != null) {
                targetL = frame.left
                targetR = frame.right
            }
        }

        val riseRate = 11.5f
        val fallRate = 6.2f
        val aL = 1f - exp(-(if (targetL > smoothTargetL) riseRate else fallRate) * dt)
        val aR = 1f - exp(-(if (targetR > smoothTargetR) riseRate else fallRate) * dt)
        smoothTargetL += (targetL - smoothTargetL) * aL
        smoothTargetR += (targetR - smoothTargetR) * aR

        val coilFollow = 1f - exp(-15.5f * dt)
        needleL += (smoothTargetL - needleL) * coilFollow
        needleR += (smoothTargetR - needleR) * coilFollow

        // Si el flujo quedó en silencio (p.ej. pausa transitoria), decae suavemente
        if (now - latestSampleTimeMs > 300L) {
            smoothTargetL *= 0.90f
            smoothTargetR *= 0.90f
        }

        if (needleL >= 0.72f) peakHoldUntilL = now + 140L
        if (needleR >= 0.72f) peakHoldUntilR = now + 140L

        return StereoVuLevels(
            leftNorm = needleL.coerceIn(0f, 1f),
            rightNorm = needleR.coerceIn(0f, 1f),
            leftPeak = now < peakHoldUntilL,
            rightPeak = now < peakHoldUntilR
        )
    }

    private fun mapVuDbToDialNorm(vuDb: Float): Float {
        return when {
            vuDb <= -22f -> 0f
            vuDb <= -20f -> ((vuDb + 22f) / 2f) * 0.02f
            vuDb <= -10f -> 0.02f + ((vuDb + 20f) / 10f) * 0.13f
            vuDb <= -7f -> 0.15f + ((vuDb + 10f) / 3f) * 0.12f
            vuDb <= -5f -> 0.27f + ((vuDb + 7f) / 2f) * 0.12f
            vuDb <= -3f -> 0.39f + ((vuDb + 5f) / 2f) * 0.125f
            vuDb <= 0f -> 0.515f + ((vuDb + 3f) / 3f) * 0.125f
            vuDb <= 3f -> 0.64f + (vuDb / 3f) * 0.36f
            else -> 1.0f
        }
    }

    /**
     * Calcula los coeficientes Biquad de las 7 bandas según Audio EQ Cookbook.
     */
    private fun recomputeEqCoefficients() {
        val sr = currentSampleRate.toDouble()
        for (i in 0 until 7) {
            val spec = DeckCatalog.EQ_FREQUENCIES[i]
            val gainDb = eqGainsDb[i].toDouble()
            val fc = spec.hz.toDouble().coerceAtMost(sr * 0.45)

            if (abs(gainDb) < 0.05) {
                biquads[0][i].setBypass()
                biquads[1][i].setBypass()
                continue
            }

            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * fc / sr
            val cosW0 = cos(w0)
            val sinW0 = sin(w0)

            var b0 = 1.0
            var b1 = 0.0
            var b2 = 0.0
            var a0 = 1.0
            var a1 = 0.0
            var a2 = 0.0

            when (i) {
                0 -> {
                    // Low-Shelf (60 Hz)
                    val s = 0.7
                    val alpha = sinW0 / 2.0 * sqrt((a + 1.0 / a) * (1.0 / s - 1.0) + 2.0)
                    val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                    b0 = a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)
                    b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)
                    b2 = a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)
                    a0 = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
                    a1 = -2.0 * ((a - 1.0) + (a + 1.0) * cosW0)
                    a2 = (a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha
                }
                6 -> {
                    // High-Shelf (15 KHz)
                    val s = 0.7
                    val alpha = sinW0 / 2.0 * sqrt((a + 1.0 / a) * (1.0 / s - 1.0) + 2.0)
                    val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
                    b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)
                    b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)
                    b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)
                    a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
                    a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0)
                    a2 = (a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha
                }
                else -> {
                    // Peaking EQ (Q = 1.4)
                    val q = 1.4
                    val alpha = sinW0 / (2.0 * q)
                    b0 = 1.0 + alpha * a
                    b1 = -2.0 * cosW0
                    b2 = 1.0 - alpha * a
                    a0 = 1.0 + alpha / a
                    a1 = -2.0 * cosW0
                    a2 = 1.0 - alpha / a
                }
            }

            val invA0 = 1.0 / a0
            val nb0 = (b0 * invA0).toFloat()
            val nb1 = (b1 * invA0).toFloat()
            val nb2 = (b2 * invA0).toFloat()
            val na1 = (a1 * invA0).toFloat()
            val na2 = (a2 * invA0).toFloat()
            biquads[0][i].setCoefficients(nb0, nb1, nb2, na1, na2)
            biquads[1][i].setCoefficients(nb0, nb1, nb2, na1, na2)
        }
    }

    private class BiquadState {
        @Volatile
        var isBypass = true
        private var b0 = 1f
        private var b1 = 0f
        private var b2 = 0f
        private var a1 = 0f
        private var a2 = 0f
        private var z1 = 0f
        private var z2 = 0f

        fun setBypass() {
            isBypass = true
        }

        fun setCoefficients(b0: Float, b1: Float, b2: Float, a1: Float, a2: Float) {
            this.b0 = b0
            this.b1 = b1
            this.b2 = b2
            this.a1 = a1
            this.a2 = a2
            isBypass = false
        }

        fun resetFilterMemory() {
            z1 = 0f
            z2 = 0f
        }

        fun process(x: Float): Float {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
    }
}
