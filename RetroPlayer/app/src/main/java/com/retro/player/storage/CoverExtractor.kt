package com.retro.player.storage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import com.retro.player.Track

class CoverExtractor(private val context: Context) {

    companion object {
        private const val TAG = "CoverExtractor"
        const val MAX_COVER_DIM = 512
    }

    fun extract(track: Track, maxDim: Int = MAX_COVER_DIM): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            when (track.uri.scheme) {
                "file" -> retriever.setDataSource(track.uri.path)
                "content" -> retriever.setDataSource(context, track.uri)
                else -> return null
            }
            val art = retriever.embeddedPicture ?: return null
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(art, 0, art.size, opts)
            opts.inSampleSize = calculateSampleSize(opts.outWidth, opts.outHeight, maxDim)
            opts.inJustDecodeBounds = false
            val bmp = BitmapFactory.decodeByteArray(art, 0, art.size, opts) ?: return null
            if (bmp.width > maxDim || bmp.height > maxDim) {
                val scaled = Bitmap.createScaledBitmap(bmp, maxDim, maxDim, true)
                if (scaled != bmp) bmp.recycle()
                scaled
            } else bmp
        } catch (e: Exception) {
            Log.w(TAG, "extract: ${e.message}"); null
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }
    }

    fun fillMetadata(track: Track): Track {
        if (track.duration > 0 && track.artist.isNotBlank() && track.title.isNotBlank()) return track
        val retriever = MediaMetadataRetriever()
        return try {
            when (track.uri.scheme) {
                "file" -> retriever.setDataSource(track.uri.path)
                "content" -> retriever.setDataSource(context, track.uri)
                else -> return track
            }
            val duration = track.duration.takeIf { it > 0 }
                ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val artist = track.artist.ifBlank {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: ""
            }
            val title = track.title.ifBlank {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: ""
            }
            val album = track.album.ifBlank {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM) ?: ""
            }
            track.copy(duration = duration, artist = artist, title = title, album = album)
        } catch (_: Exception) { track }
        finally {
            try { retriever.release() } catch (_: Exception) {}
        }
    }

    private fun calculateSampleSize(width: Int, height: Int, target: Int): Int {
        if (width <= 0 || height <= 0) return 1
        var sample = 1; var w = width; var h = height
        while (w / 2 >= target && h / 2 >= target) {
            w /= 2; h /= 2; sample *= 2
        }
        return sample
    }
}
