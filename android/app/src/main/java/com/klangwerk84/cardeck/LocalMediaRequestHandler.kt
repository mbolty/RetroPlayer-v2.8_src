package com.klangwerk84.cardeck

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.util.Locale

/**
 * Serves local audio files (content:// and file://) and cached album covers directly inside
 * Android WebViewClient.shouldInterceptRequest() with full HTTP Range seeking support,
 * avoiding any TCP sockets, localhost servers, or INTERNET permission.
 */
class LocalMediaRequestHandler(private val context: Context) {

    fun handleRequest(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url
        val path = url.encodedPath ?: return null

        return when (path) {
            "/local-audio" -> serveAudio(url, request)
            "/local-cover" -> serveCover(url, request.method)
            else -> null
        }
    }

    private fun serveCover(url: Uri, method: String): WebResourceResponse {
        val idParam = url.getQueryParameter("id")?.replace(Regex("[^A-Za-z0-9_-]"), "")
        if (idParam.isNullOrBlank()) {
            return emptyResponse(404, "Not Found", "text/plain")
        }
        val coverFile = File(File(context.filesDir, "covers"), "$idParam.jpg")
        if (!coverFile.exists() || !coverFile.isFile) {
            return emptyResponse(404, "Not Found", "text/plain")
        }
        val bytes = coverFile.readBytes()
        val imgMime = when {
            bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() -> "image/png"
            bytes.size >= 4 && bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() -> "image/webp"
            else -> "image/jpeg"
        }
        val headers = mapOf(
            "Content-Length" to bytes.size.toString(),
            "Access-Control-Allow-Origin" to "*",
            "Cache-Control" to "no-cache"
        )
        val body = if (method.equals("HEAD", ignoreCase = true)) {
            ByteArrayInputStream(ByteArray(0))
        } else {
            ByteArrayInputStream(bytes)
        }
        return WebResourceResponse(imgMime, null, 200, "OK", headers, body)
    }

    private fun serveAudio(url: Uri, request: WebResourceRequest): WebResourceResponse {
        val uriParam = url.getQueryParameter("uri")
        if (uriParam.isNullOrBlank()) {
            return emptyResponse(400, "Bad Request", "text/plain")
        }

        val decodeWavParam = url.getQueryParameter("decode") == "wav"
        val origUri = Uri.parse(uriParam)
        val forceTranscode = !decodeWavParam && shouldForceNativeTranscode(origUri)
        val decodeWav = decodeWavParam || forceTranscode
        val mediaUri: Uri
        val mime: String
        if (decodeWav) {
            val wavFile = NativeAudioTranscoder.ensureWavFile(context, origUri)
                ?: return emptyResponse(415, "Unsupported Media Type", "text/plain")
            mediaUri = Uri.fromFile(wavFile)
            mime = "audio/wav"
        } else {
            mediaUri = origUri
            mime = resolveMimeType(mediaUri)
        }
        val totalSize = resolveSize(mediaUri)
        val rangeHeader = request.requestHeaders.entries
            .firstOrNull { it.key.equals("Range", ignoreCase = true) }
            ?.value
        val isHead = request.method.equals("HEAD", ignoreCase = true)

        if (totalSize <= 0L) {
            val stream = if (isHead) ByteArrayInputStream(ByteArray(0)) else openStream(mediaUri)
                ?: return emptyResponse(404, "Not Found", "text/plain")
            val headers = mapOf(
                "Accept-Ranges" to "bytes",
                "Access-Control-Allow-Origin" to "*",
                "Cache-Control" to "no-cache"
            )
            return WebResourceResponse(mime, null, 200, "OK", headers, stream)
        }

        var start = 0L
        var end = totalSize - 1L
        var isPartial = false

        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            val spec = rangeHeader.removePrefix("bytes=").split(",")[0].trim()
            val bounds = spec.split("-", limit = 2)
            if (bounds.size == 2) {
                val startStr = bounds[0].trim()
                val endStr = bounds[1].trim()
                if (startStr.isEmpty() && endStr.isNotEmpty()) {
                    val suffix = endStr.toLongOrNull() ?: 0L
                    start = (totalSize - suffix).coerceAtLeast(0L)
                    end = totalSize - 1L
                } else {
                    start = startStr.toLongOrNull()?.coerceIn(0L, totalSize - 1L) ?: 0L
                    end = if (endStr.isNotEmpty()) {
                        (endStr.toLongOrNull() ?: (totalSize - 1L)).coerceIn(start, totalSize - 1L)
                    } else {
                        totalSize - 1L
                    }
                }
                isPartial = true
            }
        }

        val contentLength = (end - start + 1L).coerceAtLeast(0L)
        val headers = HashMap<String, String>().apply {
            put("Accept-Ranges", "bytes")
            put("Content-Length", contentLength.toString())
            put("Access-Control-Allow-Origin", "*")
            put("Cache-Control", "no-cache")
            if (isPartial) {
                put("Content-Range", "bytes $start-$end/$totalSize")
            }
        }

        if (isHead) {
            return WebResourceResponse(
                mime,
                null,
                if (isPartial) 206 else 200,
                if (isPartial) "Partial Content" else "OK",
                headers,
                ByteArrayInputStream(ByteArray(0))
            )
        }

        val rawStream = openStream(mediaUri, start)
            ?: return emptyResponse(404, "Not Found", "text/plain")

        val bounded = BoundedInputStream(rawStream, contentLength)
        return WebResourceResponse(
            mime,
            null,
            if (isPartial) 206 else 200,
            if (isPartial) "Partial Content" else "OK",
            headers,
            bounded
        )
    }

    private fun emptyResponse(code: Int, reason: String, mime: String): WebResourceResponse {
        return WebResourceResponse(mime, "UTF-8", code, reason, emptyMap(), ByteArrayInputStream(ByteArray(0)))
    }

    private fun skipFully(input: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        val scratch = ByteArray(16384)
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val read = input.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
                if (read <= 0) break
                remaining -= read
            }
        }
    }

    private fun resolveFile(uri: Uri): File? {
        if ((uri.scheme == "file" || uri.scheme == null) && !uri.path.isNullOrBlank()) {
            val f = File(uri.path!!)
            if (f.exists() && f.isFile) return f
        }
        return null
    }

    private fun resolveSize(uri: Uri): Long {
        resolveFile(uri)?.let { return it.length() }
        return try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                if (afd.length >= 0) afd.length else afd.parcelFileDescriptor?.statSize ?: -1L
            } ?: -1L
        } catch (_: Exception) {
            -1L
        }
    }

    private fun openStream(uri: Uri, startOffset: Long = 0L): InputStream? {
        resolveFile(uri)?.let { f ->
            try {
                val fis = FileInputStream(f)
                if (startOffset > 0L) {
                    fis.channel.position(startOffset)
                }
                return fis
            } catch (_: Exception) {
            }
        }
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            if (startOffset > 0L) {
                if (input is FileInputStream) {
                    try {
                        input.channel.position(startOffset)
                        return input
                    } catch (_: Exception) {
                    }
                }
                skipFully(input, startOffset)
            }
            input
        } catch (_: Exception) {
            null
        }
    }

    private fun shouldForceNativeTranscode(uri: Uri): Boolean {
        val seg = (uri.lastPathSegment ?: uri.toString()).lowercase(Locale.US)
        val ext = seg.substringAfterLast('.', "").substringBefore('?').trim()
        if (ext != "opus") return false
        return try {
            val head = ByteArray(16)
            val stream = openStream(uri, 0L) ?: return false
            stream.use {
                val n = it.read(head)
                if (n >= 4) {
                    // ID3v2-wrapped Opus or Apple CAF Opus cannot be demuxed directly by WebView
                    val isId3 = head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()
                    val isCaf = head[0] == 'c'.code.toByte() && head[1] == 'a'.code.toByte() &&
                        head[2] == 'f'.code.toByte() && head[3] == 'f'.code.toByte()
                    return isId3 || isCaf
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun sniffOpusMime(uri: Uri): String {
        try {
            val head = ByteArray(32)
            val stream = openStream(uri, 0L) ?: return "audio/ogg; codecs=\"opus\""
            stream.use {
                val n = it.read(head)
                if (n >= 4) {
                    // EBML / WebM / Matroska magic bytes: 1A 45 DF A3
                    if (head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() &&
                        head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte()
                    ) {
                        return "audio/webm; codecs=\"opus\""
                    }
                    // OggS container
                    if (head[0] == 'O'.code.toByte() && head[1] == 'g'.code.toByte() &&
                        head[2] == 'g'.code.toByte() && head[3] == 'S'.code.toByte()
                    ) {
                        return "audio/ogg; codecs=\"opus\""
                    }
                    // ISO BMFF / MP4 Opus (ftyp box at offset 4)
                    if (n >= 8 && head[4] == 'f'.code.toByte() && head[5] == 't'.code.toByte() &&
                        head[6] == 'y'.code.toByte() && head[7] == 'p'.code.toByte()
                    ) {
                        return "audio/mp4"
                    }
                }
            }
        } catch (_: Exception) {
        }
        return "audio/ogg; codecs=\"opus\""
    }

    private fun resolveMimeType(uri: Uri): String {
        val seg = (uri.lastPathSegment ?: uri.toString()).lowercase(Locale.US)
        val ext = seg.substringAfterLast('.', "").substringBefore('?').trim()
        val mapped = when (ext) {
            "mp3" -> "audio/mpeg"
            "m4a", "m4b", "m4p", "mp4" -> "audio/mp4"
            "opus" -> sniffOpusMime(uri)
            "ogg", "oga" -> "audio/ogg"
            "flac" -> "audio/flac"
            "wav", "wave" -> "audio/wav"
            "aac", "adts" -> "audio/aac"
            "webm", "weba" -> "audio/webm"
            "mka" -> "audio/x-matroska"
            "wma" -> "audio/x-ms-wma"
            "aiff", "aif", "aifc" -> "audio/aiff"
            "amr" -> "audio/amr"
            "3gp", "3gpp" -> "audio/3gpp"
            else -> null
        }
        if (mapped != null) return mapped

        val resolverMime = if (uri.scheme == "content") {
            try {
                context.contentResolver.getType(uri)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        if (!resolverMime.isNullOrBlank() && resolverMime != "application/octet-stream") {
            if (resolverMime.equals("audio/opus", ignoreCase = true)) {
                return sniffOpusMime(uri)
            }
            return resolverMime
        }
        return "audio/mpeg"
    }

    private class BoundedInputStream(
        delegate: InputStream,
        private var remaining: Long
    ) : FilterInputStream(delegate) {
        override fun read(): Int {
            if (remaining <= 0L) return -1
            val b = super.read()
            if (b != -1) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val toRead = minOf(len.toLong(), remaining).toInt()
            val n = super.read(b, off, toRead)
            if (n > 0) remaining -= n
            return n
        }
    }
}
