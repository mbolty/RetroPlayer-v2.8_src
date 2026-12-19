package com.retro.player.ui
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File
class DiagnosticActivity : AppCompatActivity() {
    private lateinit var logText: TextView; private val sb = StringBuilder()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this)
        logText = TextView(this).apply { setTextColor(0xFF00E5FF.toInt()); textSize = 12f; typeface = android.graphics.Typeface.MONOSPACE; setPadding(24, 24, 24, 24) }
        scroll.addView(logText); setContentView(scroll); runDiagnostics()
    }
    private fun log(m: String) { sb.append(m).append('\n'); logText.text = sb.toString(); Log.d("DIAG", m) }
    private fun runDiagnostics() {
        log("=== RETROPLAYER DIAGNOSTIC ===")
        log("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        log("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
        log("")
        log("--- PERMISOS ---")
        for (p in arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.READ_MEDIA_AUDIO, android.Manifest.permission.READ_MEDIA_IMAGES, android.Manifest.permission.READ_MEDIA_VIDEO, android.Manifest.permission.RECORD_AUDIO, android.Manifest.permission.POST_NOTIFICATIONS))
            log("$p: ${if (ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED) "CONCEDIDO" else "NO CONCEDIDO"}")
        log("MANAGE_EXTERNAL_STORAGE: ${if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()) "CONCEDIDO" else "NO CONCEDIDO"}")
        log("")
        log("--- FILE API ---")
        val ext = Environment.getExternalStorageDirectory()
        log("ExternalStorageDirectory: ${ext?.absolutePath}")
        if (ext != null) { log("exists: ${ext.exists()}"); log("canRead: ${ext.canRead()}"); log("canWrite: ${ext.canWrite()}")
            try { val f = ext.listFiles(); log("listFiles(): ${if (f != null) "${f.size} entries" else "NULL"}") } catch (e: SecurityException) { log("listFiles(): SecurityException") } }
        try { val f = File("/sdcard").listFiles(); log("/sdcard listFiles(): ${if (f != null) "${f.size}" else "NULL"}") } catch (_: Exception) { log("/sdcard: Exception") }
        log("")
        log("--- MEDIASTORE.FILES (sin IS_MUSIC, sin LIMIT) ---")
        try { val uri = MediaStore.Files.getContentUri("external")
            this.contentResolver.query(uri, arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DATA, MediaStore.Files.FileColumns.DISPLAY_NAME), null, null, null).use { c ->
                log("Files total: ${c?.count ?: "null"}")
                if (c != null && c.count > 0) { var audio = 0; while (c.moveToNext()) { val n = c.getString(2) ?: ""; if (n.substringAfterLast('.', "").lowercase() in setOf("mp3","m4a","aac","flac","ogg","opus","wav","wma","mka","weba","amr","alac","aif","aiff")) audio++ }
                    log("Audio files: $audio")
                    if (audio == 0) { log(">>> MediaStore no indexa audio. Pulsa RESCAN en el explorador.") } }
            }
        } catch (e: Exception) { log("MediaStore ERROR: ${e.message}") }
        log("")
        log("--- STORAGEMANAGER ---")
        try { val sm = getSystemService(Context.STORAGE_SERVICE) as android.os.storage.StorageManager
            for (vol in sm.storageVolumes) { log("  ${vol.getDescription(this)} | state=${vol.state} | removable=${vol.isRemovable}")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) { val d = vol.directory; log("    dir: ${d?.absolutePath ?: "null"}"); if (d != null) { try { val f = d.listFiles(); log("    listFiles: ${if (f != null) "${f.size}" else "NULL"}") } catch (_: Exception) { log("    listFiles: error") } } } }
        } catch (e: Exception) { log("StorageManager ERROR: ${e.message}") }
        log("")
        log("--- SAF ---")
        for (pkg in listOf("com.android.documentsui", "com.google.android.documentsui")) { try { packageManager.getPackageInfo(pkg, 0); log("$pkg: INSTALADO") } catch (_: Exception) { log("$pkg: NO INSTALADO") } }
        log("Persisted URIs: ${this.contentResolver.persistedUriPermissions.size}")
        log("")
        log("=== FIN ===")
    }
}
