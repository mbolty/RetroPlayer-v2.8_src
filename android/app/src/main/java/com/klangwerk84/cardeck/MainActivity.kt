package com.klangwerk84.cardeck

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Parcelable
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var localMediaHandler: LocalMediaRequestHandler
    private var rootContainer: FrameLayout? = null
    private var splashView: CassetteSplashView? = null
    private var splashDismissed = false
    private var splashStartMs = 0L

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingNativeAudioPick = false
    private var pendingPermissionAction: String? = null
    private var pendingAfterSettingsAction: String? = null
    private var pendingRetryUris: List<Uri>? = null
    private var webPageLoaded = false
    private var systemReceiverRegistered = false

    @Volatile
    private var pendingImportedTracksJson: String? = null
    @Volatile
    private var pendingWakeAudioReset = false

    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val prefs by lazy {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val systemPowerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF,
                Intent.ACTION_SHUTDOWN,
                "android.intent.action.QUICKBOOT_POWEROFF",
                "com.htc.intent.action.QUICKBOOT_POWEROFF" -> {
                    pendingWakeAudioReset = true
                    suspendAudioForSystemEvent(pauseWebView = true)
                }
                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                    suspendAudioForSystemEvent(pauseWebView = false)
                }
                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_USER_PRESENT -> {
                    handleWakeFromSystemEvent()
                }
            }
        }
    }

    private fun suspendAudioForSystemEvent(pauseWebView: Boolean) {
        runOnUiThread {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            try {
                stopService(Intent(this, AudioPlaybackService::class.java))
            } catch (_: Exception) {
            }
            if (::webView.isInitialized) {
                webView.evaluateJavascript(
                    "window.__onNativeSuspendAudio && window.__onNativeSuspendAudio();",
                    null
                )
                if (pauseWebView) {
                    webView.postDelayed({
                        if (::webView.isInitialized && pendingWakeAudioReset) {
                            webView.onPause()
                            webView.pauseTimers()
                        }
                    }, 90L)
                }
            }
        }
    }

    private fun handleWakeFromSystemEvent() {
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.onResume()
                webView.resumeTimers()
                if (pendingWakeAudioReset) {
                    pendingWakeAudioReset = false
                    webView.evaluateJavascript(
                        "window.__onNativeWakeFromSleep && window.__onNativeWakeFromSleep();",
                        null
                    )
                }
            }
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            val action = pendingPermissionAction
            pendingPermissionAction = null
            dispatchStorageAccessState()
            when (action) {
                ACTION_SCAN -> {
                    if (hasBasicAudioPermission() || hasAllFilesAccess()) {
                        scanDeviceAudioInternal()
                    } else {
                        dispatchError("Concede permiso de almacenamiento/audio para escanear USB y memoria interna.")
                    }
                }
                ACTION_REQUEST_ALL_ACCESS -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
                        launchAllFilesSettings(ACTION_REFRESH_BROWSER)
                    } else {
                        dispatchStorageAccessState()
                    }
                }
                ACTION_RETRY_PICK -> {
                    val uris = pendingRetryUris
                    pendingRetryUris = null
                    if (!uris.isNullOrEmpty()) {
                        importPickedUris(uris, allowPermissionRetry = false)
                    } else {
                        dispatchJs("window.__onNativeAudioCancelled && window.__onNativeAudioCancelled();")
                    }
                }
            }
        }

    private val folderTreeLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val treeUri = result.data?.data
            if (result.resultCode != Activity.RESULT_OK || treeUri == null) {
                dispatchJs("window.__onNativeAudioCancelled && window.__onNativeAudioCancelled();")
                return@registerForActivityResult
            }
            try {
                contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            importFromDocumentTree(treeUri)
        }

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uris = extractUrisFromResult(result.data)

            val callback = filePathCallback
            if (!pendingNativeAudioPick && callback != null) {
                filePathCallback = null
                callback.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
                return@registerForActivityResult
            }

            pendingNativeAudioPick = false
            filePathCallback = null

            if (uris.isEmpty()) {
                if (result.resultCode == Activity.RESULT_OK) {
                    dispatchError("El selector externo no devolvió archivos. Usa EXPLORAR CARPETAS o ELEGIR CARPETA (ANDROID).")
                } else {
                    dispatchJs("window.__onNativeAudioCancelled && window.__onNativeAudioCancelled();")
                }
            } else {
                importPickedUris(uris, allowPermissionRetry = true)
            }
        }

    private fun requiredAudioPermissions(): Array<String> {
        val targetSdk = applicationInfo.targetSdkVersion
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

    private fun hasBasicAudioPermission(): Boolean {
        val readExt = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val readAudio = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.READ_MEDIA_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            return readExt || readAudio
        }
        return readExt
    }

    private fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            hasBasicAudioPermission()
        }
    }

    private fun dispatchStorageAccessState() {
        val granted = hasAllFilesAccess() && hasBasicAudioPermission()
        dispatchJs("window.__onStorageAccessState && window.__onStorageAccessState($granted);")
    }

    private fun runPendingSettingsAction() {
        val action = pendingAfterSettingsAction ?: return
        pendingAfterSettingsAction = null
        when (action) {
            ACTION_SCAN -> scanDeviceAudioInternal()
            ACTION_REFRESH_BROWSER -> dispatchStorageAccessState()
        }
    }

    private fun launchAllFilesSettings(afterAction: String?) {
        pendingAfterSettingsAction = afterAction
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val perApp = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:$packageName")
            }
            try {
                startActivity(perApp)
                return
            } catch (_: Exception) {
            }
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                return
            } catch (_: Exception) {
            }
        }
        runPendingSettingsAction()
    }

    private fun requestAllFilesAccessInternal(afterAction: String?) {
        pendingAfterSettingsAction = afterAction
        if (!hasBasicAudioPermission()) {
            pendingPermissionAction = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
                ACTION_REQUEST_ALL_ACCESS
            } else {
                afterAction ?: ACTION_REFRESH_BROWSER
            }
            permissionLauncher.launch(requiredAudioPermissions())
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (Environment.isExternalStorageManager()) {
                runPendingSettingsAction()
                return
            }
            launchAllFilesSettings(afterAction)
            return
        }
        runPendingSettingsAction()
    }

    private fun restartAppInternal() {
        try {
            val launch = packageManager.getLaunchIntentForPackage(packageName)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                startActivity(launch)
            }
        } catch (_: Exception) {
        }
        finishAffinity()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    @Suppress("DEPRECATION")
    private fun addUriOrPath(target: LinkedHashSet<Uri>, value: Any?) {
        when (value) {
            is Uri -> target.add(value)
            is String -> {
                val trimmed = value.trim()
                if (trimmed.isNotBlank()) {
                    if (trimmed.startsWith("/")) {
                        target.add(Uri.fromFile(File(trimmed)))
                    } else if (trimmed.startsWith("file://") || trimmed.startsWith("content://")) {
                        target.add(Uri.parse(trimmed))
                    }
                }
            }
            is ArrayList<*> -> value.forEach { addUriOrPath(target, it) }
            is Array<*> -> value.forEach { addUriOrPath(target, it) }
            is Parcelable -> if (value is Bundle) {
                for (k in value.keySet()) {
                    addUriOrPath(target, value.get(k))
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun extractUrisFromResult(data: Intent?): List<Uri> {
        if (data == null) return emptyList()
        val uris = LinkedHashSet<Uri>()

        val clipData = data.clipData
        if (clipData != null) {
            for (i in 0 until clipData.itemCount) {
                clipData.getItemAt(i).uri?.let { uris.add(it) }
                clipData.getItemAt(i).text?.toString()?.let { addUriOrPath(uris, it) }
            }
        }

        data.data?.let { uris.add(it) }
        if (uris.isEmpty()) {
            data.dataString?.let { addUriOrPath(uris, it) }
        }

        try {
            data.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.addAll(it) }
        } catch (_: Exception) {
        }

        try {
            data.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.add(it) }
        } catch (_: Exception) {
        }

        val extras = data.extras
        if (extras != null) {
            for (key in extras.keySet()) {
                try {
                    addUriOrPath(uris, extras.get(key))
                } catch (_: Exception) {
                }
            }
        }

        return uris.toList()
    }

    private fun findDocumentsUiPackage(): String? {
        val candidates = listOf("com.google.android.documentsui", "com.android.documentsui")
        for (pkg in candidates) {
            try {
                val probe = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                    setPackage(pkg)
                }
                if (probe.resolveActivity(packageManager) != null) return pkg
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun buildAudioPickerIntent(forceDocumentsUi: Boolean = true): Intent {
        val docsPkg = if (forceDocumentsUi) findDocumentsUiPackage() else null
        return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            if (docsPkg != null) {
                setPackage(docsPkg)
            }
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf(
                    "audio/*",
                    "application/ogg",
                    "application/x-ogg",
                    "application/octet-stream"
                )
            )
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
    }

    private fun buildGetContentIntent(mimeType: String = "*/*"): Intent {
        return Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            type = mimeType
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
    }

    private fun launchAudioPickerInternal(preferGetContent: Boolean = false) {
        pendingNativeAudioPick = true
        val docsPkg = if (!preferGetContent) findDocumentsUiPackage() else null
        val primary = if (docsPkg != null) {
            buildAudioPickerIntent(forceDocumentsUi = true)
        } else {
            Intent.createChooser(buildGetContentIntent("audio/*"), "Seleccionar explorador de música")
        }
        try {
            fileChooserLauncher.launch(primary)
        } catch (_: Exception) {
            try {
                fileChooserLauncher.launch(
                    Intent.createChooser(buildGetContentIntent("*/*"), "Seleccionar archivos de audio")
                )
            } catch (_: Exception) {
                try {
                    fileChooserLauncher.launch(buildGetContentIntent("*/*"))
                } catch (e: Exception) {
                    pendingNativeAudioPick = false
                    dispatchError(e.message ?: "No se pudo abrir el selector de archivos")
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
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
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

        // 1) Parse ES File Explorer / GenericFileProvider / FileProvider embedded filesystem paths directly
        // e.g. content://com.techyinc.inc.esfilemanager.utils.GenericFileProvider/external_files/Music/song.mp3
        // or content://.../storage/emulated/0/Music/song.mp3 or /mnt/usb_storage/...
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
                    val extRoot = try {
                        Environment.getExternalStorageDirectory()
                    } catch (_: Exception) {
                        null
                    }
                    if (extRoot != null) {
                        val candidate = File(extRoot, rel)
                        if (candidate.exists() && candidate.isFile) return candidate
                    }
                }
            }
        }

        // 2) Parse Android ExternalStorageProvider document URIs (primary:..., UUID:...)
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
            contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { cursor ->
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
        // Check direct real file first (also bypasses unexported ES File Explorer GenericFileProvider!)
        resolveRealFileFromContentUri(uri)?.let { realFile ->
            if (isFileReadable(realFile)) {
                return Uri.fromFile(realFile) to null
            }
        }

        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val f = File(uri.path!!)
            return if (isFileReadable(f)) uri to null else null to "Sin permiso de lectura para ${f.name}"
        }
        if (uri.scheme == null && !uri.path.isNullOrBlank()) {
            val f = File(uri.path!!)
            return if (isFileReadable(f)) Uri.fromFile(f) to null else null to "No se puede leer ${f.name}"
        }

        // Try taking SAF persistable permission
        try {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            return uri to null
        } catch (_: Exception) {
        }

        // Fallback: copy stream once from temporary content:// grant into app storage
        return try {
            val dir = File(filesDir, "imported_audio").apply { mkdirs() }
            val ext = displayName.substringAfterLast('.', "mp3")
                .replace(Regex("[^A-Za-z0-9]"), "")
                .ifBlank { "mp3" }
            val hash = UUID.nameUUIDFromBytes(uri.toString().toByteArray()).toString().take(12)
            val destFile = File(dir, "${hash}.$ext")
            if (!destFile.exists() || destFile.length() == 0L) {
                val input = contentResolver.openInputStream(uri)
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
        } catch (e: SecurityException) {
            null to "Este explorador bloqueó el acceso (${uri.authority}). Usa EXPLORAR CARPETAS dentro de la app."
        } catch (e: Exception) {
            null to (e.message ?: "Error al abrir $displayName")
        }
    }

    private data class NativeAudioMeta(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val year: String? = null,
        val durationSec: Int? = null,
        val coverBytes: ByteArray? = null
    )

    private fun compressCoverBytes(rawPic: ByteArray): ByteArray? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawPic, 0, rawPic.size, bounds)
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            var sampleSize = 1
            while (maxDim / sampleSize > 384) {
                sampleSize *= 2
            }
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
            val coversDir = File(filesDir, "covers").apply { mkdirs() }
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
                    opened = false
                }
            }

            if (!opened) {
                try {
                    retriever.setDataSource(this, uri)
                    opened = true
                } catch (_: Exception) {
                    opened = false
                }
            }

            var picBytes = if (opened) retriever.embeddedPicture else null
            if (!opened || picBytes == null || picBytes.isEmpty()) {
                try {
                    contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                        retriever.setDataSource(pfd.fileDescriptor)
                        opened = true
                        picBytes = retriever.embeddedPicture
                    }
                } catch (_: Exception) {
                }
            }

            if (picBytes == null || picBytes!!.isEmpty()) {
                picBytes = NativeCoverExtractor.extractCoverBytes(this, uri)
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
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun buildStreamUrl(uriString: String): String {
        val encoded = URLEncoder.encode(uriString, "UTF-8")
        return "https://appassets.androidplatform.net/local-audio?uri=$encoded"
    }

    private fun buildCoverUrl(trackId: String): String {
        val encoded = URLEncoder.encode(trackId, "UTF-8")
        return "https://appassets.androidplatform.net/local-cover?id=$encoded"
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

    private fun loadStoredTrackArray(): JSONArray {
        val raw = prefs.getString(KEY_TRACKS_JSON, null) ?: return JSONArray()
        return try {
            JSONArray(raw)
        } catch (_: Exception) {
            JSONArray()
        }
    }

    private fun saveStoredTrackArray(arr: JSONArray) {
        prefs.edit().putString(KEY_TRACKS_JSON, arr.toString()).apply()
    }

    private fun hydrateTrackForWeb(
        obj: JSONObject,
        verifyFileExists: Boolean = true,
        cachedCoverNames: Set<String>? = null,
        mutateInPlace: Boolean = false
    ): JSONObject? {
        val uriStr = obj.optString("uri", "")
        if (uriStr.isBlank()) return null
        if (verifyFileExists) {
            val uri = Uri.parse(uriStr)
            if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                val f = File(uri.path!!)
                if (!f.exists()) return null
            }
        }

        val id = obj.optString("id", "")
        val safeId = id.replace(Regex("[^A-Za-z0-9_-]"), "")
        val hasCover = if (cachedCoverNames != null) {
            "$safeId.jpg" in cachedCoverNames
        } else {
            val coverFile = File(File(filesDir, "covers"), "$safeId.jpg")
            coverFile.exists() && coverFile.length() > 0L
        }

        val nameExt = obj.optString("name", "").substringAfterLast('.', "")
            .ifBlank { Uri.parse(uriStr).lastPathSegment?.substringAfterLast('.', "") ?: "" }
            .uppercase(Locale.US)
            .ifBlank { "AUDIO" }

        val target = if (mutateInPlace) obj else JSONObject(obj.toString())
        return target.apply {
            put("audioUrl", buildStreamUrl(uriStr))
            put("fileExt", obj.optString("fileExt", "").ifBlank { nameExt })
            put("hasCover", hasCover)
            if (hasCover) {
                put("coverUrl", buildCoverUrl(safeId))
            } else {
                remove("coverUrl")
            }
        }
    }

    private fun buildAndPersistTrack(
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
            val existingCover = File(File(filesDir, "covers"), "$deterministicId.jpg")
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

    private fun mergeAndPersistTracks(newRecords: List<JSONObject>): JSONArray {
        val existing = loadStoredTrackArray()
        val byId = LinkedHashMap<String, JSONObject>()
        for (i in 0 until existing.length()) {
            val item = existing.optJSONObject(i) ?: continue
            val id = item.optString("id")
            if (id.isNotBlank()) byId[id] = item
        }
        val importedForWeb = JSONArray()
        for (rec in newRecords) {
            val id = rec.optString("id")
            if (id.isNotBlank()) {
                byId[id] = rec
                hydrateTrackForWeb(rec)?.let { importedForWeb.put(it) }
            }
        }
        val updated = JSONArray()
        byId.values.forEach { updated.put(it) }
        saveStoredTrackArray(updated)
        return importedForWeb
    }

    private fun deliverImportedBatch(records: List<JSONObject>) {
        val webArray = mergeAndPersistTracks(records)
        pendingImportedTracksJson = webArray.toString()
        dispatchJs("window.__onNativeTracksReady && window.__onNativeTracksReady();")
    }

    private fun importPickedUris(uris: List<Uri>, allowPermissionRetry: Boolean) {
        ioExecutor.execute {
            val createdRecords = mutableListOf<JSONObject>()
            var lastFailure: String? = null
            var needsStorageAccess = false
            val total = uris.size

            uris.forEachIndexed { index, uri ->
                try {
                    val name = resolveDisplayName(uri)
                    if (isNonAudioFile(name)) return@forEachIndexed
                    dispatchProgress("Importando ${index + 1}/$total: $name")
                    val (resolvedUri, failReason) = makePersistentUri(uri, name)
                    if (resolvedUri == null) {
                        lastFailure = failReason
                        if (!hasAllFilesAccess() && (uri.scheme == "file" || uri.authority?.contains("esfilemanager", true) == true)) {
                            needsStorageAccess = true
                        }
                        return@forEachIndexed
                    }
                    val mime = (if (resolvedUri.scheme == "content") contentResolver.getType(resolvedUri) else null) ?: ""
                    createdRecords.add(buildAndPersistTrack(resolvedUri, name, mime))
                } catch (e: Exception) {
                    lastFailure = e.message
                }
            }

            if (createdRecords.isEmpty()) {
                if (allowPermissionRetry && needsStorageAccess && !hasBasicAudioPermission()) {
                    pendingRetryUris = uris
                    pendingPermissionAction = ACTION_RETRY_PICK
                    runOnUiThread {
                        permissionLauncher.launch(requiredAudioPermissions())
                    }
                } else {
                    dispatchStorageAccessState()
                    dispatchError(lastFailure ?: "No se pudo leer ningún archivo de audio compatible de la selección.")
                }
            } else {
                deliverImportedBatch(createdRecords)
            }
        }
    }

    private fun isAudioExtension(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return ext in AUDIO_EXTENSIONS
    }

    private fun isNonAudioFile(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return ext in NON_AUDIO_EXTENSIONS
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
            if (seenCanonical.add(canon)) {
                roots.add(dir)
            }
        }

        addIfUsable(extRoot)

        try {
            val sm = getSystemService(Context.STORAGE_SERVICE) as? StorageManager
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

        // Only check dedicated car USB/SD mount points that actually contain user files and aren't duplicates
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
                        val isExternalPath = (mountPoint.startsWith("/storage/") && !mountPoint.startsWith("/storage/emulated") && !mountPoint.startsWith("/storage/self")) ||
                            mountPoint.startsWith("/mnt/usb") ||
                            mountPoint.startsWith("/udisk")
                        if (isUsbFs && isExternalPath) {
                            addIfUsable(File(mountPoint))
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }

        return roots
    }

    @Suppress("DEPRECATION")
    private fun scanDeviceAudioInternal() {
        ioExecutor.execute {
            try {
                dispatchProgress("Escaneando memoria interna y USB...")
                val seenKeys = HashSet<String>()
                val candidates = mutableListOf<ScanCandidate>()

                val volumeNames: List<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    try {
                        MediaStore.getExternalVolumeNames(this).toList().ifEmpty { listOf(MediaStore.VOLUME_EXTERNAL) }
                    } catch (_: Exception) {
                        listOf(MediaStore.VOLUME_EXTERNAL)
                    }
                } else {
                    listOf("external")
                }

                // 1) Query ALL rows in MediaStore.Audio across all mounted volumes (including USB)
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
                        contentResolver.query(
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

                // 2) Also query MediaStore.Files across all volumes for audio extensions not tagged as Audio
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
                        contentResolver.query(filesUri, fileProj, null, null, null)?.use { cursor ->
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

                // 3) Walk all discovered storage roots (internal, SD, USB sticks) directly
                for (root in collectStorageRoots()) {
                    if (candidates.size >= MAX_SCAN_TRACKS) break
                    walkAudioDirectory(root, 0, seenKeys, candidates)
                }

                if (candidates.isEmpty()) {
                    dispatchStorageAccessState()
                    if (!hasAllFilesAccess()) {
                        dispatchError("Sin acceso completo al almacenamiento/USB. Pulsa CONCEDER ACCESO A ARCHIVOS o usa EXPLORAR CARPETAS.")
                    } else {
                        dispatchError("No se encontraron archivos de audio en la memoria ni en unidades USB.")
                    }
                    return@execute
                }

                val records = mutableListOf<JSONObject>()
                val total = candidates.size
                candidates.forEachIndexed { idx, cand ->
                    if (idx % 5 == 0 || idx == total - 1) {
                        dispatchProgress("Leyendo pistas (${idx + 1}/$total)...")
                    }
                    records.add(
                        buildAndPersistTrack(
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
                dispatchError(e.message ?: "Error al escanear el almacenamiento.")
            }
        }
    }

    private fun walkAudioDirectory(
        dir: File,
        depth: Int,
        seenKeys: MutableSet<String>,
        out: MutableList<ScanCandidate>
    ) {
        if (depth > 6 || out.size >= MAX_SCAN_TRACKS) return
        val name = dir.name
        if (name.startsWith(".") || name == "Android" || name == "DCIM" || name == "Pictures" || name == "Alarms" || name == "Notifications" || name == "Ringtones") {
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
                    out.add(
                        ScanCandidate(
                            uri = Uri.fromFile(child),
                            name = child.name,
                            mime = ""
                        )
                    )
                }
            }
        }
    }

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

    @Suppress("DEPRECATION")
    private fun queryMediaStoreAudioItems(): List<MediaStoreItem> {
        val out = mutableListOf<MediaStoreItem>()
        val seen = HashSet<String>()
        val volumeNames: List<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                MediaStore.getExternalVolumeNames(this).toList().ifEmpty { listOf(MediaStore.VOLUME_EXTERNAL) }
            } catch (_: Exception) {
                listOf(MediaStore.VOLUME_EXTERNAL)
            }
        } else {
            listOf("external")
        }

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
                contentResolver.query(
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
                        val itemUri = if (realFile != null) {
                            Uri.fromFile(realFile)
                        } else {
                            ContentUris.withAppendedId(audioUri, id)
                        }
                        val dedupKey = dataPath?.takeIf { it.isNotBlank() } ?: itemUri.toString()
                        if (!seen.add(dedupKey)) continue

                        val folderPath = dataPath?.substringBeforeLast('/', "")?.ifBlank { vol } ?: vol
                        val folderLabel = folderPath.substringAfterLast('/').ifBlank { folderPath }
                        val size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L
                        val mime = (if (mimeCol >= 0) cursor.getString(mimeCol) else null) ?: ""

                        out.add(
                            MediaStoreItem(
                                uri = itemUri,
                                name = fileName,
                                folderPath = folderPath,
                                folderLabel = folderLabel,
                                size = size,
                                mime = mime
                            )
                        )
                    }
                }
            } catch (_: Exception) {
            }
        }

        for (vol in volumeNames) {
            try {
                val filesUri = MediaStore.Files.getContentUri(vol)
                val fileProj = arrayOf(
                    MediaStore.Files.FileColumns._ID,
                    MediaStore.Files.FileColumns.DISPLAY_NAME,
                    MediaStore.Files.FileColumns.MIME_TYPE,
                    MediaStore.Files.FileColumns.SIZE,
                    MediaStore.Files.FileColumns.DATA
                )
                contentResolver.query(filesUri, fileProj, null, null, null)?.use { cursor ->
                    val idCol = cursor.getColumnIndex(MediaStore.Files.FileColumns._ID)
                    val nameCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DISPLAY_NAME)
                    val mimeCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.MIME_TYPE)
                    val sizeCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.SIZE)
                    val dataCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DATA)

                    while (cursor.moveToNext()) {
                        val id = if (idCol >= 0) cursor.getLong(idCol) else -1L
                        if (id < 0L) continue
                        val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null
                        val fileName = (if (nameCol >= 0) cursor.getString(nameCol) else null)
                            ?: dataPath?.substringAfterLast('/')
                            ?: continue
                        if (!isAudioExtension(fileName)) continue

                        val realFile = dataPath?.let { File(it) }?.takeIf { isFileReadable(it) }
                        val itemUri = if (realFile != null) {
                            Uri.fromFile(realFile)
                        } else {
                            ContentUris.withAppendedId(filesUri, id)
                        }
                        val dedupKey = dataPath?.takeIf { it.isNotBlank() } ?: itemUri.toString()
                        if (!seen.add(dedupKey)) continue

                        val folderPath = dataPath?.substringBeforeLast('/', "")?.ifBlank { vol } ?: vol
                        val folderLabel = folderPath.substringAfterLast('/').ifBlank { folderPath }
                        val size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L
                        val mime = (if (mimeCol >= 0) cursor.getString(mimeCol) else null) ?: ""

                        out.add(
                            MediaStoreItem(
                                uri = itemUri,
                                name = fileName,
                                folderPath = folderPath,
                                folderLabel = folderLabel,
                                size = size,
                                mime = mime
                            )
                        )
                    }
                }
            } catch (_: Exception) {
            }
        }

        return out
    }

    private fun buildMediaStoreListingJson(
        requestedPath: String,
        rootsArr: JSONArray,
        hasAllFiles: Boolean,
        hasBasic: Boolean
    ): String {
        val items = queryMediaStoreAudioItems()
        val entriesArr = JSONArray()
        var parentPath = ""

        if (requestedPath == MEDIASTORE_ROOT) {
            if (items.isNotEmpty()) {
                entriesArr.put(JSONObject().apply {
                    put("name", "Todas las pistas detectadas (${items.size})")
                    put("path", MEDIASTORE_ALL)
                    put("isDirectory", true)
                    put("size", 0L)
                })
                val grouped = LinkedHashMap<String, MutableList<MediaStoreItem>>()
                items.forEach { item ->
                    grouped.getOrPut(item.folderPath) { mutableListOf() }.add(item)
                }
                grouped.entries
                    .sortedBy { it.value.firstOrNull()?.folderLabel?.lowercase(Locale.US) ?: "" }
                    .forEach { (folderPath, list) ->
                        val label = list.firstOrNull()?.folderLabel ?: folderPath
                        entriesArr.put(JSONObject().apply {
                            put("name", "$label (${list.size})")
                            put("path", "$MEDIASTORE_FOLDER_PREFIX${Uri.encode(folderPath)}")
                            put("isDirectory", true)
                            put("size", 0L)
                        })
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
                entriesArr.put(JSONObject().apply {
                    put("name", item.name)
                    put("path", item.uri.toString())
                    put("isDirectory", false)
                    put("size", item.size)
                })
            }
        }

        return JSONObject().apply {
            put("hasAccess", hasAllFiles || hasBasic)
            put("hasBasicPermission", hasBasic)
            put("needsRestart", false)
            put("canList", hasBasic || hasAllFiles)
            put("currentPath", requestedPath)
            put("parentPath", parentPath)
            put("roots", rootsArr)
            put("entries", entriesArr)
        }.toString()
    }

    private fun importFromDocumentTree(treeUri: Uri) {
        ioExecutor.execute {
            try {
                dispatchProgress("Leyendo carpeta seleccionada...")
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
                        contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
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
                    dispatchError("No se encontraron pistas de audio compatibles en la carpeta seleccionada.")
                    return@execute
                }

                val records = mutableListOf<JSONObject>()
                val total = found.size
                found.forEachIndexed { idx, (docUri, name) ->
                    if (idx % 4 == 0 || idx == total - 1) {
                        dispatchProgress("Importando (${idx + 1}/$total): $name")
                    }
                    val (resolved, _) = makePersistentUri(docUri, name)
                    if (resolved != null) {
                        records.add(buildAndPersistTrack(resolved, name, ""))
                    }
                }

                if (records.isEmpty()) {
                    dispatchError("No se pudieron abrir los archivos de la carpeta seleccionada.")
                } else {
                    deliverImportedBatch(records)
                }
            } catch (e: Exception) {
                dispatchError(e.message ?: "Error al leer la carpeta seleccionada.")
            }
        }
    }

    private fun handleIncomingExternalIntent(incoming: Intent?) {
        if (incoming == null) return
        val action = incoming.action ?: return
        if (action != Intent.ACTION_VIEW && action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) {
            return
        }
        val uris = extractUrisFromResult(incoming)
        if (uris.isNotEmpty()) {
            incoming.action = null
            importPickedUris(uris, allowPermissionRetry = true)
        }
    }

    private fun dispatchProgress(message: String) {
        val quoted = JSONObject.quote(message)
        dispatchJs("window.__onNativeTracksProgress && window.__onNativeTracksProgress($quoted);")
    }

    private fun dispatchError(message: String) {
        val quoted = JSONObject.quote(message)
        dispatchJs("window.__onNativeAudioError && window.__onNativeAudioError($quoted);")
    }

    private fun dispatchJs(script: String) {
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript(script, null)
            }
        }
    }

    inner class AndroidAudioBridge {
        @JavascriptInterface
        fun hasStorageAccess(): Boolean = hasAllFilesAccess() && hasBasicAudioPermission()

        @JavascriptInterface
        fun requestStorageAccess() {
            runOnUiThread {
                requestAllFilesAccessInternal(ACTION_REFRESH_BROWSER)
            }
        }

        @JavascriptInterface
        fun requestBasicAudioPermission() {
            runOnUiThread {
                pendingPermissionAction = ACTION_REFRESH_BROWSER
                permissionLauncher.launch(requiredAudioPermissions())
            }
        }

        @JavascriptInterface
        fun restartAppForPermissions() {
            runOnUiThread {
                restartAppInternal()
            }
        }

        @JavascriptInterface
        fun hasFolderTreePicker(): Boolean {
            return try {
                Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).resolveActivity(packageManager) != null
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun setPlaybackActive(active: Boolean) {
            runOnUiThread {
                if (active) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    try {
                        ContextCompat.startForegroundService(
                            this@MainActivity,
                            Intent(this@MainActivity, AudioPlaybackService::class.java)
                        )
                    } catch (_: Exception) {
                    }
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
        }

        @JavascriptInterface
        fun pickMusicFolder() {
            runOnUiThread {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }
                val docsPkg = findDocumentsUiPackage()
                if (docsPkg != null) {
                    intent.setPackage(docsPkg)
                }
                val resolved = intent.resolveActivity(packageManager)
                    ?: Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).resolveActivity(packageManager)
                if (resolved == null) {
                    dispatchError("Este dispositivo no incluye selector de carpetas de Android. Usa la pestaña «Memoria Interna» o abre pistas desde FX File Explorer.")
                    return@runOnUiThread
                }
                try {
                    folderTreeLauncher.launch(intent)
                } catch (_: Exception) {
                    try {
                        folderTreeLauncher.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE))
                    } catch (e: Exception) {
                        dispatchError(e.message ?: "No se pudo abrir el selector de carpetas de Android.")
                    }
                }
            }
        }

        @JavascriptInterface
        fun listStorageDirectory(path: String?): String {
            val roots = collectStorageRoots().filter { it.exists() && it.isDirectory }
            val extRoot = try {
                Environment.getExternalStorageDirectory()
            } catch (_: Exception) {
                null
            }
            val extRootPath = extRoot?.absolutePath
            val internalListable = extRoot?.listFiles() != null

            val rootsArr = JSONArray()
            var hasInternalAdded = false
            roots.forEach { r ->
                val isInternal = extRootPath != null && r.absolutePath == extRootPath
                if (isInternal) {
                    hasInternalAdded = true
                    rootsArr.put(JSONObject().apply {
                        put("label", "Memoria Interna")
                        put("path", r.absolutePath)
                    })
                } else {
                    rootsArr.put(JSONObject().apply {
                        put("label", "USB (${r.name})")
                        put("path", r.absolutePath)
                    })
                }
            }
            if (!hasInternalAdded || !internalListable) {
                rootsArr.put(JSONObject().apply {
                    put("label", if (hasInternalAdded) "Biblioteca Sistema" else "Memoria Interna")
                    put("path", MEDIASTORE_ROOT)
                })
            }

            val requestedPath = path?.trim().orEmpty()
            val resolvedInitialPath = if (requestedPath.isNotBlank()) {
                requestedPath
            } else {
                val listableUsb = roots.firstOrNull { extRootPath == null || it.absolutePath != extRootPath }
                val listableInternal = roots.firstOrNull { extRootPath != null && it.absolutePath == extRootPath }
                (listableInternal ?: listableUsb)?.absolutePath ?: MEDIASTORE_ROOT
            }

            if (resolvedInitialPath.startsWith(MEDIASTORE_PREFIX)) {
                return buildMediaStoreListingJson(
                    requestedPath = resolvedInitialPath,
                    rootsArr = rootsArr,
                    hasAllFiles = hasAllFilesAccess(),
                    hasBasic = hasBasicAudioPermission()
                )
            }

            val targetDir = File(resolvedInitialPath)
            val entriesArr = JSONArray()
            var children = targetDir.listFiles()
            var canList = children != null

            // Fallback: on some Rockchip builds /storage/emulated/0 is restricted while /sdcard or Music/Download are listable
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
                        entriesArr.put(JSONObject().apply {
                            put("name", child.name)
                            put("path", child.absolutePath)
                            put("isDirectory", true)
                            put("size", 0L)
                        })
                    } else if (child.isFile && isAudioExtension(child.name)) {
                        entriesArr.put(JSONObject().apply {
                            put("name", child.name)
                            put("path", child.absolutePath)
                            put("isDirectory", false)
                            put("size", child.length())
                        })
                    }
                }
            } else if (extRootPath != null && targetDir.absolutePath == extRootPath) {
                for (subName in listOf("Music", "Download", "Downloads", "Podcasts", "Audiobooks", "Recordings")) {
                    val sub = File(targetDir, subName)
                    if (sub.exists() && sub.isDirectory && sub.listFiles() != null) {
                        entriesArr.put(JSONObject().apply {
                            put("name", sub.name)
                            put("path", sub.absolutePath)
                            put("isDirectory", true)
                            put("size", 0L)
                        })
                        canList = true
                    }
                }
            }

            val parentPath = targetDir.parentFile?.takeIf { p ->
                p.exists() && p.listFiles() != null
            }?.absolutePath ?: ""

            val hasAllFiles = hasAllFilesAccess()
            val hasBasic = hasBasicAudioPermission()

            return JSONObject().apply {
                put("hasAccess", hasAllFiles || hasBasic)
                put("hasBasicPermission", hasBasic)
                put("needsRestart", false)
                put("canList", canList)
                put("currentPath", targetDir.absolutePath)
                put("parentPath", parentPath)
                put("roots", rootsArr)
                put("entries", entriesArr)
            }.toString()
        }

        @JavascriptInterface
        fun importFromPaths(pathsJson: String) {
            ioExecutor.execute {
                try {
                    val arr = JSONArray(pathsJson)
                    val records = mutableListOf<JSONObject>()
                    val fileUris = mutableListOf<Uri>()
                    val msItems by lazy { queryMediaStoreAudioItems() }

                    for (i in 0 until arr.length()) {
                        val p = arr.optString(i, "").trim()
                        if (p.isBlank()) continue
                        when {
                            p == MEDIASTORE_ALL -> {
                                msItems.take(MAX_SCAN_TRACKS).forEach { item ->
                                    fileUris.add(item.uri)
                                }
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
                        dispatchError("No se encontraron pistas de audio compatibles en la carpeta seleccionada.")
                        return@execute
                    }

                    val total = fileUris.size
                    fileUris.forEachIndexed { idx, uri ->
                        val name = resolveDisplayName(uri)
                        if (idx % 4 == 0 || idx == total - 1) {
                            dispatchProgress("Importando (${idx + 1}/$total): $name")
                        }
                        val (persistent, _) = makePersistentUri(uri, name)
                        if (persistent != null) {
                            val mime = (if (persistent.scheme == "content") contentResolver.getType(persistent) else null) ?: ""
                            records.add(buildAndPersistTrack(persistent, name, mime))
                        }
                    }

                    if (records.isEmpty()) {
                        dispatchStorageAccessState()
                        dispatchError("No se pudieron abrir los archivos seleccionados. Concede permiso de Audio en Ajustes.")
                    } else {
                        deliverImportedBatch(records)
                    }
                } catch (e: Exception) {
                    dispatchError(e.message ?: "Error al importar desde carpeta.")
                }
            }
        }

        @JavascriptInterface
        fun pickAudioFiles() {
            runOnUiThread {
                launchAudioPickerInternal(preferGetContent = false)
            }
        }

        @JavascriptInterface
        fun pickAudioFilesCompat() {
            runOnUiThread {
                launchAudioPickerInternal(preferGetContent = true)
            }
        }

        @JavascriptInterface
        fun scanDeviceAudio() {
            runOnUiThread {
                if (hasBasicAudioPermission() || hasAllFilesAccess()) {
                    scanDeviceAudioInternal()
                } else {
                    pendingPermissionAction = ACTION_SCAN
                    permissionLauncher.launch(requiredAudioPermissions())
                }
            }
        }

        @JavascriptInterface
        fun consumeImportedTracksJson(): String {
            val payload = pendingImportedTracksJson ?: ""
            pendingImportedTracksJson = null
            return payload
        }

        @JavascriptInterface
        fun notifyDeckReady() {
            runOnUiThread {
                dismissSplashOverlay(minDisplayMs = 1150L)
            }
        }

        @JavascriptInterface
        fun getSavedTracksJson(): String {
            val stored = loadStoredTrackArray()
            val coverNames = File(filesDir, "covers").list()?.toHashSet() ?: emptySet()
            val out = JSONArray()
            for (i in 0 until stored.length()) {
                val obj = stored.optJSONObject(i) ?: continue
                hydrateTrackForWeb(
                    obj,
                    verifyFileExists = false,
                    cachedCoverNames = coverNames,
                    mutateInPlace = true
                )?.let {
                    out.put(it)
                }
            }
            return out.toString()
        }

        @JavascriptInterface
        fun repairMissingCovers() {
            ioExecutor.execute {
                val stored = loadStoredTrackArray()
                val coversDir = File(filesDir, "covers").apply { mkdirs() }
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
                        val rawBytes = NativeCoverExtractor.extractCoverBytes(this@MainActivity, Uri.parse(uriStr))
                        if (rawBytes != null && rawBytes.isNotEmpty()) {
                            val compressed = compressCoverBytes(rawBytes)
                            if (compressed != null && saveCoverFile(safeId, compressed)) {
                                obj.put("hasCover", true)
                                val url = JSONObject.quote(buildCoverUrl(safeId))
                                val jsId = JSONObject.quote(id)
                                dispatchJs("window.__onTrackCoverUpdated && window.__onTrackCoverUpdated($jsId, $url);")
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

        @JavascriptInterface
        fun deleteSavedTrack(trackId: String) {
            ioExecutor.execute {
                val stored = loadStoredTrackArray()
                val kept = JSONArray()
                for (i in 0 until stored.length()) {
                    val item = stored.optJSONObject(i) ?: continue
                    if (item.optString("id") == trackId) {
                        val safeId = trackId.replace(Regex("[^A-Za-z0-9_-]"), "")
                        File(File(filesDir, "covers"), "$safeId.jpg").delete()
                        val uriStr = item.optString("uri", "")
                        if (uriStr.startsWith("file://")) {
                            val path = Uri.parse(uriStr).path
                            val importedRoot = File(filesDir, "imported_audio").absolutePath
                            if (!path.isNullOrBlank() && path.startsWith(importedRoot)) {
                                File(path).delete()
                            }
                        }
                    } else {
                        kept.put(item)
                    }
                }
                saveStoredTrackArray(kept)
            }
        }

        @JavascriptInterface
        fun saveTrackMetadata(
            trackId: String,
            coverDataUrl: String?,
            title: String?,
            artist: String?,
            album: String?,
            year: String?
        ): String {
            val safeId = trackId.replace(Regex("[^A-Za-z0-9_-]"), "")
            var savedCover = false
            if (!coverDataUrl.isNullOrBlank() && coverDataUrl.startsWith("data:image")) {
                val b64 = coverDataUrl.substringAfter(",", "")
                if (b64.isNotBlank()) {
                    try {
                        val rawBytes = Base64.decode(b64, Base64.DEFAULT)
                        savedCover = saveCoverFile(safeId, rawBytes)
                    } catch (_: Exception) {
                    }
                }
            }

            val stored = loadStoredTrackArray()
            for (i in 0 until stored.length()) {
                val item = stored.optJSONObject(i) ?: continue
                if (item.optString("id") == trackId) {
                    if (savedCover) item.put("hasCover", true)
                    if (!title.isNullOrBlank()) item.put("title", title)
                    if (!artist.isNullOrBlank()) item.put("artist", artist)
                    if (!album.isNullOrBlank()) item.put("album", album)
                    if (!year.isNullOrBlank()) item.put("year", year)
                    break
                }
            }
            saveStoredTrackArray(stored)
            return if (savedCover) buildCoverUrl(safeId) else ""
        }

        @JavascriptInterface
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
            if (flushSync) {
                editor.commit()
            } else {
                editor.apply()
            }
        }

        @JavascriptInterface
        fun getPlaybackCheckpointJson(): String {
            return prefs.getString(KEY_PLAYBACK_CHECKPOINT, "") ?: ""
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_PENDING_PICK, pendingNativeAudioPick)
    }

    override fun onResume() {
        super.onResume()
        if (::webView.isInitialized) {
            webView.onResume()
            webView.resumeTimers()
        }
        if (pendingWakeAudioReset) {
            handleWakeFromSystemEvent()
        }
        dispatchStorageAccessState()
        if (pendingAfterSettingsAction != null && (hasAllFilesAccess() || hasBasicAudioPermission())) {
            runPendingSettingsAction()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            pendingNativeAudioPick = savedInstanceState.getBoolean(STATE_PENDING_PICK, false)
        }

        applyImmersiveFullscreen()

        localMediaHandler = LocalMediaRequestHandler(this)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SHUTDOWN)
            addAction("android.intent.action.QUICKBOOT_POWEROFF")
            addAction("com.htc.intent.action.QUICKBOOT_POWEROFF")
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        }
        ContextCompat.registerReceiver(
            this,
            systemPowerReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        systemReceiverRegistered = true

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#060709"))
            overScrollMode = View.OVER_SCROLL_NEVER

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                mediaPlaybackRequiresUserGesture = false
                cacheMode = WebSettings.LOAD_DEFAULT
                useWideViewPort = true
                loadWithOverviewMode = true
            }

            addJavascriptInterface(AndroidAudioBridge(), "AndroidAudioBridge")

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest
                ): WebResourceResponse? {
                    val url = request.url
                    if (url.host == "appassets.androidplatform.net") {
                        val rawPath = url.encodedPath ?: "/"
                        if (rawPath == "/local-audio" || rawPath == "/local-cover") {
                            return localMediaHandler.handleRequest(request)
                        }
                        val mappedPath = if (rawPath == "/" || rawPath.isEmpty()) {
                            "/www/index.html"
                        } else {
                            "/www$rawPath"
                        }
                        val mappedUri = url.buildUpon().encodedPath(mappedPath).build()
                        return assetLoader.shouldInterceptRequest(mappedUri)
                    }
                    return WebResourceResponse(
                        "text/plain",
                        "UTF-8",
                        403,
                        "Offline Only",
                        emptyMap(),
                        ByteArrayInputStream(ByteArray(0))
                    )
                }
        override fun onPageFinished(view: WebView?, url: String?) {
            super.onPageFinished(view, url)
            webPageLoaded = true
            dispatchStorageAccessState()
            if (!pendingImportedTracksJson.isNullOrBlank()) {
                dispatchJs("window.__onNativeTracksReady && window.__onNativeTracksReady();")
            }
        }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = filePathCallback
                    pendingNativeAudioPick = false

                    return try {
                        val docsPkg = findDocumentsUiPackage()
                        val pickerIntent = if (docsPkg != null) {
                            buildAudioPickerIntent(forceDocumentsUi = true)
                        } else {
                            Intent.createChooser(buildGetContentIntent("audio/*"), "Seleccionar explorador de música")
                        }
                        fileChooserLauncher.launch(pickerIntent)
                        true
                    } catch (_: Exception) {
                        try {
                            fileChooserLauncher.launch(buildGetContentIntent("*/*"))
                            true
                        } catch (_: Exception) {
                            this@MainActivity.filePathCallback = null
                            false
                        }
                    }
                }
            }
        }

        val container = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#08090C"))
            addView(
                webView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }
        val splash = CassetteSplashView(this).also {
            it.start()
        }
        container.addView(
            splash,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        rootContainer = container
        splashView = splash
        splashStartMs = SystemClock.elapsedRealtime()
        splash.postDelayed({ dismissSplashOverlay(minDisplayMs = 0L) }, 5500L)

        setContentView(container)
        webView.loadUrl("https://appassets.androidplatform.net/")
        handleIncomingExternalIntent(intent)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    moveTaskToBack(true)
                }
            }
        })
    }

    private fun dismissSplashOverlay(minDisplayMs: Long) {
        if (splashDismissed) return
        val splash = splashView ?: return
        val elapsed = SystemClock.elapsedRealtime() - splashStartMs
        val waitMs = (minDisplayMs - elapsed).coerceAtLeast(0L)
        if (waitMs > 0L) {
            splash.postDelayed({ dismissSplashOverlay(0L) }, waitMs)
            return
        }
        splashDismissed = true
        splash.animate()
            .alpha(0f)
            .setDuration(280L)
            .withEndAction {
                splash.stop()
                rootContainer?.removeView(splash)
                splashView = null
            }
            .start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingExternalIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveFullscreen()
        }
    }

    override fun onDestroy() {
        splashView?.stop()
        splashView = null
        if (systemReceiverRegistered) {
            try {
                unregisterReceiver(systemPowerReceiver)
            } catch (_: Exception) {
            }
            systemReceiverRegistered = false
        }
        ioExecutor.shutdownNow()
        try {
            stopService(Intent(this, AudioPlaybackService::class.java))
        } catch (_: Exception) {
        }
        if (::webView.isInitialized) {
            try {
                webView.stopLoading()
                webView.onPause()
                webView.removeJavascriptInterface("AndroidAudioBridge")
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView.clearHistory()
                webView.removeAllViews()
                webView.destroy()
            } catch (_: Exception) {
            }
        }
        rootContainer?.removeAllViews()
        rootContainer = null
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun applyImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                )
        }
    }

    companion object {
        private const val PREFS_NAME = "klangwerk84_native_tracks"
        private const val KEY_TRACKS_JSON = "tracks_v1"
        private const val KEY_PLAYBACK_CHECKPOINT = "playback_checkpoint_v1"
        private const val STATE_PENDING_PICK = "pending_native_pick"
        private const val ACTION_SCAN = "scan"
        private const val ACTION_RETRY_PICK = "retry_pick"
        private const val ACTION_REFRESH_BROWSER = "refresh_browser"
        private const val ACTION_REQUEST_ALL_ACCESS = "request_all_access"
        private const val MEDIASTORE_PREFIX = "mediastore://"
        private const val MEDIASTORE_ROOT = "mediastore://roots"
        private const val MEDIASTORE_ALL = "mediastore://all"
        private const val MEDIASTORE_FOLDER_PREFIX = "mediastore://folder?key="
        private const val MAX_SCAN_TRACKS = 300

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
