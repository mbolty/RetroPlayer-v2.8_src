package com.klangwerk84.cardeck.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import com.klangwerk84.cardeck.model.SynthProfile
import com.klangwerk84.cardeck.model.Track
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * Generador nativo en Kotlin de:
 * 1) Las 5 pistas musicales demo de sintetizador de los años 80 (archivos WAV cacheados).
 * 2) Los 5 efectos mecánicos de radiocasete (solenoide PLAY, muelle STOP, carga de cinta,
 *    zumbido de motor al buscar y clic táctil de botón) reproducidos con SoundPool a baja latencia.
 *
 * No utiliza WebAudio ni WebView: todo se genera en PCM nativo y se reproduce en <5 ms.
 */
object SynthAndFoleyGenerator {

    private const val SYNTH_CACHE_DIR = "synth_80s_v1"
    private const val FOLEY_CACHE_DIR = "foley_80s_v1"
    private const val SAMPLE_RATE_SYNTH = 22050
    private const val SAMPLE_RATE_FOLEY = 22050

    private val foleyExecutor = Executors.newSingleThreadExecutor()

    @Volatile
    private var soundPool: SoundPool? = null
    @Volatile
    private var soundPlayClunkId = 0
    @Volatile
    private var soundStopClackId = 0
    @Volatile
    private var soundInsertId = 0
    @Volatile
    private var soundSeekWhirId = 0
    @Volatile
    private var soundClickId = 0
    @Volatile
    private var foleyInitializing = false

    /**
     * Inicializa de forma asíncrona el SoundPool de efectos mecánicos de casete.
     * Genera los pequeños WAVs en caché solo la primera vez que se ejecuta la app.
     */
    fun warmUpFoley(context: Context) {
        if (soundPool != null || foleyInitializing) return
        foleyInitializing = true
        val appCtx = context.applicationContext
        foleyExecutor.execute {
            try {
                val dir = File(appCtx.cacheDir, FOLEY_CACHE_DIR).apply { mkdirs() }
                val fPlay = ensureFoleyWav(dir, "foley_play.wav") { buildPlayClunkSamples() }
                val fStop = ensureFoleyWav(dir, "foley_stop.wav") { buildStopClackSamples() }
                val fInsert = ensureFoleyWav(dir, "foley_insert.wav") { buildCassetteInsertSamples() }
                val fWhir = ensureFoleyWav(dir, "foley_seek.wav") { buildMotorSeekWhirSamples() }
                val fClick = ensureFoleyWav(dir, "foley_click.wav") { buildButtonClickSamples() }

                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()

                val pool = SoundPool.Builder()
                    .setMaxStreams(4)
                    .setAudioAttributes(attrs)
                    .build()

                soundPlayClunkId = pool.load(fPlay.absolutePath, 1)
                soundStopClackId = pool.load(fStop.absolutePath, 1)
                soundInsertId = pool.load(fInsert.absolutePath, 1)
                soundSeekWhirId = pool.load(fWhir.absolutePath, 1)
                soundClickId = pool.load(fClick.absolutePath, 1)
                soundPool = pool
            } catch (_: Exception) {
                foleyInitializing = false
            }
        }
    }

    fun releaseFoley() {
        try {
            soundPool?.release()
        } catch (_: Exception) {
        }
        soundPool = null
        foleyInitializing = false
    }

    fun playMechanicalPlayClunk(enabled: Boolean) {
        if (enabled && soundPlayClunkId != 0) {
            soundPool?.play(soundPlayClunkId, 0.72f, 0.72f, 1, 0, 1f)
        }
    }

    fun playMechanicalStopClack(enabled: Boolean) {
        if (enabled && soundStopClackId != 0) {
            soundPool?.play(soundStopClackId, 0.68f, 0.68f, 1, 0, 1f)
        }
    }

    fun playCassetteInsertSound(enabled: Boolean) {
        if (enabled && soundInsertId != 0) {
            soundPool?.play(soundInsertId, 0.70f, 0.70f, 1, 0, 1f)
        }
    }

    fun playMotorSeekWhir(enabled: Boolean) {
        if (enabled && soundSeekWhirId != 0) {
            soundPool?.play(soundSeekWhirId, 0.58f, 0.58f, 1, 0, 1f)
        }
    }

    fun playTactileButtonClick(enabled: Boolean) {
        if (enabled && soundClickId != 0) {
            soundPool?.play(soundClickId, 0.45f, 0.45f, 1, 0, 1f)
        }
    }

    // -------------------------------------------------------------------------
    // Síntesis de pistas demo de los años 80 (generación instantánea a WAV)
    // -------------------------------------------------------------------------

    /**
     * Devuelve el archivo WAV en caché correspondiente a una pista demo [Track].
     * Si aún no existe, sintetiza la música completa en estéreo en ~80-120 ms.
     */
    fun getOrCreateSynthTrackFile(context: Context, track: Track): File {
        val dir = File(context.cacheDir, SYNTH_CACHE_DIR).apply { mkdirs() }
        val safeName = track.id.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val outFile = File(dir, "$safeName.wav")
        if (outFile.exists() && outFile.length() > 1024L) {
            return outFile
        }

        val profile = track.synthProfile ?: SynthProfile(
            bpm = 116,
            rootMidi = 45,
            scale = intArrayOf(0, 2, 3, 5, 7, 8, 10),
            chords = arrayOf(
                intArrayOf(57, 60, 64),
                intArrayOf(53, 57, 60),
                intArrayOf(55, 59, 62),
                intArrayOf(52, 55, 59)
            ),
            style = "autobahn"
        )

        val sr = SAMPLE_RATE_SYNTH
        val beatDur = 60.0 / profile.bpm
        val barDur = beatDur * 4.0
        val numBars = 16
        val totalDur = (numBars * barDur).toInt().coerceAtLeast(10)
        val totalSamples = totalDur * sr

        val left = FloatArray(totalSamples)
        val right = FloatArray(totalSamples)

        val stepDur = beatDur / 4.0
        var noiseState = 1337L
        fun nextNoise(): Double {
            noiseState = (noiseState * 16807L) % 2147483647L
            return (noiseState / 2147483647.0) * 2.0 - 1.0
        }

        val delaySamplesL = (stepDur * 3.0 * sr).toInt()
        val delaySamplesR = (stepDur * 4.0 * sr).toInt()

        val arp = when (profile.style) {
            "citypop" -> intArrayOf(0, 1, 2, 3, 2, 1, 3, 2)
            "miami" -> intArrayOf(0, 0, 2, 1, 0, 2, 1, 2)
            "synthpop" -> intArrayOf(0, 2, 0, 2, 1, 2, 0, 2)
            "cruiser" -> intArrayOf(0, 1, 2, 1, 0, 2, 1, 0)
            else -> intArrayOf(0, 2, 1, 2, 0, 2, 3, 2)
        }

        var padFilterL = 0.0
        var padFilterR = 0.0
        var bassFilter = 0.0

        for (i in 0 until totalSamples) {
            val t = i.toDouble() / sr
            val barIdx = floor(t / barDur).toInt()
            val chord = profile.chords[barIdx % profile.chords.size]
            val barTime = t - barIdx * barDur
            val beatIdx = floor(barTime / beatDur).toInt()
            val beatTime = barTime - beatIdx * beatDur
            val stepIdx = floor(barTime / stepDur).toInt()
            val stepTime = barTime - stepIdx * stepDur

            // 1. Pad polifónico analógico tipo Roland Juno
            var padL = 0.0
            var padR = 0.0
            val padFadeIn = min(1.0, barTime / 0.08)
            val padFadeOut = min(1.0, (barDur - barTime) / 0.08)
            val padEnv = padFadeIn * padFadeOut * 0.16

            for (c in chord.indices) {
                val freq = midiToFreq(chord[c])
                val detune = 1.0 + if (c % 2 == 0) 0.0032 else -0.0028
                val phase1 = (t * freq) % 1.0
                val phase2 = (t * freq * detune) % 1.0
                val saw1 = phase1 * 2.0 - 1.0
                val saw2 = phase2 * 2.0 - 1.0
                if (c % 2 == 0) {
                    padL += saw1 * 0.7 + saw2 * 0.3
                    padR += saw2 * 0.7 + saw1 * 0.3
                } else {
                    padL += saw2 * 0.65 + saw1 * 0.35
                    padR += saw1 * 0.65 + saw2 * 0.35
                }
            }
            val padCutoff = 0.14 + 0.07 * sin(t * 0.6)
            padFilterL += padCutoff * (padL * padEnv - padFilterL)
            padFilterR += padCutoff * (padR * padEnv - padFilterR)

            // 2. Bajo sintético en corcheas de octava
            val eighthIdx = floor(barTime / (beatDur / 2.0)).toInt()
            val eighthTime = barTime - eighthIdx * (beatDur / 2.0)
            val bassRoot = chord[0] - 12
            val bassMidi = if (eighthIdx % 2 == 1 && profile.style != "miami") bassRoot + 12 else bassRoot
            val bassFreq = midiToFreq(bassMidi)
            val bassEnv = exp(-eighthTime * 7.5) * 0.36
            val bassSaw = ((t * bassFreq) % 1.0) * 2.0 - 1.0
            val bassSub = if (((t * bassFreq * 0.5) % 1.0) > 0.5) 0.45 else -0.45
            bassFilter += 0.24 * ((bassSaw + bassSub) * bassEnv - bassFilter)

            // 3. Arpegio estéreo con modulación PWM
            val noteInChord = chord[arp[stepIdx % arp.size] % chord.size] + 12
            val leadFreq = midiToFreq(noteInChord)
            val leadEnv = exp(-stepTime * 11.0) * if (barIdx >= 2) 0.22 else 0.12
            val pw = 0.35 + 0.15 * sin(t * 1.4)
            val leadOsc = if (((t * leadFreq) % 1.0) < pw) 1.0 else -1.0
            val pan = 0.5 + 0.38 * sin(stepIdx * 0.85)
            val leadL = leadOsc * leadEnv * (1.0 - pan * 0.55)
            val leadR = leadOsc * leadEnv * (0.45 + pan * 0.55)

            // 4. Caja de ritmos ochentera (Bombo, Caja Gated Reverb y Charles)
            var drumL = 0.0
            var drumR = 0.0
            val isKickBeat = if (profile.style == "miami") (beatIdx == 0 || beatIdx == 2) else true
            if (isKickBeat && beatTime < 0.18) {
                val kickFreq = 46.0 + 135.0 * exp(-beatTime * 34.0)
                val kickEnv = exp(-beatTime * 14.0) * 0.48
                val kick = sin(2.0 * PI * kickFreq * beatTime) * kickEnv
                drumL += kick
                drumR += kick
            }

            if ((beatIdx == 1 || beatIdx == 3) && beatTime < 0.22) {
                val snareBody = sin(2.0 * PI * 185.0 * beatTime) * exp(-beatTime * 22.0) * 0.24
                val gatedNoise = nextNoise() * if (beatTime < 0.12) 0.28 else exp(-(beatTime - 0.12) * 35.0) * 0.28
                drumL += snareBody + gatedNoise * 0.92
                drumR += snareBody + gatedNoise * 1.05
            }

            if (stepTime < 0.045) {
                val hat = nextNoise() * exp(-stepTime * 85.0) * if (stepIdx % 2 == 1) 0.11 else 0.05
                drumL += hat * 0.7
                drumR += hat * 1.1
            }

            val endFade = min(1.0, t / 0.25) * min(1.0, (totalDur - t) / 0.5)
            var mixL = (padFilterL + bassFilter + leadL + drumL) * endFade
            var mixR = (padFilterR + bassFilter + leadR + drumR) * endFade

            if (i > delaySamplesL) mixL += right[i - delaySamplesL] * 0.18
            if (i > delaySamplesR) mixR += left[i - delaySamplesR] * 0.16

            left[i] = tanh(mixL * 0.9).toFloat()
            right[i] = tanh(mixR * 0.9).toFloat()
        }

        val tmpFile = File(dir, "$safeName.tmp")
        writeStereoWavFile(tmpFile, left, right, sr)
        tmpFile.renameTo(outFile)
        return outFile
    }

    private fun midiToFreq(midi: Int): Double {
        return 440.0 * 2.0.pow((midi - 69) / 12.0)
    }

    // -------------------------------------------------------------------------
    // Síntesis de efectos mecánicos de casete (Foley en caché)
    // -------------------------------------------------------------------------

    private fun ensureFoleyWav(dir: File, name: String, generator: () -> FloatArray): File {
        val file = File(dir, name)
        if (file.exists() && file.length() > 44L) return file
        val mono = generator()
        val tmp = File(dir, "$name.tmp")
        writeMonoWavFile(tmp, mono, SAMPLE_RATE_FOLEY)
        tmp.renameTo(file)
        return file
    }

    private fun buildPlayClunkSamples(): FloatArray {
        val sr = SAMPLE_RATE_FOLEY
        val len = (sr * 0.23f).toInt()
        val out = FloatArray(len)
        var seed = 421L
        var bp = 0.0
        var lp = 0.0
        var phaseThump = 0.0
        var phaseMotor = 0.0
        for (i in 0 until len) {
            val t = i.toDouble() / sr
            seed = (seed * 16807L) % 2147483647L
            val noise = (seed / 2147483647.0) * 2.0 - 1.0

            // Golpe grave de solenoide del rodillo presor
            var sig = 0.0
            if (t < 0.08) {
                val freq = 145.0 * (42.0 / 145.0).pow((t / 0.065).coerceAtMost(1.0))
                phaseThump += freq / sr
                val tri = 1.0 - 4.0 * kotlin.math.abs((phaseThump % 1.0) - 0.5)
                val env = 0.45 * exp(-t * 58.0)
                sig += tri * env
            }
            // Chasquido plástico del pestillo
            if (t in 0.012..0.047) {
                val nt = t - 0.012
                bp = bp * 0.65 + noise * 0.35
                sig += bp * 0.35 * exp(-nt * 120.0)
            }
            // Arranque del motor DC del cabrestante
            if (t >= 0.015) {
                val mt = t - 0.015
                val mf = 85.0 + 80.0 * (mt / 0.18).coerceAtMost(1.0)
                phaseMotor += mf / sr
                val saw = (phaseMotor % 1.0) * 2.0 - 1.0
                lp += 0.12 * (saw - lp)
                val menv = min(1.0, mt / 0.04) * exp(-mt * 16.0) * 0.08
                sig += lp * menv
            }
            out[i] = sig.coerceIn(-0.95, 0.95).toFloat()
        }
        return out
    }

    private fun buildStopClackSamples(): FloatArray {
        val sr = SAMPLE_RATE_FOLEY
        val len = (sr * 0.08f).toInt()
        val out = FloatArray(len)
        var seed = 889L
        var hpPrev = 0.0
        var prevNoise = 0.0
        var phase = 0.0
        for (i in 0 until len) {
            val t = i.toDouble() / sr
            seed = (seed * 16807L) % 2147483647L
            val noise = (seed / 2147483647.0) * 2.0 - 1.0
            hpPrev = 0.72 * (hpPrev + noise - prevNoise)
            prevNoise = noise
            var sig = hpPrev * 0.38 * exp(-t * 95.0)
            if (t >= 0.01) {
                val bt = t - 0.01
                val f = 110.0 * (38.0 / 110.0).pow((bt / 0.05).coerceAtMost(1.0))
                phase += f / sr
                sig += sin(2.0 * PI * phase) * 0.28 * exp(-bt * 65.0)
            }
            out[i] = sig.coerceIn(-0.95, 0.95).toFloat()
        }
        return out
    }

    private fun buildCassetteInsertSamples(): FloatArray {
        val sr = SAMPLE_RATE_FOLEY
        val len = (sr * 0.24f).toInt()
        val out = FloatArray(len)
        var seed = 553L
        var lp = 0.0
        var phase = 0.0
        for (i in 0 until len) {
            val t = i.toDouble() / sr
            seed = (seed * 16807L) % 2147483647L
            val noise = (seed / 2147483647.0) * 2.0 - 1.0
            var sig = 0.0
            if (t < 0.14) {
                lp += 0.25 * (noise - lp)
                sig += lp * 0.18 * exp(-t * 18.0)
            }
            if (t >= 0.12) {
                val lt = t - 0.12
                val f = 170.0 * (48.0 / 170.0).pow((lt / 0.09).coerceAtMost(1.0))
                phase += f / sr
                val tri = 1.0 - 4.0 * kotlin.math.abs((phase % 1.0) - 0.5)
                sig += tri * 0.42 * exp(-lt * 42.0)
            }
            out[i] = sig.coerceIn(-0.95, 0.95).toFloat()
        }
        return out
    }

    private fun buildMotorSeekWhirSamples(): FloatArray {
        val sr = SAMPLE_RATE_FOLEY
        val len = (sr * 0.18f).toInt()
        val out = FloatArray(len)
        var seed = 771L
        var phase = 0.0
        var lp = 0.0
        for (i in 0 until len) {
            val t = i.toDouble() / sr
            seed = (seed * 16807L) % 2147483647L
            val noise = (seed / 2147483647.0) * 2.0 - 1.0
            var sig = 0.0
            if (t < 0.025) {
                sig += noise * 0.24 * exp(-t * 110.0)
            }
            if (t >= 0.015) {
                val mt = t - 0.015
                val f = if (mt < 0.075) 220.0 + 220.0 * (mt / 0.075) else 440.0 - 180.0 * ((mt - 0.075) / 0.07).coerceAtMost(1.0)
                phase += f / sr
                val saw = (phase % 1.0) * 2.0 - 1.0
                lp += 0.22 * (saw - lp)
                val env = min(1.0, mt / 0.025) * exp(-mt * 14.0) * 0.10
                sig += lp * env
            }
            out[i] = sig.coerceIn(-0.95, 0.95).toFloat()
        }
        return out
    }

    private fun buildButtonClickSamples(): FloatArray {
        val sr = SAMPLE_RATE_FOLEY
        val len = (sr * 0.020f).toInt()
        val out = FloatArray(len)
        var phase = 0.0
        for (i in 0 until len) {
            val t = i.toDouble() / sr
            val f = 1650.0 * (480.0 / 1650.0).pow((t / 0.014).coerceAtMost(1.0))
            phase += f / sr
            out[i] = (sin(2.0 * PI * phase) * 0.18 * exp(-t * 180.0)).toFloat()
        }
        return out
    }

    private fun writeStereoWavFile(file: File, left: FloatArray, right: FloatArray, sampleRate: Int) {
        val numFrames = min(left.size, right.size)
        val pcmBytes = numFrames * 4
        BufferedOutputStream(FileOutputStream(file), 65536).use { bos ->
            bos.write(buildWavHeader(pcmBytes, sampleRate, 2))
            val frameBuf = ByteArray(4096)
            var idx = 0
            for (i in 0 until numFrames) {
                val l = (left[i].coerceIn(-0.98f, 0.98f) * 32767f).toInt()
                val r = (right[i].coerceIn(-0.98f, 0.98f) * 32767f).toInt()
                frameBuf[idx++] = (l and 0xFF).toByte()
                frameBuf[idx++] = ((l ushr 8) and 0xFF).toByte()
                frameBuf[idx++] = (r and 0xFF).toByte()
                frameBuf[idx++] = ((r ushr 8) and 0xFF).toByte()
                if (idx >= frameBuf.size) {
                    bos.write(frameBuf, 0, idx)
                    idx = 0
                }
            }
            if (idx > 0) bos.write(frameBuf, 0, idx)
            bos.flush()
        }
    }

    private fun writeMonoWavFile(file: File, mono: FloatArray, sampleRate: Int) {
        val pcmBytes = mono.size * 2
        BufferedOutputStream(FileOutputStream(file), 16384).use { bos ->
            bos.write(buildWavHeader(pcmBytes, sampleRate, 1))
            val buf = ByteArray(mono.size * 2)
            for (i in mono.indices) {
                val s = (mono[i].coerceIn(-0.98f, 0.98f) * 32767f).toInt()
                buf[i * 2] = (s and 0xFF).toByte()
                buf[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
            }
            bos.write(buf)
            bos.flush()
        }
    }

    private fun buildWavHeader(pcmBytes: Int, sampleRate: Int, channels: Int): ByteArray {
        val byteRate = sampleRate * channels * 2
        val blockAlign = channels * 2
        return ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put('R'.code.toByte()); put('I'.code.toByte()); put('F'.code.toByte()); put('F'.code.toByte())
            putInt(36 + pcmBytes)
            put('W'.code.toByte()); put('A'.code.toByte()); put('V'.code.toByte()); put('E'.code.toByte())
            put('f'.code.toByte()); put('m'.code.toByte()); put('t'.code.toByte()); put(' '.code.toByte())
            putInt(16)
            putShort(1.toShort())
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(16.toShort())
            put('d'.code.toByte()); put('a'.code.toByte()); put('t'.code.toByte()); put('a'.code.toByte())
            putInt(pcmBytes)
        }.array()
    }
}
