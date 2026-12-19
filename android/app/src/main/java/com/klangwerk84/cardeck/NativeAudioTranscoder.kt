package com.klangwerk84.cardeck

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.StatFs
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Decodes .opus (and other Android-supported audio formats that older Rockchip WebViews
 * fail to demux natively) into seekable 16-bit PCM WAV files inside app cacheDir using:
 * 1) Android's MediaExtractor (including ID3v2 prefix stripping via MediaDataSource)
 * 2) Multi-decoder MediaCodec fallback (trying software c2.android / OMX.google decoders too)
 * 3) Custom Ogg/Opus page-and-packet demuxer fallback for files with oversized cover art
 *    or non-standard Ogg headers that Android's native MediaExtractor rejects.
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

    private fun openUriInputStream(context: Context, uri: Uri): InputStream? {
        if ((uri.scheme == "file" || uri.scheme == null) && !uri.path.isNullOrBlank()) {
            val f = File(uri.path!!)
            if (f.exists() && f.isFile) {
                return FileInputStream(f)
            }
        }
        return try {
            context.contentResolver.openInputStream(uri)
        } catch (_: Exception) {
            null
        }
    }

    private fun detectId3SkipOffset(context: Context, uri: Uri): Long {
        return try {
            val stream = openUriInputStream(context, uri) ?: return 0L
            stream.use { input ->
                val head = ByteArray(10)
                if (input.read(head) < 10) return 0L
                if (head[0] != 'I'.code.toByte() || head[1] != 'D'.code.toByte() || head[2] != '3'.code.toByte()) {
                    return 0L
                }
                val tagSize =
                    ((head[6].toInt() and 0x7f) shl 21) or
                        ((head[7].toInt() and 0x7f) shl 14) or
                        ((head[8].toInt() and 0x7f) shl 7) or
                        (head[9].toInt() and 0x7f)
                val baseOffset = 10L + tagSize.toLong()
                // Scan slightly further in case of zero padding before OggS
                var skipped = 10L
                while (skipped < baseOffset) {
                    val s = input.skip(baseOffset - skipped)
                    if (s > 0) skipped += s else if (input.read() < 0) break else skipped++
                }
                val probe = ByteArray(256)
                val n = input.read(probe)
                if (n > 4) {
                    for (i in 0 until n - 3) {
                        if (probe[i] == 'O'.code.toByte() && probe[i + 1] == 'g'.code.toByte() &&
                            probe[i + 2] == 'g'.code.toByte() && probe[i + 3] == 'S'.code.toByte()
                        ) {
                            return baseOffset + i.toLong()
                        }
                    }
                }
                baseOffset
            }
        } catch (_: Exception) {
            0L
        }
    }

    private fun findDecoderNamesForMime(mime: String): List<String> {
        val primary = mutableListOf<String>()
        val softwareFallback = mutableListOf<String>()
        try {
            val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            for (info in infos) {
                if (info.isEncoder) continue
                val supports = info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
                if (!supports) continue
                val lower = info.name.lowercase()
                if (lower.startsWith("c2.android.") || lower.startsWith("omx.google.")) {
                    softwareFallback.add(info.name)
                } else {
                    primary.add(info.name)
                }
            }
        } catch (_: Exception) {
        }
        return (softwareFallback + primary).distinct()
    }

    private fun decodeUriToWav(context: Context, uri: Uri, outFile: File): Boolean {
        val skipOffset = detectId3SkipOffset(context, uri)
        if (decodeViaMediaExtractor(context, uri, skipOffset, outFile)) {
            return true
        }
        if (outFile.exists()) outFile.delete()
        return decodeOggOpusViaCustomDemuxer(context, uri, skipOffset, outFile)
    }

    private fun decodeViaMediaExtractor(
        context: Context,
        uri: Uri,
        skipOffset: Long,
        outFile: File
    ): Boolean {
        var tempCopy: File? = null
        try {
            val sourceFile: File? = if ((uri.scheme == "file" || uri.scheme == null) && !uri.path.isNullOrBlank()) {
                File(uri.path!!).takeIf { it.exists() && it.isFile }
            } else {
                null
            }

            fun configureExtractor(): MediaExtractor? {
                val extractor = MediaExtractor()
                if (skipOffset > 0L && sourceFile != null) {
                    extractor.setDataSource(OffsetFileMediaDataSource(sourceFile, skipOffset))
                    return extractor
                }
                if (sourceFile != null) {
                    extractor.setDataSource(sourceFile.absolutePath)
                    return extractor
                }
                try {
                    if (skipOffset == 0L) {
                        extractor.setDataSource(context, uri, null)
                        return extractor
                    }
                } catch (_: Exception) {
                }
                if (skipOffset == 0L) {
                    try {
                        context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                            extractor.setDataSource(pfd.fileDescriptor)
                            return extractor
                        }
                    } catch (_: Exception) {
                    }
                }
                // Fallback for DocumentProviders without FileDescriptor or with ID3 offset
                val tmpIn = File.createTempFile("src_audio_", ".bin", context.cacheDir)
                tempCopy = tmpIn
                openUriInputStream(context, uri)?.use { input ->
                    FileOutputStream(tmpIn).use { output ->
                        val buf = ByteArray(32768)
                        while (true) {
                            val r = input.read(buf)
                            if (r <= 0) break
                            output.write(buf, 0, r)
                        }
                    }
                } ?: return null
                if (skipOffset > 0L) {
                    extractor.setDataSource(OffsetFileMediaDataSource(tmpIn, skipOffset))
                } else {
                    extractor.setDataSource(tmpIn.absolutePath)
                }
                return extractor
            }

            val probeExtractor = configureExtractor() ?: return false
            var audioTrackIdx = -1
            var trackFormat: MediaFormat? = null
            var mime = ""
            try {
                for (i in 0 until probeExtractor.trackCount) {
                    val fmt = probeExtractor.getTrackFormat(i)
                    val m = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                    if (m.startsWith("audio/")) {
                        audioTrackIdx = i
                        trackFormat = fmt
                        mime = m
                        break
                    }
                }
            } finally {
                try { probeExtractor.release() } catch (_: Exception) {}
            }

            if (audioTrackIdx < 0 || trackFormat == null || mime.isBlank()) return false

            val candidates = findDecoderNamesForMime(mime).ifEmpty { listOf("") }
            for (codecName in candidates) {
                if (outFile.exists()) outFile.delete()
                val extractor = configureExtractor() ?: break
                try {
                    extractor.selectTrack(audioTrackIdx)
                    val ok = runMediaCodecLoop(
                        codecName = codecName,
                        mime = mime,
                        trackFormat = extractor.getTrackFormat(audioTrackIdx),
                        outFile = outFile,
                        preSkipBytesToDrop = 0L,
                        feedInput = { inBuf ->
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                SampleChunk(-1, 0L)
                            } else {
                                val pts = extractor.sampleTime.coerceAtLeast(0L)
                                extractor.advance()
                                SampleChunk(sampleSize, pts)
                            }
                        }
                    )
                    if (ok) return true
                } catch (_: Exception) {
                } finally {
                    try { extractor.release() } catch (_: Exception) {}
                }
            }
            return false
        } catch (_: Exception) {
            return false
        } finally {
            try { tempCopy?.delete() } catch (_: Exception) {}
        }
    }

    private fun decodeOggOpusViaCustomDemuxer(
        context: Context,
        uri: Uri,
        skipOffset: Long,
        outFile: File
    ): Boolean {
        val stream = openUriInputStream(context, uri) ?: return false
        return stream.use { raw ->
            try {
                val buffered = BufferedInputStream(raw, 65536)
                if (skipOffset > 0L) {
                    var rem = skipOffset
                    while (rem > 0L) {
                        val s = buffered.skip(rem)
                        if (s > 0L) rem -= s else if (buffered.read() < 0) return false else rem--
                    }
                }
                val reader = OggPacketReader(buffered)
                val headPacket = reader.nextPacket() ?: return false
                if (headPacket.size < 19 ||
                    headPacket[0] != 'O'.code.toByte() || headPacket[1] != 'p'.code.toByte() ||
                    headPacket[2] != 'u'.code.toByte() || headPacket[3] != 's'.code.toByte() ||
                    headPacket[4] != 'H'.code.toByte() || headPacket[5] != 'e'.code.toByte() ||
                    headPacket[6] != 'a'.code.toByte() || headPacket[7] != 'd'.code.toByte()
                ) {
                    return false
                }

                val rawChannels = (headPacket[9].toInt() and 0xFF).coerceIn(1, 8)
                val outChannels = rawChannels.coerceIn(1, 2)
                val preSkipSamples = (headPacket[10].toInt() and 0xFF) or
                    ((headPacket[11].toInt() and 0xFF) shl 8)

                // Packet 2 is usually OpusTags (skip even if huge METADATA_BLOCK_PICTURE)
                val secondPacket = reader.nextPacket()
                var queuedFirstAudio: ByteArray? = null
                if (secondPacket != null) {
                    val isTags = secondPacket.size >= 8 &&
                        secondPacket[0] == 'O'.code.toByte() && secondPacket[1] == 'p'.code.toByte() &&
                        secondPacket[2] == 'u'.code.toByte() && secondPacket[3] == 's'.code.toByte() &&
                        secondPacket[4] == 'T'.code.toByte() && secondPacket[5] == 'a'.code.toByte() &&
                        secondPacket[6] == 'g'.code.toByte() && secondPacket[7] == 's'.code.toByte()
                    if (!isTags) {
                        queuedFirstAudio = secondPacket
                    }
                }

                val format = MediaFormat.createAudioFormat("audio/opus", 48000, rawChannels).apply {
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 65536)
                    setByteBuffer("csd-0", ByteBuffer.wrap(headPacket))
                    val preSkipNs = (preSkipSamples.toLong() * 1_000_000_000L) / 48000L
                    setByteBuffer(
                        "csd-1",
                        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(preSkipNs).apply { flip() }
                    )
                    setByteBuffer(
                        "csd-2",
                        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(80_000_000L).apply { flip() }
                    )
                }

                val preSkipBytes = preSkipSamples.toLong() * outChannels.toLong() * 2L
                var packetIndex = 0L
                val candidates = findDecoderNamesForMime("audio/opus").ifEmpty { listOf("") }
                val firstCodec = candidates.first()
                runMediaCodecLoop(
                    codecName = firstCodec,
                    mime = "audio/opus",
                    trackFormat = format,
                    outFile = outFile,
                    preSkipBytesToDrop = preSkipBytes,
                    feedInput = { inBuf ->
                        val pkt = if (queuedFirstAudio != null) {
                            val p = queuedFirstAudio
                            queuedFirstAudio = null
                            p
                        } else {
                            var next = reader.nextPacket()
                            while (next != null && next.isEmpty()) {
                                next = reader.nextPacket()
                            }
                            next
                        }
                        if (pkt == null) {
                            SampleChunk(-1, 0L)
                        } else {
                            val len = minOf(pkt.size, inBuf.remaining())
                            inBuf.put(pkt, 0, len)
                            val ptsUs = packetIndex * 20_000L
                            packetIndex++
                            SampleChunk(len, ptsUs)
                        }
                    }
                )
            } catch (_: Exception) {
                false
            }
        }
    }

    private data class SampleChunk(val size: Int, val ptsUs: Long)

    private fun runMediaCodecLoop(
        codecName: String,
        mime: String,
        trackFormat: MediaFormat,
        outFile: File,
        preSkipBytesToDrop: Long,
        feedInput: (ByteBuffer) -> SampleChunk
    ): Boolean {
        var codec: MediaCodec? = null
        var fos: FileOutputStream? = null
        var bos: BufferedOutputStream? = null

        try {
            var sampleRate = if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                48000
            }
            var rawChannels = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8)
            } else {
                2
            }
            var outChannels = rawChannels.coerceIn(1, 2)
            var pcmEncoding = if (trackFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                trackFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                AudioFormat.ENCODING_PCM_16BIT
            }

            codec = if (codecName.isNotBlank()) {
                MediaCodec.createByCodecName(codecName)
            } else {
                MediaCodec.createDecoderByType(mime)
            }
            codec.configure(trackFormat, null, null, 0)
            codec.start()

            fos = FileOutputStream(outFile)
            bos = BufferedOutputStream(fos, 65536)
            bos.write(ByteArray(44))

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var pcmBytesWritten = 0L
            var remainingPreSkip = preSkipBytesToDrop
            var scratch = ByteArray(32768)
            var idleCount = 0

            while (!outputDone) {
                var progressed = false
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIdx >= 0) {
                        progressed = true
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            val chunk = feedInput(inBuf)
                            if (chunk.size < 0) {
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, chunk.size, chunk.ptsUs, 0)
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, TIMEOUT_US)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        progressed = true
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            rawChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 8)
                            outChannels = rawChannels.coerceIn(1, 2)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            pcmEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    outIdx >= 0 -> {
                        progressed = true
                        val isConfig = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (bufferInfo.size > 0 && !isConfig) {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null) {
                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)

                                val convertedSize = convertToPcm16StereoIfNeeded(
                                    outBuf = outBuf,
                                    byteCount = bufferInfo.size,
                                    pcmEncoding = pcmEncoding,
                                    rawChannels = rawChannels,
                                    ensureScratch = { needed ->
                                        if (scratch.size < needed) scratch = ByteArray(needed)
                                        scratch
                                    }
                                )

                                if (convertedSize > 0) {
                                    if (remainingPreSkip > 0L) {
                                        if (remainingPreSkip >= convertedSize) {
                                            remainingPreSkip -= convertedSize
                                        } else {
                                            val skipNow = remainingPreSkip.toInt()
                                            remainingPreSkip = 0L
                                            val keep = convertedSize - skipNow
                                            bos.write(scratch, skipNow, keep)
                                            pcmBytesWritten += keep
                                        }
                                    } else {
                                        bos.write(scratch, 0, convertedSize)
                                        pcmBytesWritten += convertedSize
                                    }
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }

                if (progressed) {
                    idleCount = 0
                } else {
                    idleCount++
                    if (idleCount > 600) {
                        break
                    }
                }
            }

            bos.flush()
            bos.close()
            bos = null
            fos.close()
            fos = null

            if (pcmBytesWritten <= 0L) return false

            writeWavHeader(outFile, pcmBytesWritten, sampleRate, outChannels)
            return true
        } catch (_: Exception) {
            return false
        } finally {
            try { bos?.close() } catch (_: Exception) {}
            try { fos?.close() } catch (_: Exception) {}
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
        }
    }

    private inline fun convertToPcm16StereoIfNeeded(
        outBuf: ByteBuffer,
        byteCount: Int,
        pcmEncoding: Int,
        rawChannels: Int,
        ensureScratch: (Int) -> ByteArray
    ): Int {
        if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
            val totalFloats = byteCount / 4
            if (rawChannels <= 2) {
                val outLen = totalFloats * 2
                val dst = ensureScratch(outLen)
                val fb = outBuf.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                for (i in 0 until totalFloats) {
                    val s = (fb.get(i).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                    dst[i * 2] = (s.toInt() and 0xff).toByte()
                    dst[i * 2 + 1] = ((s.toInt() ushr 8) and 0xff).toByte()
                }
                return outLen
            } else {
                val frames = totalFloats / rawChannels
                val outLen = frames * 4
                val dst = ensureScratch(outLen)
                val fb = outBuf.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
                for (f in 0 until frames) {
                    val base = f * rawChannels
                    var sumL = 0f
                    var sumR = 0f
                    for (c in 0 until rawChannels) {
                        val v = fb.get(base + c)
                        if (c % 2 == 0) sumL += v else sumR += v
                    }
                    val scale = 1f / ((rawChannels + 1) / 2).toFloat()
                    val sL = ((sumL * scale).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                    val sR = ((sumR * scale).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                    val off = f * 4
                    dst[off] = (sL.toInt() and 0xff).toByte()
                    dst[off + 1] = ((sL.toInt() ushr 8) and 0xff).toByte()
                    dst[off + 2] = (sR.toInt() and 0xff).toByte()
                    dst[off + 3] = ((sR.toInt() ushr 8) and 0xff).toByte()
                }
                return outLen
            }
        }

        if (rawChannels <= 2) {
            val dst = ensureScratch(byteCount)
            outBuf.get(dst, 0, byteCount)
            return byteCount
        }

        // Downmix >2-channel PCM16 to stereo
        val totalShorts = byteCount / 2
        val frames = totalShorts / rawChannels
        val outLen = frames * 4
        val dst = ensureScratch(outLen)
        val sb = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val div = ((rawChannels + 1) / 2).coerceAtLeast(1)
        for (f in 0 until frames) {
            val base = f * rawChannels
            var sumL = 0
            var sumR = 0
            for (c in 0 until rawChannels) {
                val v = sb.get(base + c).toInt()
                if (c % 2 == 0) sumL += v else sumR += v
            }
            val sL = (sumL / div).coerceIn(-32768, 32767)
            val sR = (sumR / div).coerceIn(-32768, 32767)
            val off = f * 4
            dst[off] = (sL and 0xff).toByte()
            dst[off + 1] = ((sL ushr 8) and 0xff).toByte()
            dst[off + 2] = (sR and 0xff).toByte()
            dst[off + 3] = ((sR ushr 8) and 0xff).toByte()
        }
        return outLen
    }

    private fun writeWavHeader(file: File, pcmDataSize: Long, sampleRate: Int, channels: Int) {
        val byteRate = sampleRate * channels * 2
        val blockAlign = channels * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put('R'.code.toByte()); put('I'.code.toByte()); put('F'.code.toByte()); put('F'.code.toByte())
            putInt((36L + pcmDataSize).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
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
            putInt(pcmDataSize.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }.array()

        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0L)
            raf.write(header)
        }
    }

    private class OffsetFileMediaDataSource(
        private val file: File,
        private val offsetBytes: Long
    ) : MediaDataSource() {
        private val raf = RandomAccessFile(file, "r")
        private val totalLen = (file.length() - offsetBytes).coerceAtLeast(0L)

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= totalLen) return -1
            val toRead = minOf(size.toLong(), totalLen - position).toInt()
            synchronized(raf) {
                raf.seek(offsetBytes + position)
                return raf.read(buffer, offset, toRead)
            }
        }

        override fun getSize(): Long = totalLen

        override fun close() {
            raf.close()
        }
    }

    private class OggPacketReader(private val input: InputStream) {
        private val header = ByteArray(27)
        private val packetBuf = ByteArrayOutputStream(8192)
        private var segments = IntArray(0)
        private var segIndex = 0
        private var segCount = 0

        private fun readFully(buf: ByteArray, len: Int): Boolean {
            var off = 0
            while (off < len) {
                val r = input.read(buf, off, len - off)
                if (r <= 0) return false
                off += r
            }
            return true
        }

        private fun readNextPage(): Boolean {
            if (!readFully(header, 27)) return false
            if (header[0] != 'O'.code.toByte() || header[1] != 'g'.code.toByte() ||
                header[2] != 'g'.code.toByte() || header[3] != 'S'.code.toByte()
            ) {
                return false
            }
            segCount = header[26].toInt() and 0xFF
            if (segments.size < segCount) {
                segments = IntArray(segCount)
            }
            for (i in 0 until segCount) {
                val b = input.read()
                if (b < 0) return false
                segments[i] = b
            }
            segIndex = 0
            return true
        }

        fun nextPacket(): ByteArray? {
            packetBuf.reset()
            while (true) {
                while (segIndex >= segCount) {
                    if (!readNextPage()) {
                        return if (packetBuf.size() > 0) packetBuf.toByteArray() else null
                    }
                }
                val segLen = segments[segIndex++]
                if (segLen > 0) {
                    val tmp = ByteArray(segLen)
                    if (!readFully(tmp, segLen)) {
                        return if (packetBuf.size() > 0) packetBuf.toByteArray() else null
                    }
                    packetBuf.write(tmp, 0, segLen)
                }
                if (segLen < 255) {
                    return packetBuf.toByteArray()
                }
            }
        }
    }
}
