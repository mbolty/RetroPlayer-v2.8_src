package com.klangwerk84.cardeck.storage

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import com.klangwerk84.cardeck.NativeCoverExtractor
import com.klangwerk84.cardeck.model.AnalogEffectsState
import com.klangwerk84.cardeck.model.DeckCatalog
import com.klangwerk84.cardeck.model.RepeatMode
import com.klangwerk84.cardeck.model.StorageEntry
import com.klangwerk84.cardeck.model.StorageListing
import com.klangwerk84.cardeck.model.StorageRoot
import com.klangwerk84.cardeck.model.Track
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Repositorio nativo de música, portadas y preferencias del autorradio.
 *
 * Responsabilidades:
 * - Guardar y cargar ajustes del usuario (EQ, efectos analógicos, brillo ámbar, volumen, shuffle/repeat).
 * - Guardar y restaurar el punto exacto de reproducción ante cortes de contacto (ACC OFF / ON).
 * - Escanear memoria interna, tarjetas SD y pendrives USB (mediante MediaStore, rutas directas
 *   y puntos de montaje de /proc/mounts usados por radios Android Rockchip / MTK / UIS).
 * - Extraer metadatos y carátulas con MediaMetadataRetriever + NativeCoverExtractor.
 */
class MusicLibraryRepository(context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val prefs by lazy {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    data class PlaybackCheckpoint(
        val trackId: String,
        val positionSec: Double,
        val wasPlaying: Boolean
    )

    data class DeckSettings(
        val eqBands: FloatArray = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f),
        val activePresetId: String = "flat",
        val effects: AnalogEffectsState = AnalogEffectsState(),
        val volume: Float = 0.85f,
        val isMuted: Boolean = false,
        val shuffle: Boolean = false,
        val repeatMode: RepeatMode = RepeatMode.ALL,
        val nightBrightness: Float = 0.85f
    )

    interface Listener {
        fun onScanProgress(message: String)
        fun onTracksImported(newTracks: List<Track>, fullList: List<Track>)
        fun onImportError(message: String)
        fun onCoverRepaired(trackId: String, coverPath: String)
    }

    var listener: Listener? = null

    fun shutdown() {
        ioExecutor.shutdownNow()
    }

    // -------------------------------------------------------------------------
    // Permisos de almacenamiento / USB
    // -------------------------------------------------------------------------

    fun requiredAudioPermissions(): Array<String> {
        val targetSdk = appContext.applicationInfo.targetSdkVersion
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && targetSdk >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(Manifest.permission.READ_MEDIA_AUDIO)
        } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            arrayOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    fun hasBasicAudioPermission(): Boolean {
        val readExt = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val readAudio = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.READ_MEDIA_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            return readExt || readAudio
        }
        return readExt
    }

    fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            hasBasicAudioPermission()
        }
    }

    fun hasFullStorageAccess(): Boolean = hasAllFilesAccess() && hasBasicAudioPermission()

    // -------------------------------------------------------------------------
    // Ajustes y Checkpoint de reproducción (ACC OFF / ON)
    // -------------------------------------------------------------------------

    fun saveDeckSettings(settings: DeckSettings) {
        val json = JSONObject().apply {
            val bands = JSONArray()
            settings.eqBands.forEach { bands.put(it.toDouble()) }
            put("eqBands", bands)
            put("presetId", settings.activePresetId)
            put("sat", settings.effects.saturation.toDouble())
            put("hiss", settings.effects.hiss.toDouble())
            put("flutter", settings.effects.flutter.toDouble())
            put("wide", settings.effects.stereoWide.toDouble())
            put("mech", settings.effects.mechanicalSounds)
            put("volume", settings.volume.toDouble())
            put("muted", settings.isMuted)
            put("shuffle", settings.shuffle)
            put("repeat", settings.repeatMode.name)
            put("night", settings.nightBrightness.toDouble())
        }.toString()
        prefs.edit().putString(KEY_SETTINGS_JSON, json).apply()
    }

    fun loadDeckSettings(): DeckSettings {
        val raw = prefs.getString(KEY_SETTINGS_JSON, null) ?: return DeckSettings()
        return try {
            val obj = JSONObject(raw)
            val bandsArr = obj.optJSONArray("eqBands")
            val bands = FloatArray(7) { idx ->
                bandsArr?.optDouble(idx, 0.0)?.toFloat()?.coerceIn(-12f, 12f) ?: 0f
            }
            val repeatStr = obj.optString("repeat", RepeatMode.ALL.name)
            val repeatMode = runCatching { RepeatMode.valueOf(repeatStr) }.getOrDefault(RepeatMode.ALL)
            DeckSettings(
                eqBands = bands,
                activePresetId = obj.optString("presetId", "flat"),
                effects = AnalogEffectsState(
                    saturation = obj.optDouble("sat", 0.35).toFloat().coerceIn(0f, 1f),
                    hiss = obj.optDouble("hiss", 0.18).toFloat().coerceIn(0f, 1f),
                    flutter = obj.optDouble("flutter", 0.12).toFloat().coerceIn(0f, 1f),
                    stereoWide = obj.optDouble("wide", 0.25).toFloat().coerceIn(0f, 1f),
                    mechanicalSounds = obj.optBoolean("mech", true)
                ),
                volume = obj.optDouble("volume", 0.85).toFloat().coerceIn(0f, 1f),
                isMuted = obj.optBoolean("muted", false),
                shuffle = obj.optBoolean("shuffle", false),
                repeatMode = repeatMode,
                nightBrightness = obj.optDouble("night", 0.85).toFloat().coerceIn(0.18f, 1f)
            )
        } catch (_: Exception) {
            DeckSettings()
        }
    }

    fun savePlaybackCheckpoint(trackId: String, positionSec: Double, wasPlaying: Boolean, flushSync: Boolean) {
        if (trackId.isBlank()) return
        val safePos = if (positionSec.isFinite() && positionSec >= 0.0) positionSec else 0.0
        val json = JSONObject().apply {
            put("trackId", trackId)
            put("position", safePos)
            put("wasPlaying", wasPlaying)
            put("updatedAt", System.currentTimeMillis())
        }.toString()
        val editor = prefs.edit().putString(KEY_PLAYBACK_CHECKPOINT, json)
        if (flushSync) editor.commit() else editor.apply()
    }

    fun loadPlaybackCheckpoint(): PlaybackCheckpoint? {
        val raw = prefs.getString(KEY_PLAYBACK_CHECKPOINT, null) ?: return null
        return try {
            val obj = JSONObject(raw)
            val id = obj.optString("trackId", "")
            if (id.isBlank()) null else {
                PlaybackCheckpoint(
                    trackId = id,
                    positionSec = obj.optDouble("position", 0.0).coerceAtLeast(0.0),
                    wasPlaying = obj.optBoolean("wasPlaying", false)
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    // -------------------------------------------------------------------------
    // Lectura de pistas guardadas (5 cintas 80s + canciones importadas)
    // -------------------------------------------------------------------------

    fun getAllTracks(): List<Track> {
        val stored = loadStoredTrackArray()
        val coversDir = File(appContext.filesDir, "covers")
        val coverNames = coversDir.list()?.toHashSet() ?: emptySet()
        val customTracks = mutableListOf<Track>()

        for (i in 0 until stored.length()) {
            val obj = stored.optJSONObject(i) ?: continue
            hydrateTrackModel(obj, coversDir, coverNames)?.let { customTracks.add(it) }
        }
        return DeckCatalog.BUILTIN_80S_TRACKS + customTracks
    }

    fun deleteCustomTrack(trackId: String): List<Track> {
        val stored = loadStoredTrackArray()
        val kept = JSONArray()
        for (i in 0 until stored.length()) {
            val item = stored.optJSONObject(i) ?: continue
            if (item.optString("id") == trackId) {
                val safeId = trackId.replace(Regex("[^A-Za-z0-9_-]"), "")
                File(File(appContext.filesDir, "covers"), "$safeId.jpg").delete()
                val uriStr = item.optString("uri", "")
                if (uriStr.startsWith("file://")) {
                    val path = Uri.parse(uriStr).path
                    val importedRoot = File(appContext.filesDir, "imported_audio").absolutePath
                    if (!path.isNullOrBlank() && path.startsWith(importedRoot)) {
                        File(path).delete()
                    }
                }
            } else {
                kept.put(item)
            }
        }
        saveStoredTrackArray(kept)
        return getAllTracks()
    }

    fun repairMissingCoversAsync() {
        ioExecutor.execute {
            val stored = loadStoredTrackArray()
            val coversDir = File(appContext.filesDir, "covers").apply { mkdirs() }
            var changed = false
            for (i in 0 until stored.length()) {
                val obj = stored.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                val uriStr = obj.optString("uri", "")
                if (id.isBlank() || uriStr.isBlank()) continue
                val safeId = id.replace(Regex("[^A-Za-z0-9_-]"), "")
                val coverFile = File(coversDir, "$safeId.jpg")
                if (coverFile.exists() && coverFile.length() > 0L) continue
                if (obj.optBoolean("coverChecked", false)) continue

                obj.put("coverChecked", true)
                changed = true
                try {
                    val rawBytes = NativeCoverExtractor.extractCoverBytes(appContext, Uri.parse(uriStr))
                    if (rawBytes != null && rawBytes.isNotEmpty()) {
                        val compressed = compressCoverBytes(rawBytes)
                        if (compressed != null && saveCoverFile(safeId, compressed)) {
                            obj.put("hasCover", true)
                            val path = coverFile.absolutePath
                            mainHandler.post { listener?.onCoverRepaired(id, path) }
                        }
                    }
                } catch (_: Exception) {
                }
            }
            if (changed) {
                saveStoredTrackArray(stored)
            }
        }
    }

    // -------------------------------------------------------------------------
    // Importación de URIs, carpetas SAF, MediaStore y escaneo de USB/Memoria
    // -------------------------------------------------------------------------

    fun importPickedUrisAsync(uris: List<Uri>) {
        ioExecutor.execute {
            val created = mutableListOf<JSONObject>()
            var lastFailure: String? = null
            val total = uris.size

            uris.forEachIndexed { index, uri ->
                try {
                    val name = resolveDisplayName(uri)
                    if (isNonAudioFile(name)) return@forEachIndexed
                    postProgress("Importando ${index + 1}/$total: $name")
                    val (resolvedUri, failReason) = makePersistentUri(uri, name)
                    if (resolvedUri == null) {
                        lastFailure = failReason
                        return@forEachIndexed
                    }
                    val mime = (if (resolvedUri.scheme == "content") {
                        appContext.contentResolver.getType(resolvedUri)
                    } else null) ?: ""
                    created.add(buildAndPersistTrackJson(resolvedUri, name, mime))
                } catch (e: Exception) {
                    lastFailure = e.message
                }
            }

            if (created.isEmpty()) {
                postError(lastFailure ?: "No se pudo leer ningún archivo de audio compatible de la selección.")
            } else {
                deliverImportedBatch(created)
            }
        }
    }

    fun importFromDocumentTreeAsync(treeUri: Uri) {
        ioExecutor.execute {
            try {
                postProgress("Leyendo carpeta seleccionada...")
                val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
                val queue = ArrayDeque<String>()
                queue.addLast(treeDocId)
                val found = mutableListOf<Pair<Uri, String>>()
                val visited = HashSet<String>()

                while (queue.isNotEmpty() && found.size < MAX_SCAN_TRACKS) {
                    val parentId = queue.removeFirst()
                    if (!visited.add(parentId)) continue
                    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId)
                    val projection = arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE
                    )
                    try {
                        appContext.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                            val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                            val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                            val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                            while (cursor.moveToNext() && found.size < MAX_SCAN_TRACKS) {
                                val docId = if (idCol >= 0) cursor.getString(idCol) else continue
                                val name = (if (nameCol >= 0) cursor.getString(nameCol) else null) ?: continue
                                val mime = (if (mimeCol >= 0) cursor.getString(mimeCol) else null) ?: ""
                                if (name.startsWith(".")) continue
                                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                                    if (name != "Android") queue.addLast(docId)
                                } else if (isAudioExtension(name) || mime.startsWith("audio/")) {
                                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                                    found.add(docUri to name)
                                }
                            }
                        }
                    } catch (_: Exception) {
                    }
                }

                if (found.isEmpty()) {
                    postError("No se encontraron pistas de audio compatibles en la carpeta seleccionada.")
                    return@execute
                }

                val records = mutableListOf<JSONObject>()
                val total = found.size
                found.forEachIndexed { idx, (docUri, name) ->
                    if (idx % 4 == 0 || idx == total - 1) {
                        postProgress("Importando (${idx + 1}/$total): $name")
                    }
                    val (resolved, _) = makePersistentUri(docUri, name)
                    if (resolved != null) {
                        records.add(buildAndPersistTrackJson(resolved, name, ""))
                    }
                }

                if (records.isEmpty()) {
                    postError("No se pudieron abrir los archivos de la carpeta seleccionada.")
                } else {
                    deliverImportedBatch(records)
                }
            } catch (e: Exception) {
                postError(e.message ?: "Error al leer la carpeta seleccionada.")
            }
        }
    }

    @Suppress("DEPRECATION")
    fun scanDeviceAudioAsync() {
        ioExecutor.execute {
            try {
                postProgress("Escaneando memoria interna y USB...")
                val seenKeys = HashSet<String>()
                val candidates = mutableListOf<ScanCandidate>()
                val volumeNames = getMediaVolumeNames()

                val audioProjection = arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.DISPLAY_NAME,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.ALBUM,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.MIME_TYPE,
                    MediaStore.Audio.Media.DATA
                )

                for (vol in volumeNames) {
                    if (candidates.size >= MAX_SCAN_TRACKS) break
                    try {
                        val audioUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            MediaStore.Audio.Media.getContentUri(vol)
                        } else {
                            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                        }
                        appContext.contentResolver.query(
                            audioUri,
                            audioProjection,
                            null,
                            null,
                            "${MediaStore.Audio.Media.DATE_ADDED} DESC"
                        )?.use { cursor ->
                            val idCol = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
                            val nameCol = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                            val titleCol = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
                            val artistCol = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                            val albumCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                            val durCol = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                            val mimeCol = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                            val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)

                            while (cursor.moveToNext() && candidates.size < MAX_SCAN_TRACKS) {
                                val id = if (idCol >= 0) cursor.getLong(idCol) else -1L
                                if (id < 0L) continue
                                val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null
                                val fileName = (if (nameCol >= 0) cursor.getString(nameCol) else null)
                                    ?: dataPath?.substringAfterLast('/')
                                    ?: continue
                                if (isNonAudioFile(fileName)) continue

                                val realFile = dataPath?.let { File(it) }?.takeIf { isFileReadable(it) }
                                val uri = if (realFile != null) {
                                    if (!seenKeys.add(realFile.canonicalPath)) continue
                                    Uri.fromFile(realFile)
                                } else {
                                    val contentUri = ContentUris.withAppendedId(audioUri, id)
                                    if (!seenKeys.add(contentUri.toString())) continue
                                    contentUri
                                }

                                val durMs = if (durCol >= 0) cursor.getLong(durCol) else 0L
                                candidates.add(
                                    ScanCandidate(
                                        uri = uri,
                                        name = fileName,
                                        mime = (if (mimeCol >= 0) cursor.getString(mimeCol) else null) ?: "",
                                        title = if (titleCol >= 0) cursor.getString(titleCol) else null,
                                        artist = if (artistCol >= 0) cursor.getString(artistCol) else null,
                                        album = if (albumCol >= 0) cursor.getString(albumCol) else null,
                                        durationSec = if (durMs > 1000L) (durMs / 1000L).toInt() else null
                                    )
                                )
                            }
                        }
                    } catch (_: Exception) {
                    }
                }

                // Explorar MediaStore.Files para extensiones (.opus/.flac) que Android no indexa en Audio
                for (vol in volumeNames) {
                    if (candidates.size >= MAX_SCAN_TRACKS) break
                    try {
                        val filesUri = MediaStore.Files.getContentUri(vol)
                        val fileProj = arrayOf(
                            MediaStore.Files.FileColumns._ID,
                            MediaStore.Files.FileColumns.DISPLAY_NAME,
                            MediaStore.Files.FileColumns.MIME_TYPE,
                            MediaStore.Files.FileColumns.DATA
                        )
                        appContext.contentResolver.query(filesUri, fileProj, null, null, null)?.use { cursor ->
                            val idCol = cursor.getColumnIndex(MediaStore.Files.FileColumns._ID)
                            val nameCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                            val mimeCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.MIME_TYPE)
                            val dataCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)

                            while (cursor.moveToNext() && candidates.size < MAX_SCAN_TRACKS) {
                                val id = if (idCol >= 0) cursor.getLong(idCol) else -1L
                                if (id < 0L) continue
                                val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null
                                val fileName = (if (nameCol >= 0) cursor.getString(nameCol) else null)
                                    ?: dataPath?.substringAfterLast('/')
                                    ?: continue
                                if (!isAudioExtension(fileName)) continue

                                val realFile = dataPath?.let { File(it) }?.takeIf { isFileReadable(it) }
                                val uri = if (realFile != null) {
                                    if (!seenKeys.add(realFile.canonicalPath)) continue
                                    Uri.fromFile(realFile)
                                } else {
                                    val contentUri = ContentUris.withAppendedId(filesUri, id)
                                    if (!seenKeys.add(contentUri.toString())) continue
                                    contentUri
                                }

                                candidates.add(
                                    ScanCandidate(
                                        uri = uri,
                                        name = fileName,
                                        mime = (if (mimeCol >= 0) cursor.getString(mimeCol) else null) ?: ""
                                    )
                                )
                            }
                        }
                    } catch (_: Exception) {
                    }
                }

                // Recorrido directo por todas las raíces internas y USB montadas
                for (root in collectStorageRoots()) {
                    if (candidates.size >= MAX_SCAN_TRACKS) break
                    walkAudioDirectory(root, 0, seenKeys, candidates)
                }

                if (candidates.isEmpty()) {
                    if (!hasAllFilesAccess()) {
                        postError("Sin acceso completo al almacenamiento/USB. Pulsa CONCEDER ACCESO A ARCHIVOS o usa EXPLORAR CARPETAS.")
                    } else {
                        postError("No se encontraron archivos de audio en la memoria ni en unidades USB.")
                    }
                    return@execute
                }

                val records = mutableListOf<JSONObject>()
                val total = candidates.size
                candidates.forEachIndexed { idx, cand ->
                    if (idx % 5 == 0 || idx == total - 1) {
                        postProgress("Leyendo pistas (${idx + 1}/$total)...")
                    }
                    records.add(
                        buildAndPersistTrackJson(
                            resolvedUri = cand.uri,
                            name = cand.name,
                            mime = cand.mime,
                            hintTitle = cand.title,
                            hintArtist = cand.artist,
                            hintAlbum = cand.album,
                            hintDurationSec = cand.durationSec
                        )
                    )
                }
                deliverImportedBatch(records)
            } catch (e: Exception) {
                postError(e.message ?: "Error al escanear el almacenamiento.")
            }
        }
    }

    fun importFromPathsAsync(paths: List<String>) {
        ioExecutor.execute {
            try {
                val records = mutableListOf<JSONObject>()
                val fileUris = mutableListOf<Uri>()
                val msItems by lazy { queryMediaStoreAudioItems() }

                for (raw in paths) {
                    val p = raw.trim()
                    if (p.isBlank()) continue
                    when {
                        p == MEDIASTORE_ALL -> {
                            msItems.take(MAX_SCAN_TRACKS).forEach { fileUris.add(it.uri) }
                        }
                        p.startsWith(MEDIASTORE_FOLDER_PREFIX) -> {
                            val folderKey = Uri.decode(p.removePrefix(MEDIASTORE_FOLDER_PREFIX))
                            msItems.filter { it.folderPath == folderKey }
                                .take(MAX_SCAN_TRACKS)
                                .forEach { fileUris.add(it.uri) }
                        }
                        p.startsWith("content://") || p.startsWith("file://") -> {
                            fileUris.add(Uri.parse(p))
                        }
                        else -> {
                            val f = File(p)
                            if (f.isDirectory) {
                                val seen = HashSet<String>()
                                val found = mutableListOf<ScanCandidate>()
                                walkAudioDirectory(f, 0, seen, found)
                                found.forEach { fileUris.add(it.uri) }
                            } else if (f.isFile && isAudioExtension(f.name)) {
                                fileUris.add(Uri.fromFile(f))
                            }
                        }
                    }
                }

                if (fileUris.isEmpty()) {
                    postError("No se encontraron pistas de audio compatibles en la carpeta seleccionada.")
                    return@execute
                }

                val total = fileUris.size
                fileUris.forEachIndexed { idx, uri ->
                    val name = resolveDisplayName(uri)
                    if (idx % 4 == 0 || idx == total - 1) {
                        postProgress("Importando (${idx + 1}/$total): $name")
                    }
                    val (persistent, _) = makePersistentUri(uri, name)
                    if (persistent != null) {
                        val mime = (if (persistent.scheme == "content") {
                            appContext.contentResolver.getType(persistent)
                        } else null) ?: ""
                        records.add(buildAndPersistTrackJson(persistent, name, mime))
                    }
                }

                if (records.isEmpty()) {
                    postError("No se pudieron abrir los archivos seleccionados. Concede permiso de Audio en Ajustes.")
                } else {
                    deliverImportedBatch(records)
                }
            } catch (e: Exception) {
                postError(e.message ?: "Error al importar desde carpeta.")
            }
        }
    }

    // -------------------------------------------------------------------------
    // Explorador nativo de carpetas (Memoria Interna, USB y MediaStore)
    // -------------------------------------------------------------------------

    @Suppress("DEPRECATION")
    fun listStorageDirectory(path: String?): StorageListing {
        val roots = collectStorageRoots().filter { it.exists() && it.isDirectory }
        val extRoot = try {
            Environment.getExternalStorageDirectory()
        } catch (_: Exception) {
            null
        }
        val extRootPath = extRoot?.absolutePath
        val internalListable = extRoot?.listFiles() != null

        val rootItems = mutableListOf<StorageRoot>()
        var hasInternalAdded = false
        roots.forEach { r ->
            val isInternal = extRootPath != null && r.absolutePath == extRootPath
            if (isInternal) {
                hasInternalAdded = true
                rootItems.add(StorageRoot("Memoria Interna", r.absolutePath))
            } else {
                rootItems.add(StorageRoot("USB (${r.name})", r.absolutePath))
            }
        }
        if (!hasInternalAdded || !internalListable) {
            rootItems.add(
                StorageRoot(
                    label = if (hasInternalAdded) "Biblioteca Sistema" else "Memoria Interna",
                    path = MEDIASTORE_ROOT
                )
            )
        }

        val requestedPath = path?.trim().orEmpty()
        val resolvedPath = if (requestedPath.isNotBlank()) {
            requestedPath
        } else {
            val listableUsb = roots.firstOrNull { extRootPath == null || it.absolutePath != extRootPath }
            val listableInternal = roots.firstOrNull { extRootPath != null && it.absolutePath == extRootPath }
            (listableInternal ?: listableUsb)?.absolutePath ?: MEDIASTORE_ROOT
        }

        if (resolvedPath.startsWith(MEDIASTORE_PREFIX)) {
            return buildMediaStoreListing(
                requestedPath = resolvedPath,
                roots = rootItems,
                hasAllFiles = hasAllFilesAccess(),
                hasBasic = hasBasicAudioPermission()
            )
        }

        val targetDir = File(resolvedPath)
        val entries = mutableListOf<StorageEntry>()
        var children = targetDir.listFiles()
        var canList = children != null

        if (children == null && extRootPath != null && targetDir.absolutePath == extRootPath) {
            val sdcardFallback = File("/sdcard").listFiles()
            if (sdcardFallback != null) {
                children = sdcardFallback
                canList = true
            }
        }

        if (children != null) {
            val sorted = children.sortedWith(
                compareBy<File>({ !it.isDirectory }, { it.name.lowercase(Locale.US) })
            )
            for (child in sorted) {
                if (child.name.startsWith(".")) continue
                if (child.isDirectory) {
                    if (child.name == "Android") continue
                    entries.add(StorageEntry(child.name, child.absolutePath, isDirectory = true, sizeBytes = 0L))
                } else if (child.isFile && isAudioExtension(child.name)) {
                    entries.add(StorageEntry(child.name, child.absolutePath, isDirectory = false, sizeBytes = child.length()))
                }
            }
        } else if (extRootPath != null && targetDir.absolutePath == extRootPath) {
            for (subName in listOf("Music", "Download", "Downloads", "Podcasts", "Audiobooks", "Recordings")) {
                val sub = File(targetDir, subName)
                if (sub.exists() && sub.isDirectory && sub.listFiles() != null) {
                    entries.add(StorageEntry(sub.name, sub.absolutePath, isDirectory = true, sizeBytes = 0L))
                    canList = true
                }
            }
        }

        val parentPath = targetDir.parentFile?.takeIf { p ->
            p.exists() && p.listFiles() != null
        }?.absolutePath ?: ""

        val hasAllFiles = hasAllFilesAccess()
        val hasBasic = hasBasicAudioPermission()

        return StorageListing(
            hasAccess = hasAllFiles || hasBasic,
            hasBasicPermission = hasBasic,
            needsRestart = false,
            canList = canList,
            currentPath = targetDir.absolutePath,
            parentPath = parentPath,
            roots = rootItems,
            entries = entries
        )
    }

    // -------------------------------------------------------------------------
    // Utilidades privadas de extracción y persistencia
    // -------------------------------------------------------------------------

    private data class ScanCandidate(
        val uri: Uri,
        val name: String,
        val mime: String,
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val durationSec: Int? = null
    )

    private data class MediaStoreItem(
        val uri: Uri,
        val name: String,
        val folderPath: String,
        val folderLabel: String,
        val size: Long,
        val mime: String
    )

    private data class NativeAudioMeta(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val year: String? = null,
        val durationSec: Int? = null,
        val coverBytes: ByteArray? = null
    )

    private fun getMediaVolumeNames(): List<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                MediaStore.getExternalVolumeNames(appContext).toList().ifEmpty { listOf(MediaStore.VOLUME_EXTERNAL) }
            } catch (_: Exception) {
                listOf(MediaStore.VOLUME_EXTERNAL)
            }
        } else {
            listOf("external")
        }
    }

    private fun buildMediaStoreListing(
        requestedPath: String,
        roots: List<StorageRoot>,
        hasAllFiles: Boolean,
        hasBasic: Boolean
    ): StorageListing {
        val items = queryMediaStoreAudioItems()
        val entries = mutableListOf<StorageEntry>()
        var parentPath = ""

        if (requestedPath == MEDIASTORE_ROOT) {
            if (items.isNotEmpty()) {
                entries.add(StorageEntry("Todas las pistas detectadas (${items.size})", MEDIASTORE_ALL, true, 0L))
                val grouped = LinkedHashMap<String, MutableList<MediaStoreItem>>()
                items.forEach { item ->
                    grouped.getOrPut(item.folderPath) { mutableListOf() }.add(item)
                }
                grouped.entries
                    .sortedBy { it.value.firstOrNull()?.folderLabel?.lowercase(Locale.US) ?: "" }
                    .forEach { (folderPath, list) ->
                        val label = list.firstOrNull()?.folderLabel ?: folderPath
                        entries.add(
                            StorageEntry(
                                name = "$label (${list.size})",
                                path = "$MEDIASTORE_FOLDER_PREFIX${Uri.encode(folderPath)}",
                                isDirectory = true,
                                sizeBytes = 0L
                            )
                        )
                    }
            }
        } else {
            parentPath = MEDIASTORE_ROOT
            val filtered = when {
                requestedPath == MEDIASTORE_ALL -> items
                requestedPath.startsWith(MEDIASTORE_FOLDER_PREFIX) -> {
                    val key = Uri.decode(requestedPath.removePrefix(MEDIASTORE_FOLDER_PREFIX))
                    items.filter { it.folderPath == key }
                }
                else -> emptyList()
            }
            filtered.sortedBy { it.name.lowercase(Locale.US) }.forEach { item ->
                entries.add(StorageEntry(item.name, item.uri.toString(), isDirectory = false, sizeBytes = item.size))
            }
        }

        return StorageListing(
            hasAccess = hasAllFiles || hasBasic,
            hasBasicPermission = hasBasic,
            needsRestart = false,
            canList = hasBasic || hasAllFiles,
            currentPath = requestedPath,
            parentPath = parentPath,
            roots = roots,
            entries = entries
        )
    }

    @Suppress("DEPRECATION")
    private fun queryMediaStoreAudioItems(): List<MediaStoreItem> {
        val out = mutableListOf<MediaStoreItem>()
        val seen = HashSet<String>()
        val volumeNames = getMediaVolumeNames()

        val audioProj = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATA
        )

        for (vol in volumeNames) {
            try {
                val audioUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    MediaStore.Audio.Media.getContentUri(vol)
                } else {
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                }
                appContext.contentResolver.query(
                    audioUri,
                    audioProj,
                    null,
                    null,
                    "${MediaStore.Audio.Media.DATE_ADDED} DESC"
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
                    val nameCol = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                    val mimeCol = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                    val sizeCol = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)
                    val dataCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)

                    while (cursor.moveToNext()) {
                        val id = if (idCol >= 0) cursor.getLong(idCol) else -1L
                        if (id < 0L) continue
                        val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null
                        val fileName = (if (nameCol >= 0) cursor.getString(nameCol) else null)
                            ?: dataPath?.substringAfterLast('/')
                            ?: continue
                        if (isNonAudioFile(fileName)) continue

                        val realFile = dataPath?.let { File(it) }?.takeIf { isFileReadable(it) }
                        val itemUri = if (realFile != null) Uri.fromFile(realFile) else ContentUris.withAppendedId(audioUri, id)
                        val dedupKey = dataPath?.takeIf { it.isNotBlank() } ?: itemUri.toString()
                        if (!seen.add(dedupKey)) continue

                        val folderPath = dataPath?.substringBeforeLast('/', "")?.ifBlank { vol } ?: vol
                        val folderLabel = folderPath.substringAfterLast('/').ifBlank { folderPath }
                        out.add(
                            MediaStoreItem(
                                uri = itemUri,
                                name = fileName,
                                folderPath = folderPath,
                                folderLabel = folderLabel,
                                size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L,
                                mime = (if (mimeCol >= 0) cursor.getString(mimeCol) else null) ?: ""
                            )
                        )
                    }
                }
            } catch (_: Exception) {
            }
        }
        return out
    }

    @Suppress("DEPRECATION")
    private fun collectStorageRoots(): LinkedHashSet<File> {
        val roots = LinkedHashSet<File>()
        val seenCanonical = HashSet<String>()
        val extRoot = try {
            Environment.getExternalStorageDirectory()
        } catch (_: Exception) {
            null
        }
        val extCanonical = try {
            extRoot?.canonicalPath
        } catch (_: Exception) {
            extRoot?.absolutePath
        }

        fun addIfUsable(dir: File?) {
            if (dir == null || !dir.exists() || !dir.isDirectory) return
            if (dir.listFiles() == null) return
            val canon = try {
                dir.canonicalPath
            } catch (_: Exception) {
                dir.absolutePath
            }
            if (seenCanonical.add(canon)) roots.add(dir)
        }

        addIfUsable(extRoot)

        try {
            val sm = appContext.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
            sm?.storageVolumes?.forEach { volume ->
                if (volume.state == Environment.MEDIA_MOUNTED || volume.state == Environment.MEDIA_MOUNTED_READ_ONLY) {
                    val dir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        volume.directory
                    } else {
                        try {
                            volume.javaClass.getMethod("getPathFile").invoke(volume) as? File
                        } catch (_: Exception) {
                            try {
                                (volume.javaClass.getMethod("getPath").invoke(volume) as? String)?.let { File(it) }
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }
                    addIfUsable(dir)
                }
            }
        } catch (_: Exception) {
        }

        File("/storage").listFiles()?.forEach { child ->
            if (child.isDirectory && child.name != "self" && child.name != "emulated") {
                addIfUsable(child)
            }
        }

        for (carMount in listOf("/mnt/usb_storage", "/mnt/udisk", "/udisk", "/usb")) {
            val dir = File(carMount)
            val canon = try {
                dir.canonicalPath
            } catch (_: Exception) {
                dir.absolutePath
            }
            if (canon != extCanonical && dir.exists() && dir.isDirectory && (dir.listFiles()?.isNotEmpty() == true)) {
                addIfUsable(dir)
            }
        }

        try {
            File("/proc/mounts").bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    val parts = line.split(" ")
                    if (parts.size >= 3) {
                        val mountPoint = parts[1].replace("\\040", " ")
                        val fsType = parts[2].lowercase(Locale.US)
                        val isUsbFs = fsType in setOf("vfat", "exfat", "ntfs", "texfat", "sdfat", "ufsd", "fuseblk")
                        val isExternalPath = (mountPoint.startsWith("/storage/") &&
                            !mountPoint.startsWith("/storage/emulated") &&
                            !mountPoint.startsWith("/storage/self")) ||
                            mountPoint.startsWith("/mnt/usb") ||
                            mountPoint.startsWith("/udisk")
                        if (isUsbFs && isExternalPath) addIfUsable(File(mountPoint))
                    }
                }
            }
        } catch (_: Exception) {
        }

        return roots
    }

    private fun walkAudioDirectory(
        dir: File,
        depth: Int,
        seenKeys: MutableSet<String>,
        out: MutableList<ScanCandidate>
    ) {
        if (depth > 6 || out.size >= MAX_SCAN_TRACKS) return
        val name = dir.name
        if (name.startsWith(".") || name == "Android" || name == "DCIM" || name == "Pictures" ||
            name == "Alarms" || name == "Notifications" || name == "Ringtones"
        ) {
            return
        }
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (out.size >= MAX_SCAN_TRACKS) break
            if (child.isDirectory) {
                walkAudioDirectory(child, depth + 1, seenKeys, out)
            } else if (child.isFile && child.length() > 16384L && isAudioExtension(child.name)) {
                val canon = try {
                    child.canonicalPath
                } catch (_: Exception) {
                    child.absolutePath
                }
                if (seenKeys.add(canon) && isFileReadable(child)) {
                    out.add(ScanCandidate(Uri.fromFile(child), child.name, ""))
                }
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        resolveRealFileFromContentUri(uri)?.let { real ->
            if (real.name.isNotBlank()) return real.name
        }
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            return File(uri.path!!).name.ifBlank { "Pista_Local.mp3" }
        }
        try {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        } catch (_: Exception) {
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "Pista_Local.mp3"
    }

    @Suppress("DEPRECATION")
    private fun resolveRealFileFromContentUri(uri: Uri): File? {
        if ((uri.scheme == "file" || uri.scheme == null) && !uri.path.isNullOrBlank()) {
            val f = File(uri.path!!)
            if (f.exists() && f.isFile) return f
        }

        val rawPath = Uri.decode(uri.path ?: "")
        if (rawPath.isNotBlank()) {
            for (anchor in listOf("/storage/", "/mnt/", "/sdcard/", "/udisk/", "/usb/")) {
                val idx = rawPath.indexOf(anchor)
                if (idx >= 0) {
                    val f = File(rawPath.substring(idx))
                    if (f.exists() && f.isFile) return f
                }
            }
            for (prefix in listOf("/external_files/", "/external/", "/root/")) {
                if (rawPath.startsWith(prefix)) {
                    val rel = rawPath.removePrefix(prefix)
                    val extRoot = try { Environment.getExternalStorageDirectory() } catch (_: Exception) { null }
                    if (extRoot != null) {
                        val candidate = File(extRoot, rel)
                        if (candidate.exists() && candidate.isFile) return candidate
                    }
                }
            }
        }

        if (uri.authority == "com.android.externalstorage.documents") {
            try {
                val docId = DocumentsContract.getDocumentId(uri)
                val split = docId.split(":", limit = 2)
                if (split.size == 2) {
                    val vol = split[0]
                    val rel = split[1]
                    val candidate = if (vol.equals("primary", ignoreCase = true)) {
                        File(Environment.getExternalStorageDirectory(), rel)
                    } else {
                        listOf(
                            File("/storage/$vol/$rel"),
                            File("/mnt/media_rw/$vol/$rel"),
                            File("/mnt/usb_storage/$vol/$rel")
                        ).firstOrNull { it.exists() && it.isFile }
                    }
                    if (candidate != null && candidate.exists() && candidate.isFile) return candidate
                }
            } catch (_: Exception) {
            }
        }

        if (uri.scheme != "content") return null
        try {
            appContext.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                    if (idx >= 0) {
                        val path = cursor.getString(idx)
                        if (!path.isNullOrBlank()) {
                            val f = File(path)
                            if (f.exists() && f.isFile) return f
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return null
    }

    private fun isFileReadable(file: File): Boolean {
        if (!file.exists() || !file.isFile) return false
        return try {
            FileInputStream(file).use { true }
        } catch (_: Exception) {
            false
        }
    }

    private fun makePersistentUri(uri: Uri, displayName: String): Pair<Uri?, String?> {
        resolveRealFileFromContentUri(uri)?.let { realFile ->
            if (isFileReadable(realFile)) return Uri.fromFile(realFile) to null
        }

        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val f = File(uri.path!!)
            return if (isFileReadable(f)) uri to null else null to "Sin permiso de lectura para ${f.name}"
        }
        if (uri.scheme == null && !uri.path.isNullOrBlank()) {
            val f = File(uri.path!!)
            return if (isFileReadable(f)) Uri.fromFile(f) to null else null to "No se puede leer ${f.name}"
        }

        try {
            appContext.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            return uri to null
        } catch (_: Exception) {
        }

        return try {
            val dir = File(appContext.filesDir, "imported_audio").apply { mkdirs() }
            val ext = displayName.substringAfterLast('.', "mp3")
                .replace(Regex("[^A-Za-z0-9]"), "")
                .ifBlank { "mp3" }
            val hash = UUID.nameUUIDFromBytes(uri.toString().toByteArray()).toString().take(12)
            val destFile = File(dir, "$hash.$ext")
            if (!destFile.exists() || destFile.length() == 0L) {
                val input = appContext.contentResolver.openInputStream(uri)
                    ?: return null to "No se pudo abrir flujo para $displayName"
                input.use { src ->
                    FileOutputStream(destFile).use { dst ->
                        src.copyTo(dst, 65536)
                    }
                }
            }
            if (destFile.exists() && destFile.length() > 0L) {
                Uri.fromFile(destFile) to null
            } else {
                null to "Archivo vacío: $displayName"
            }
        } catch (_: SecurityException) {
            null to "Este explorador bloqueó el acceso (${uri.authority}). Usa EXPLORAR CARPETAS dentro de la app."
        } catch (e: Exception) {
            null to (e.message ?: "Error al abrir $displayName")
        }
    }

    private fun compressCoverBytes(rawPic: ByteArray): ByteArray? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawPic, 0, rawPic.size, bounds)
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            var sampleSize = 1
            while (maxDim / sampleSize > 384) sampleSize *= 2
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bitmap = BitmapFactory.decodeByteArray(rawPic, 0, rawPic.size, decodeOpts) ?: return rawPic
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 84, out)
            bitmap.recycle()
            out.toByteArray()
        } catch (_: Exception) {
            rawPic
        }
    }

    private fun saveCoverFile(trackId: String, bytes: ByteArray): Boolean {
        return try {
            val safeId = trackId.replace(Regex("[^A-Za-z0-9_-]"), "")
            val coversDir = File(appContext.filesDir, "covers").apply { mkdirs() }
            val file = File(coversDir, "$safeId.jpg")
            FileOutputStream(file).use { it.write(bytes) }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun extractMetadataViaRetriever(uri: Uri): NativeAudioMeta {
        val retriever = MediaMetadataRetriever()
        return try {
            var opened = false
            if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                try {
                    FileInputStream(File(uri.path!!)).use { fis ->
                        retriever.setDataSource(fis.fd)
                        opened = true
                    }
                } catch (_: Exception) {
                }
            }
            if (!opened) {
                try {
                    retriever.setDataSource(appContext, uri)
                    opened = true
                } catch (_: Exception) {
                }
            }
            var picBytes = if (opened) retriever.embeddedPicture else null
            if (!opened || picBytes == null || picBytes.isEmpty()) {
                try {
                    appContext.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                        retriever.setDataSource(pfd.fileDescriptor)
                        opened = true
                        picBytes = retriever.embeddedPicture
                    }
                } catch (_: Exception) {
                }
            }
            if (picBytes == null || picBytes!!.isEmpty()) {
                picBytes = NativeCoverExtractor.extractCoverBytes(appContext, uri)
            }

            val title = if (opened) retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE) else null
            val artist = if (opened) {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
            } else null
            val album = if (opened) retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM) else null
            val rawYear = if (opened) {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)
                    ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
            } else null
            val durationMs = if (opened) {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            } else null
            val compressedCover = if (picBytes != null && picBytes!!.isNotEmpty()) {
                compressCoverBytes(picBytes!!)
            } else null

            NativeAudioMeta(
                title = title?.takeIf { it.isNotBlank() },
                artist = artist?.takeIf { it.isNotBlank() },
                album = album?.takeIf { it.isNotBlank() },
                year = rawYear?.take(4)?.takeIf { it.isNotBlank() },
                durationSec = durationMs?.let { (it / 1000L).toInt().coerceAtLeast(1) },
                coverBytes = compressedCover
            )
        } catch (_: Exception) {
            NativeAudioMeta()
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }
    }

    private fun parseFilenameTitleArtist(name: String): Pair<String, String> {
        val base = name.substringBeforeLast('.').replace('_', ' ').trim()
        val idx = base.indexOf(" - ")
        return if (idx > 0) {
            base.substring(0, idx).trim() to base.substring(idx + 3).trim()
        } else {
            "Cinta Personal" to (base.ifBlank { "Pista Local" })
        }
    }

    private fun buildAndPersistTrackJson(
        resolvedUri: Uri,
        name: String,
        mime: String,
        hintTitle: String? = null,
        hintArtist: String? = null,
        hintAlbum: String? = null,
        hintDurationSec: Int? = null
    ): JSONObject {
        val uriStr = resolvedUri.toString()
        val deterministicId = "native_" + UUID.nameUUIDFromBytes(uriStr.toByteArray()).toString().replace("-", "").take(16)
        val meta = extractMetadataViaRetriever(resolvedUri)
        val (fallbackArtist, fallbackTitle) = parseFilenameTitleArtist(name)
        val ext = name.substringAfterLast('.', "AUDIO").uppercase(Locale.US)

        val title = meta.title ?: hintTitle?.takeIf { it.isNotBlank() } ?: fallbackTitle
        val artist = meta.artist ?: hintArtist?.takeIf { it.isNotBlank() } ?: fallbackArtist
        val album = meta.album ?: hintAlbum?.takeIf { it.isNotBlank() } ?: "Biblioteca Local · $ext"
        val year = meta.year ?: ext
        val duration = meta.durationSec ?: hintDurationSec ?: 180

        val hasCover: Boolean = if (meta.coverBytes != null && meta.coverBytes.isNotEmpty()) {
            saveCoverFile(deterministicId, meta.coverBytes)
        } else {
            val existingCover = File(File(appContext.filesDir, "covers"), "$deterministicId.jpg")
            existingCover.exists() && existingCover.length() > 0L
        }

        return JSONObject().apply {
            put("id", deterministicId)
            put("uri", uriStr)
            put("name", name)
            put("mime", mime)
            put("fileExt", ext)
            put("title", title)
            put("artist", artist)
            put("album", album)
            put("year", year)
            put("duration", duration)
            put("hasCover", hasCover)
            put("coverChecked", true)
            put("addedAt", System.currentTimeMillis())
        }
    }

    private fun hydrateTrackModel(
        obj: JSONObject,
        coversDir: File,
        cachedCoverNames: Set<String>
    ): Track? {
        val id = obj.optString("id", "")
        val uriStr = obj.optString("uri", "")
        if (id.isBlank() || uriStr.isBlank()) return null

        val safeId = id.replace(Regex("[^A-Za-z0-9_-]"), "")
        val coverFileName = "$safeId.jpg"
        val coverPath = if (coverFileName in cachedCoverNames) {
            File(coversDir, coverFileName).absolutePath
        } else null

        val nameExt = obj.optString("name", "").substringAfterLast('.', "")
            .ifBlank { Uri.parse(uriStr).lastPathSegment?.substringAfterLast('.', "") ?: "" }
            .uppercase(Locale.US)
            .ifBlank { "AUDIO" }
        val fileExt = obj.optString("fileExt", "").ifBlank { nameExt }

        val tapeType = when (fileExt) {
            "FLAC", "WAV", "AIFF", "ALAC" -> "METAL IV · HI-RES"
            "OPUS", "OGG", "M4A" -> "CrO2 70μs · DIGITAL"
            else -> "NORMAL I · $fileExt"
        }

        return Track(
            id = id,
            title = obj.optString("title", "Pista Local"),
            artist = obj.optString("artist", "Archivo Local"),
            album = obj.optString("album", "Biblioteca USB"),
            year = obj.optString("year", fileExt),
            tapeType = tapeType,
            fileExt = fileExt,
            durationSec = obj.optInt("duration", 180).coerceAtLeast(1),
            isCustom = true,
            audioUri = Uri.parse(uriStr),
            coverPath = coverPath
        )
    }

    private fun deliverImportedBatch(records: List<JSONObject>) {
        val existing = loadStoredTrackArray()
        val byId = LinkedHashMap<String, JSONObject>()
        for (i in 0 until existing.length()) {
            val item = existing.optJSONObject(i) ?: continue
            val id = item.optString("id")
            if (id.isNotBlank()) byId[id] = item
        }
        val coversDir = File(appContext.filesDir, "covers").apply { mkdirs() }
        val coverNames = coversDir.list()?.toHashSet() ?: emptySet()
        val importedModels = mutableListOf<Track>()

        for (rec in records) {
            val id = rec.optString("id")
            if (id.isNotBlank()) {
                byId[id] = rec
                val safeId = id.replace(Regex("[^A-Za-z0-9_-]"), "")
                val namesWithNew = if (File(coversDir, "$safeId.jpg").exists()) {
                    coverNames + "$safeId.jpg"
                } else coverNames
                hydrateTrackModel(rec, coversDir, namesWithNew)?.let { importedModels.add(it) }
            }
        }
        val updated = JSONArray()
        byId.values.forEach { updated.put(it) }
        saveStoredTrackArray(updated)

        val fullList = getAllTracks()
        mainHandler.post {
            listener?.onTracksImported(importedModels, fullList)
        }
    }

    private fun loadStoredTrackArray(): JSONArray {
        val raw = prefs.getString(KEY_TRACKS_JSON, null) ?: return JSONArray()
        return try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
    }

    private fun saveStoredTrackArray(arr: JSONArray) {
        prefs.edit().putString(KEY_TRACKS_JSON, arr.toString()).apply()
    }

    private fun postProgress(msg: String) {
        mainHandler.post { listener?.onScanProgress(msg) }
    }

    private fun postError(msg: String) {
        mainHandler.post { listener?.onImportError(msg) }
    }

    private fun isAudioExtension(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return ext in AUDIO_EXTENSIONS
    }

    private fun isNonAudioFile(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return ext in NON_AUDIO_EXTENSIONS
    }

    companion object {
        private const val PREFS_NAME = "klangwerk84_native_tracks"
        private const val KEY_TRACKS_JSON = "tracks_v1"
        private const val KEY_SETTINGS_JSON = "deck_settings_v2"
        private const val KEY_PLAYBACK_CHECKPOINT = "playback_checkpoint_v1"
        const val MEDIASTORE_PREFIX = "mediastore://"
        const val MEDIASTORE_ROOT = "mediastore://roots"
        const val MEDIASTORE_ALL = "mediastore://all"
        const val MEDIASTORE_FOLDER_PREFIX = "mediastore://folder?key="
        private const val MAX_SCAN_TRACKS = 400

        private val AUDIO_EXTENSIONS = setOf(
            "mp3", "m4a", "m4b", "m4p", "mp4", "aac", "adts",
            "ogg", "oga", "opus", "flac", "wav", "wave",
            "webm", "weba", "mka", "wma", "aiff", "aif", "aifc",
            "caf", "amr", "3gp", "3gpp", "alac", "ac3", "eac3"
        )

        private val NON_AUDIO_EXTENSIONS = setOf(
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "svg",
            "pdf", "txt", "doc", "docx", "zip", "rar", "7z",
            "apk", "json", "xml", "html", "db", "nomedia"
        )
    }
}
