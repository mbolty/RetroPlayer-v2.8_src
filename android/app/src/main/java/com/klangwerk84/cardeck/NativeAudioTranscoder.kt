package com.klangwerk84.cardeck

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.StatFs
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Decodes .opus (and other Android-supported audio formats that older Rockchip WebViews
 * fail to demux natively) into seekable 16-bit PCM WAV files inside app cacheDir using
 * Android's built-in MediaExtractor + MediaCodec.
 */
object NativeAudioTranscoder {

    private const val CACHE_SUBDIR = "decoded_audio"
    private const val MAX_CACHE_BYTES = 140L * 1024L * 1024L
    private const val TIMEOUT_US = 10_000L

    private val activeLocks = ConcurrentHashMap<String, Any>()

    fun ensureWavFile(context: Context, uri: Uri): File? {
        val key = UUID.nameUUIDFromBytes(uri.toString().toByteArray()).toString().replace("-", "")
        val lock = activeLocks.computeIfAbsent(key) { Any() }

        synchronized(lock) {
            val dir = File(context.cacheDir, CACHE_SUBDIR).apply { mkdirs() }
            val wavFile = File(dir, "$key.wav")
            if (wavFile.exists() && wavFile.length() > 44L) {
                wavFile.setLastModified(System.currentTimeMillis())
                return wavFile
            }

            val canContinue = pruneCacheIfNeeded(dir)
            if (!canContinue) return null

            val tmpFile = File(dir, "$key.wav.tmp")
            if (tmpFile.exists()) tmpFile.delete()

            val ok = decodeUriToWav(context, uri, tmpFile)
            if (ok && tmpFile.exists() && tmpFile.length() > 44L) {
                if (wavFile.exists()) wavFile.delete()
                if (tmpFile.renameTo(wavFile)) {
                    return wavFile
                }
                return tmpFile
            } else {
                tmpFile.delete()
                return null
            }
        }
    }

    private fun computeCacheLimitBytes(availableBytes: Long): Long {
        return when {
            availableBytes < 120L * 1024L * 1024L -> 0L
            availableBytes < 300L * 1024L * 1024L -> 55L * 1024L * 1024L
            availableBytes < 700L * 1024L * 1024L -> 95L * 1024L * 1024L
            else -> MAX_CACHE_BYTES
        }
    }

    private fun pruneCacheIfNeeded(dir: File): Boolean {
        return try {
            val availableBefore = StatFs(dir.absolutePath).availableBytes
            val limitBytes = computeCacheLimitBytes(availableBefore)
            val files = dir.listFiles { f -> f.isFile && (f.name.endsWith(".wav") || f.name.endsWith(".tmp")) }
                ?: emptyArray()

            var total = files.sumOf { it.length() }
            if (total > limitBytes) {
                val targetBytes = (limitBytes * 0.75).toLong()
                val sortedOldestFirst = files.sortedBy { it.lastModified() }
                for (f in sortedOldestFirst) {
                    val len = f.length()
                    if (f.delete()) {
                        total -= len
                    }
                    if (total <= targetBytes) break
                }
            }

            val availableAfter = StatFs(dir.absolutePath).availableBytes
            availableAfter >= 12L * 1024L * 1024L
        } catch (_: Exception) {
            true
        }
    }

    private fun decodeUriToWav(context: Context, uri: Uri, outFile: File): Boolean {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var fos: FileOutputStream? = null
        var bos: BufferedOutputStream? = null

        try {
            var dataSourceSet = false
            if ((uri.scheme == "file" || uri.scheme == null) && !uri.path.isNullOrBlank()) {
                val f = File(uri.path!!)
                if (f.exists() && f.isFile) {
                    extractor.setDataSource(f.absolutePath)
                    dataSourceSet = true
                }
            }
            if (!dataSourceSet) {
                try {
                    extractor.setDataSource(context, uri, null)
                    dataSourceSet = true
                } catch (_: Exception) {
                    context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                        extractor.setDataSource(pfd.fileDescriptor)
                        dataSourceSet = true
                    }
                }
            }
            if (!dataSourceSet) return false

            var audioTrackIdx = -1
            var trackFormat: MediaFormat? = null
            var mime = ""
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val m = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (m.startsWith("audio/")) {
                    audioTrackIdx = i
                    trackFormat = fmt
                    mime = m
                    break
                }
            }
            if (audioTrackIdx < 0 || trackFormat == null || mime.isBlank()) return false

            extractor.selectTrack(audioTrackIdx)

            var sampleRate = if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                48000
            }
            var channels = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
            } else {
                2
            }
            var pcmEncoding = if (trackFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                trackFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                AudioFormat.ENCODING_PCM_16BIT
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(trackFormat, null, null, 0)
            codec.start()

            fos = FileOutputStream(outFile)
            bos = BufferedOutputStream(fos, 65536)
            // Reserve 44 bytes for RIFF/WAVE header
            bos.write(ByteArray(44))

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var pcmBytesWritten = 0L
            var scratch = ByteArray(16384)

            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    sampleSize,
                                    extractor.sampleTime,
                                    0
                                )
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    outIdx >= 0 -> {
                        if (bufferInfo.size > 0) {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)

                                if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                    val floatCount = bufferInfo.size / 4
                                    val pcm16Count = floatCount * 2
                                    if (scratch.size < pcm16Count) {
                                        scratch = ByteArray(pcm16Count)
                                    }
                                    val fb = outBuf.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                                    for (i in 0 until floatCount) {
                                        val sample = (fb.get(i).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                                        scratch[i * 2] = (sample.toInt() and 0xff).toByte()
                                        scratch[i * 2 + 1] = ((sample.toInt() ushr 8) and 0xff).toByte()
                                    }
                                    bos.write(scratch, 0, pcm16Count)
                                    pcmBytesWritten += pcm16Count
                                } else {
                                    if (scratch.size < bufferInfo.size) {
                                        scratch = ByteArray(bufferInfo.size)
                                    }
                                    outBuf.get(scratch, 0, bufferInfo.size)
                                    bos.write(scratch, 0, bufferInfo.size)
                                    pcmBytesWritten += bufferInfo.size
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            bos.flush()
            bos.close()
            bos = null
            fos.close()
            fos = null

            if (pcmBytesWritten <= 0L) return false

            writeWavHeader(outFile, pcmBytesWritten, sampleRate, channels)
            return true
        } catch (_: Exception) {
            return false
        } finally {
            try { bos?.close() } catch (_: Exception) {}
            try { fos?.close() } catch (_: Exception) {}
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    private fun writeWavHeader(file: File, pcmDataSize: Long, sampleRate: Int, channels: Int) {
        val byteRate = sampleRate * channels * 2
        val blockAlign = channels * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put('R'.code.toByte()); put('I'.code.toByte()); put('F'.code.toByte()); put('F'.code.toByte())
            putInt((36L + pcmDataSize).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            put('W'.code.toByte()); put('A'.code.toByte()); put('V'.code.toByte()); put('E'.code.toByte())
            put('f'.code.toByte()); put('m'.code.toByte()); put('t'.code.toByte()); put(' '.code.toByte())
            putInt(16) // PCM fmt chunk size
            putShort(1.toShort()) // PCM = 1
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(16.toShort()) // bits per sample
            put('d'.code.toByte()); put('a'.code.toByte()); put('t'.code.toByte()); put('a'.code.toByte())
            putInt(pcmDataSize.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }.array()

        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0L)
            raf.write(header)
        }
    }
}
