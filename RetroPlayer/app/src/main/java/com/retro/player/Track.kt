package com.retro.player

import android.net.Uri
import android.os.Parcelable
import kotlinx.parcelize.Parcelize

@Parcelize
data class Track(
    val id: Long,
    val uri: Uri,
    val title: String,
    val artist: String,
    val album: String,
    val duration: Long,
    val sizeBytes: Long,
    val source: Source,
    val coverUri: Uri? = null,
    val folderPath: String? = null
) : Parcelable {

    enum class Source { LOCAL, USB, SAF, MEDIASTORE }

    val displayTitle: String
        get() = if (title.isBlank()) (uri.lastPathSegment ?: "UNKNOWN") else title

    val displayArtist: String
        get() = if (artist.isBlank()) "UNKNOWN ARTIST" else artist.uppercase()
}
