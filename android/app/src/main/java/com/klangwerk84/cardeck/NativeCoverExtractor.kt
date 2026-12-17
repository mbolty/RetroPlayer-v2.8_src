package com.klangwerk84.cardeck

import android.content.Context
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Fast, low-memory binary embedded artwork extractor for Android local audio files.
 * Handles M4A/MP4 (moov/covr even at EOF), FLAC (PICTURE block), OGG/OPUS (OpusTags/vorbis
 * METADATA_BLOCK_PICTURE & COVERART), MP3/WAV (ID3v2 APIC/PIC), plus album folder artwork fallback.
 */
object NativeCoverExtractor {

    private val FOLDER_ART_NAMES = listOf(
        "cover.jpg", "cover.jpeg", "cover.png", "cover.webp",
        "folder.jpg", "folder.jpeg", "folder.png",
        "front.jpg", "front.jpeg", "front.png",
        "album.jpg", "albumart.jpg", "artwork.jpg"
    )

    private val GENERIC_PARENT_NAMES = setOf(
        "0", "sdcard", "music", "download", "downloads", "podcasts",
        "audiobooks", "recordings", "storage", "emulated"
    )

    fun extractCoverBytes(context: Context, uri: Uri): ByteArray? {
        try {
            if ((uri.scheme == "file" || uri.scheme == null) && !uri.path.isNullOrBlank()) {
                val file = File(uri.path!!)
                if (file.exists() && file.isFile) {
                    FileInputStream(file).use { fis ->
                        val fromTag = extractFromChannel(fis.channel, file.length())
                        if (fromTag != null && fromTag.size >= 16) return fromTag
                    }
                    findFolderArtwork(file)?.let { return it }
                    return null
                }
            }

            if (uri.scheme == "content") {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    FileInputStream(pfd.fileDescriptor).use { fis ->
                        val ch = fis.channel
                        val size = try { ch.size() } catch (_: Exception) { -1L }
                        val fromTag = extractFromChannel(ch, size)
                        if (fromTag != null && fromTag.size >= 16) return fromTag
                    }
                }
            }
        } catch (_: Exception) {
        }
        return null
    }

    private fun findFolderArtwork(audioFile: File): ByteArray? {
        val parent = audioFile.parentFile ?: return null
        if (!parent.exists() || !parent.isDirectory) return null
        if (parent.name.lowercase(Locale.US) in GENERIC_PARENT_NAMES) return null

        for (candidateName in FOLDER_ART_NAMES) {
            val artFile = File(parent, candidateName)
            if (artFile.exists() && artFile.isFile && artFile.length() in 256L..(8L * 1024L * 1024L)) {
                return try {
                    artFile.readBytes()
                } catch (_: Exception) {
                    null
                }
            }
        }
        return null
    }

    private fun readFully(ch: FileChannel, offset: Long, len: Int): ByteArray? {
        if (len <= 0 || len > 12 * 1024 * 1024) return null
        return try {
            ch.position(offset)
            val buf = ByteBuffer.allocate(len)
            while (buf.hasRemaining()) {
                if (ch.read(buf) <= 0) break
            }
            val actual = buf.position()
            if (actual == 0) null else buf.array().copyOf(actual)
        } catch (_: Exception) {
            null
        }
    }

    private fun extractFromChannel(ch: FileChannel, fileSize: Long): ByteArray? {
        val head = readFully(ch, 0L, 64) ?: return null
        if (head.size < 12) return null

        // 1) MP4 / M4A / M4B / ALAC ('ftyp' at bytes 4..7)
        if (ascii(head, 4, 4) == "ftyp") {
            return parseMp4Channel(ch, if (fileSize > 0) fileSize else ch.size())
        }

        // 2) ID3v2 header (MP3, etc.)
        if (ascii(head, 0, 3) == "ID3") {
            val tagSize = ((head[6].toInt() and 0x7f) shl 21) or
                ((head[7].toInt() and 0x7f) shl 14) or
                ((head[8].toInt() and 0x7f) shl 7) or
                (head[9].toInt() and 0x7f)
            val readLen = minOf(10 + tagSize, 10 * 1024 * 1024)
            val bytes = readFully(ch, 0L, readLen) ?: return null
            return parseId3v2Apic(bytes)
        }

        // 3) FLAC ('fLaC')
        if (ascii(head, 0, 4) == "fLaC") {
            val bytes = readFully(ch, 0L, 6 * 1024 * 1024) ?: return null
            return parseFlacPicture(bytes)
        }

        // 4) OGG / OPUS ('OggS')
        if (ascii(head, 0, 4) == "OggS") {
            val bytes = readFully(ch, 0L, 4 * 1024 * 1024) ?: return null
            return parseOggPicture(bytes)
        }

        return null
    }

    private fun ascii(b: ByteArray, off: Int, len: Int): String {
        if (off < 0 || off + len > b.size) return ""
        return String(b, off, len, StandardCharsets.ISO_8859_1)
    }

    private fun u32be(b: ByteArray, off: Int): Long {
        if (off + 4 > b.size) return 0L
        return ((b[off].toLong() and 0xff) shl 24) or
            ((b[off + 1].toLong() and 0xff) shl 16) or
            ((b[off + 2].toLong() and 0xff) shl 8) or
            (b[off + 3].toLong() and 0xff)
    }

    private fun u32le(b: ByteArray, off: Int): Int {
        if (off + 4 > b.size) return 0
        return (b[off].toInt() and 0xff) or
            ((b[off + 1].toInt() and 0xff) shl 8) or
            ((b[off + 2].toInt() and 0xff) shl 16) or
            ((b[off + 3].toInt() and 0xff) shl 24)
    }

    private fun parseMp4Channel(ch: FileChannel, totalSize: Long): ByteArray? {
        var offset = 0L
        while (offset + 8 <= totalSize) {
            val hdr = readFully(ch, offset, 16) ?: break
            if (hdr.size < 8) break
            var size = u32be(hdr, 0)
            val type = ascii(hdr, 4, 4)
            var hdrLen = 8L
            if (size == 1L && hdr.size >= 16) {
                size = ((hdr[8].toLong() and 0xff) shl 56) or
                    ((hdr[9].toLong() and 0xff) shl 48) or
                    ((hdr[10].toLong() and 0xff) shl 40) or
                    ((hdr[11].toLong() and 0xff) shl 32) or
                    ((hdr[12].toLong() and 0xff) shl 24) or
                    ((hdr[13].toLong() and 0xff) shl 16) or
                    ((hdr[14].toLong() and 0xff) shl 8) or
                    (hdr[15].toLong() and 0xff)
                hdrLen = 16L
            } else if (size == 0L) {
                size = totalSize - offset
            }
            if (size < hdrLen || offset + size > totalSize) break

            if (type == "moov" && size <= 12L * 1024L * 1024L) {
                val moov = readFully(ch, offset, size.toInt()) ?: return null
                return searchMp4BoxesForCovr(moov, 0, moov.size)
            }
            offset += size
        }
        return null
    }

    private fun searchMp4BoxesForCovr(b: ByteArray, start: Int, end: Int): ByteArray? {
        var pos = start
        while (pos + 8 <= end) {
            var size = u32be(b, pos).toInt()
            val type = ascii(b, pos + 4, 4)
            var hdrLen = 8
            if (size == 1 && pos + 16 <= end) {
                size = u32be(b, pos + 12).toInt()
                hdrLen = 16
            } else if (size == 0) {
                size = end - pos
            }
            if (size < hdrLen || pos + size > end) break

            val payload = pos + hdrLen
            val boxEnd = pos + size

            when (type) {
                "moov", "udta", "ilst", "trak" -> {
                    searchMp4BoxesForCovr(b, payload, boxEnd)?.let { return it }
                }
                "meta" -> {
                    if (payload + 8 <= boxEnd) {
                        val zeroFlags = u32be(b, payload) == 0L
                        val nextType = ascii(b, payload + 4, 4)
                        val innerStart = if (zeroFlags || nextType == "hdlr" || nextType == "ilst" || nextType == "mhdr") {
                            payload + 4
                        } else {
                            payload
                        }
                        searchMp4BoxesForCovr(b, innerStart, boxEnd)?.let { return it }
                    }
                }
                "covr" -> {
                    var child = payload
                    while (child + 8 <= boxEnd) {
                        val cSize = u32be(b, child).toInt()
                        val cType = ascii(b, child + 4, 4)
                        if (cSize < 8 || child + cSize > boxEnd) break
                        if (cType == "data" && cSize > 16) {
                            return b.copyOfRange(child + 16, child + cSize)
                        }
                        child += cSize
                    }
                }
            }
            pos = boxEnd
        }
        return null
    }

    private fun parseId3v2Apic(b: ByteArray): ByteArray? {
        if (b.size < 10 || ascii(b, 0, 3) != "ID3") return null
        val ver = b[3].toInt() and 0xff
        val tagSize = ((b[6].toInt() and 0x7f) shl 21) or
            ((b[7].toInt() and 0x7f) shl 14) or
            ((b[8].toInt() and 0x7f) shl 7) or
            (b[9].toInt() and 0x7f)
        val limit = minOf(b.size, 10 + tagSize)
        var pos = 10

        if ((b[5].toInt() and 0x40) != 0 && pos + 4 <= limit) {
            val ext = u32be(b, pos).toInt()
            pos += if (ver == 4) ext else ext + 4
        }

        if (ver == 2) {
            while (pos + 6 <= limit) {
                val id = ascii(b, pos, 3)
                if (id == "\u0000\u0000\u0000") break
                val frameSize = ((b[pos + 3].toInt() and 0xff) shl 16) or
                    ((b[pos + 4].toInt() and 0xff) shl 8) or
                    (b[pos + 5].toInt() and 0xff)
                pos += 6
                if (frameSize <= 0 || pos + frameSize > limit) break
                if (id == "PIC" && frameSize > 6) {
                    val enc = b[pos].toInt() and 0xff
                    var cur = pos + 5 // encoding (1) + format (3) + picType (1)
                    if (enc == 1 || enc == 2) {
                        while (cur + 1 < pos + frameSize && !(b[cur] == 0.toByte() && b[cur + 1] == 0.toByte())) cur += 2
                        cur += 2
                    } else {
                        while (cur < pos + frameSize && b[cur] != 0.toByte()) cur++
                        cur += 1
                    }
                    if (cur < pos + frameSize) return b.copyOfRange(cur, pos + frameSize)
                }
                pos += frameSize
            }
            return null
        }

        while (pos + 10 <= limit) {
            val id = ascii(b, pos, 4)
            if (id == "\u0000\u0000\u0000\u0000") break
            val frameSize = if (ver == 4) {
                ((b[pos + 4].toInt() and 0x7f) shl 21) or
                    ((b[pos + 5].toInt() and 0x7f) shl 14) or
                    ((b[pos + 6].toInt() and 0x7f) shl 7) or
                    (b[pos + 7].toInt() and 0x7f)
            } else {
                u32be(b, pos + 4).toInt()
            }
            pos += 10
            if (frameSize <= 0 || pos + frameSize > limit) break
            if (id == "APIC" && frameSize > 4) {
                val enc = b[pos].toInt() and 0xff
                var cur = pos + 1
                while (cur < pos + frameSize && b[cur] != 0.toByte()) cur++
                cur += 2 // null + picture type
                if (enc == 1 || enc == 2) {
                    while (cur + 1 < pos + frameSize && !(b[cur] == 0.toByte() && b[cur + 1] == 0.toByte())) cur += 2
                    cur += 2
                } else {
                    while (cur < pos + frameSize && b[cur] != 0.toByte()) cur++
                    cur += 1
                }
                if (cur < pos + frameSize) {
                    return b.copyOfRange(cur, pos + frameSize)
                }
            }
            pos += frameSize
        }
        return null
    }

    private fun parseFlacPictureBlock(block: ByteArray): ByteArray? {
        if (block.size < 32) return null
        var pos = 4
        val mimeLen = u32be(block, pos).toInt()
        pos += 4
        if (mimeLen < 0 || pos + mimeLen + 4 > block.size) return null
        val mime = ascii(block, pos, mimeLen)
        if (mime == "-->") return null
        pos += mimeLen
        val descLen = u32be(block, pos).toInt()
        if (descLen < 0) return null
        pos += 4 + descLen + 16
        if (pos + 4 > block.size) return null
        val dataLen = u32be(block, pos).toInt()
        pos += 4
        if (dataLen <= 0 || pos >= block.size) return null
        val safeEnd = minOf(block.size, pos + dataLen)
        return block.copyOfRange(pos, safeEnd)
    }

    private fun parseFlacPicture(b: ByteArray): ByteArray? {
        var pos = 4
        while (pos + 4 <= b.size) {
            val hdr = b[pos].toInt() and 0xff
            val isLast = (hdr and 0x80) != 0
            val blockType = hdr and 0x7f
            val blockLen = ((b[pos + 1].toInt() and 0xff) shl 16) or
                ((b[pos + 2].toInt() and 0xff) shl 8) or
                (b[pos + 3].toInt() and 0xff)
            pos += 4
            if (pos + blockLen > b.size) break
            if (blockType == 6) {
                parseFlacPictureBlock(b.copyOfRange(pos, pos + blockLen))?.let { return it }
            }
            pos += blockLen
            if (isLast) break
        }
        return null
    }

    private fun parseOggPicture(b: ByteArray): ByteArray? {
        val packets = mutableListOf<ByteArray>()
        var current = ByteArrayOutputStream()
        var pos = 0

        while (pos + 27 <= b.size && packets.size < 6) {
            if (ascii(b, pos, 4) != "OggS") break
            val numSeg = b[pos + 26].toInt() and 0xff
            val segTable = pos + 27
            if (segTable + numSeg > b.size) break
            var body = segTable + numSeg
            for (s in 0 until numSeg) {
                val segLen = b[segTable + s].toInt() and 0xff
                if (body + segLen > b.size) break
                current.write(b, body, segLen)
                body += segLen
                if (segLen < 255) {
                    packets.add(current.toByteArray())
                    current = ByteArrayOutputStream()
                }
            }
            pos = body
        }
        if (current.size() > 0 && packets.size < 3) {
            packets.add(current.toByteArray())
        }

        for (pkt in packets) {
            val commentStart = when {
                pkt.size > 8 && ascii(pkt, 0, 8) == "OpusTags" -> 8
                pkt.size > 7 && pkt[0] == 3.toByte() && ascii(pkt, 1, 6) == "vorbis" -> 7
                else -> -1
            }
            if (commentStart < 0 || commentStart + 4 > pkt.size) continue

            var p = commentStart
            val vendorLen = u32le(pkt, p)
            p += 4 + vendorLen
            if (vendorLen < 0 || p + 4 > pkt.size) continue
            val count = u32le(pkt, p)
            p += 4

            var coverArtB64: String? = null
            for (i in 0 until count) {
                if (p + 4 > pkt.size) break
                val len = u32le(pkt, p)
                p += 4
                if (len <= 0 || p + len > pkt.size) break
                val str = String(pkt, p, len, StandardCharsets.UTF_8)
                p += len
                val eq = str.indexOf('=')
                if (eq <= 0) continue
                val key = str.substring(0, eq).uppercase(Locale.US)
                val value = str.substring(eq + 1)
                if (key == "METADATA_BLOCK_PICTURE") {
                    try {
                        val picBlock = Base64.decode(value, Base64.DEFAULT)
                        parseFlacPictureBlock(picBlock)?.let { return it }
                    } catch (_: Exception) {
                    }
                } else if (key == "COVERART") {
                    coverArtB64 = value
                }
            }
            if (!coverArtB64.isNullOrBlank()) {
                try {
                    return Base64.decode(coverArtB64, Base64.DEFAULT)
                } catch (_: Exception) {
                }
            }
        }
        return null
    }
}
