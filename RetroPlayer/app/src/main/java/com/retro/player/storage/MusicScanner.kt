package com.retro.player.storage

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import com.retro.player.Track
import java.io.File

class MusicScanner(private val context: Context) {
    companion object {
        private const val TAG = "MusicScanner"
        private val AUDIO_EXTS = setOf("mp3","m4a","mp4a","mp4","aac","3gp","flac","ogg","oga","opus","wav","wma","mka","weba","amr","alac","aif","aiff")
    }
    data class SourceLocation(val name: String, val isUsb: Boolean, val isSaf: Boolean = false, val rootPath: String? = null, val rootUri: Uri? = null, val isMediaStore: Boolean = false)
    enum class GroupMode { ARTIST, ALBUM, FOLDER }
    data class GroupEntry(val key: String, val name: String, val trackCount: Int, val representative: Track?, val tracks: List<Track>)
    data class ScanResult(val tracks: List<Track>, val diagnostics: List<String>)

    /**
     * FUERZA un rescan del MediaStore. En el Rockchip, el MediaStore no indexa
     * los archivos de audio automáticamente. Este método usa MediaScannerConnection
     * para decirle al sistema que escanee las rutas de almacenamiento.
     * También envía el broadcast MEDIA_MOUNTED que dispara un rescan completo.
     */
    fun forceMediaRescan() {
        Log.d(TAG, "forceMediaRescan: enviando broadcasts y scanFile")
        // 1. Broadcast MEDIA_MOUNTED para /storage/emulated/0
        try {
            val intent = android.content.Intent(android.content.Intent.ACTION_MEDIA_MOUNTED)
                .setData(Uri.parse("file:///storage/emulated/0"))
                .setFlags(android.content.Intent.FLAG_ACTIVITY_NO_HISTORY)
            context.sendBroadcast(intent)
            Log.d(TAG, "Broadcast MEDIA_MOUNTED enviado para /storage/emulated/0")
        } catch (e: Exception) {
            Log.w(TAG, "MEDIA_MOUNTED broadcast falló: ${e.message}")
        }
        // 2. Broadcast MEDIA_MOUNTED para USB si existe
        try {
            val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
            sm?.storageVolumes?.forEach { vol ->
                if (vol.isRemovable && !vol.isEmulated) {
                    val path = volPath(vol)
                    if (path != null) {
                        val intent2 = android.content.Intent(android.content.Intent.ACTION_MEDIA_MOUNTED)
                            .setData(Uri.parse("file://$path"))
                        context.sendBroadcast(intent2)
                        Log.d(TAG, "Broadcast MEDIA_MOUNTED enviado para $path")
                    }
                }
            }
        } catch (_: Exception) {}
        // 3. MediaScannerConnection.scanFile para rutas conocidas
        val pathsToScan = mutableListOf<String>()
        pathsToScan.add("/storage/emulated/0")
        try {
            val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
            sm?.storageVolumes?.forEach { vol ->
                if (vol.isRemovable && !vol.isEmulated) {
                    val path = volPath(vol)
                    if (path != null) pathsToScan.add(path)
                }
            }
        } catch (_: Exception) {}
        for (path in pathsToScan) {
            try {
                MediaScannerConnection.scanFile(context, arrayOf(path), null) { _, uri ->
                    Log.d(TAG, "scanFile callback: $uri")
                }
            } catch (e: Exception) {
                Log.w(TAG, "scanFile falló para $path: ${e.message}")
            }
        }
    }

    fun discoverSources(safTrees: List<Uri> = emptyList()): List<SourceLocation> {
        val sources = mutableListOf<SourceLocation>()
        sources.add(SourceLocation("MEDIASTORE", false, isMediaStore = true))
        val ext = android.os.Environment.getExternalStorageDirectory()?.absolutePath
        if (ext != null) { try { if (File(ext).listFiles() != null) sources.add(SourceLocation("LOCAL", false, rootPath = ext)) } catch (_: SecurityException) {} }
        try { val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
            sm?.storageVolumes?.forEach { vol -> if (isUsbVol(vol)) { val p = volPath(vol)
                if (p != null && File(p).exists()) { try { if (File(p).listFiles() != null) { val l = try{vol.getDescription(context)?:"USB"}catch(_:Exception){"USB"}; sources.add(SourceLocation(l.uppercase(), true, rootPath = p)) } } catch (_: SecurityException) {} } } }
        } catch (_: Exception) {}
        safTrees.forEach { tu -> try { if (context.contentResolver.persistedUriPermissions.any{it.uri==tu&&it.isReadPermission}) sources.add(SourceLocation("SAF·${tu.lastPathSegment?:"TREE"}", false, true, rootUri = tu)) } catch(_:Exception){} }
        Log.d(TAG, "Sources: ${sources.map{it.name}}")
        return sources
    }

    fun scanAllSources(sources: List<SourceLocation>, max: Int = 10000): ScanResult {
        val all = mutableListOf<Track>(); val diag = mutableListOf<String>()
        sources.firstOrNull{it.isMediaStore}?.let { val t = queryMediaStoreFilesSafe(max)
            if(t.isNotEmpty()){all.addAll(t);diag.add("MediaStore: ${t.size}")} else diag.add("MediaStore: 0 (probar RESCAN)") }
        sources.filter{!it.isUsb&&!it.isSaf&&!it.isMediaStore}.forEach { s -> val p = s.rootPath?:return@forEach; val t = scanFiles(File(p), s, max)
            if(t.isNotEmpty()){all.addAll(t);diag.add("LOCAL: ${t.size}")} else diag.add("LOCAL: 0") }
        sources.filter{it.isUsb}.forEach { s -> val p = s.rootPath?:return@forEach; try { val t = scanFiles(File(p), s, max)
            if(t.isNotEmpty()){all.addAll(t);diag.add("USB: ${t.size}")} else diag.add("USB: 0") } catch(e:Exception){diag.add("USB: ERROR")} }
        sources.filter{it.isSaf}.forEach { s -> val u = s.rootUri?:return@forEach; val t = scanSaf(u, max); if(t.isNotEmpty()){all.addAll(t);diag.add("SAF: ${t.size}")} }
        val seen = mutableSetOf<String>(); val deduped = all.filter{seen.add(it.uri.toString())}
        return ScanResult(deduped, diag)
    }

    fun collectTracks(source: SourceLocation, max: Int = 10000): List<Track> {
        if (source.isMediaStore) return queryMediaStoreFilesSafe(max)
        if (source.isSaf && source.rootUri != null) return scanSaf(source.rootUri, max)
        if (source.rootPath != null) return scanFiles(File(source.rootPath), source, max)
        return emptyList()
    }

    /**
     * Query MediaStore.Files SIN IS_MUSIC ni LIMIT.
     * Filtra por extensión en código Kotlin.
     */
    private fun queryMediaStoreFilesSafe(max: Int): List<Track> {
        val tracks = mutableListOf<Track>()
        try {
            val uri = MediaStore.Files.getContentUri("external")
            context.contentResolver.query(uri, arrayOf(
                MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DATA,
                MediaStore.Files.FileColumns.TITLE, MediaStore.Files.FileColumns.DISPLAY_NAME,
                MediaStore.Files.FileColumns.SIZE
            ), null, null, null)?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val dataCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATA)
                val titleCol = c.getColumnIndex(MediaStore.Files.FileColumns.TITLE)
                val nameCol = c.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val sizeCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                Log.d(TAG, "MediaStore.Files cursor: ${c.count} rows")
                while (c.moveToNext() && tracks.size < max) {
                    val path = c.getString(dataCol) ?: continue
                    val name = if (nameCol >= 0) c.getString(nameCol) ?: path else path
                    if (!isAudio(name)) continue
                    val id = c.getLong(idCol)
                    tracks.add(Track(id, Uri.withAppendedPath(uri, id.toString()),
                        if (titleCol >= 0) c.getString(titleCol)?:"" else "", "", "", 0L,
                        c.getLong(sizeCol), Track.Source.MEDIASTORE, null, File(path).parent))
                }
            }
            Log.d(TAG, "MediaStore.Files: ${tracks.size} audio files")
        } catch (e: Exception) { Log.e(TAG, "MediaStore error: ${e.message}") }
        // Fallback: MediaStore.Audio.Media sin IS_MUSIC
        if (tracks.isEmpty()) {
            try { context.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.SIZE),
                null, null, null)?.use { c ->
                while (c.moveToNext() && tracks.size < max) { val p = c.getString(1)?:continue; if(!isAudio(p))continue
                    tracks.add(Track(c.getLong(0), Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, c.getLong(0).toString()),
                        c.getString(2)?:"", c.getString(3)?:"", c.getString(4)?:"", c.getLong(5), c.getLong(6), Track.Source.MEDIASTORE, null, File(p).parent)) } } } catch(_:Exception){}
            Log.d(TAG, "Audio.Media fallback: ${tracks.size} tracks")
        }
        return tracks
    }

    private fun scanFiles(root: File, source: SourceLocation, max: Int): List<Track> {
        val tracks = mutableListOf<Track>(); if(!root.exists()||!root.isDirectory) return tracks
        var c = System.currentTimeMillis(); var dirs = 0; val st = ArrayDeque<Pair<File,Int>>(); st.addLast(root to 0); val vis = mutableSetOf<String>()
        val t0 = System.currentTimeMillis()
        while(st.isNotEmpty() && tracks.size < max) { if(dirs++ > 5000 || System.currentTimeMillis()-t0 > 30000) break
            val (cur, depth) = st.removeLast(); val p = cur.absolutePath; if(p in vis) continue; vis.add(p); if(depth > 15) continue
            try { val ch = cur.listFiles()?:continue; for(child in ch) { if(tracks.size >= max) break
                if(child.isDirectory) { if(child.name.startsWith(".")||child.name.equals("Android",true)||child.name.equals("DCIM",true)||child.name.equals("Pictures",true)||child.name.equals("Movies",true)) continue; st.addLast(child to depth+1) }
                else if(isAudio(child.name)) tracks.add(Track(c++, Uri.fromFile(child), stripExt(child.name), "", "", 0L, child.length(), if(source.isUsb)Track.Source.USB else Track.Source.LOCAL, null, child.parent)) } } catch(_:Exception){} }
        return tracks
    }

    private fun scanSaf(treeUri: Uri, max: Int): List<Track> {
        val tracks = mutableListOf<Track>(); var c = System.currentTimeMillis(); val st = ArrayDeque<String>()
        try { st.addLast(DocumentsContract.getTreeDocumentId(treeUri)) } catch(_:Exception){ return tracks }
        val vis = mutableSetOf<String>()
        while(st.isNotEmpty() && tracks.size < max) { val d = st.removeLast(); if(d in vis) continue; vis.add(d)
            try { val cu = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, d)
                context.contentResolver.query(cu, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { cur ->
                    val ch = mutableListOf<Triple<String,String,Boolean>>(); while(cur.moveToNext()){ val m = cur.getString(2)?:""; ch.add(Triple(cur.getString(0), cur.getString(1)?:"?", m == DocumentsContract.Document.MIME_TYPE_DIR)) }
                    for((id,name,dir) in ch) { if(tracks.size >= max) break; if(dir){if(!name.startsWith("."))st.addLast(id)} else if(isAudio(name)) tracks.add(Track(c++, DocumentsContract.buildDocumentUriUsingTree(treeUri, id), stripExt(name), "", "", 0L, 0L, Track.Source.SAF)) } } } catch(_:Exception){} }
        return tracks
    }

    fun listFolder(folder: File, max: Int = 5000): List<FileEntry> { if(!folder.exists()||!folder.isDirectory) return emptyList()
        val r = mutableListOf<FileEntry>(); try { folder.listFiles()?.forEach { if(r.size < max) { if(it.isDirectory && !it.name.startsWith(".")) r.add(FileEntry(it, true)); else if(isAudio(it.name)) r.add(FileEntry(it, false)) } } } catch(_:Exception){}; return r }
    data class FileEntry(val file: File, val isDirectory: Boolean)
    fun isAudio(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in AUDIO_EXTS
    fun stripExt(name: String): String = name.substringBeforeLast('.', name)
    private fun isUsbVol(v: StorageVolume): Boolean = try { v.isRemovable && !v.isEmulated && v.state == android.os.Environment.MEDIA_MOUNTED } catch(_:Exception){false}
    private fun volPath(v: StorageVolume): String? { if(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) { try { v.directory?.let { return it.absolutePath } } catch(_:Exception){} }
        try { val r = v.javaClass.getMethod("getPath").invoke(v); if(r is String) return r; if(r is File) return r.absolutePath } catch(_:Exception){}; return null }
    fun groupByArtist(t: List<Track>): List<GroupEntry> = t.groupBy { it.artist.ifBlank { "UNKNOWN ARTIST" } }.map { (k, l) -> GroupEntry(k, k, l.size, l.firstOrNull(), l) }.sortedBy { it.name.lowercase() }
    fun groupByAlbum(t: List<Track>): List<GroupEntry> = t.groupBy { it.album.ifBlank { "UNKNOWN ALBUM" } }.map { (k, l) -> GroupEntry(k, k, l.size, l.firstOrNull(), l) }.sortedBy { it.name.lowercase() }
    fun groupByFolder(t: List<Track>): List<GroupEntry> = t.groupBy { it.folderPath ?: it.uri.path ?: "ROOT" }.map { (k, l) -> GroupEntry(k, File(k).name.ifBlank { k }, l.size, l.firstOrNull(), l) }.sortedBy { it.name.lowercase() }
    fun search(t: List<Track>, q: String): List<Track> { val s = q.trim().lowercase(); if (s.isEmpty()) return t; return t.filter { it.title.contains(s, true) || it.artist.contains(s, true) || it.album.contains(s, true) || it.displayTitle.contains(s, true) } }
}
