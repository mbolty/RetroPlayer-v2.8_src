package com.retro.player.storage

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log

/**
 * Gestiona árboles SAF (DocumentFile) con permisos persistentes.
 * En Android 13+ (API 33+), SAF es la única forma de acceder a rutas arbitrarias
 * sin MANAGE_EXTERNAL_STORAGE, porque READ_MEDIA_AUDIO sólo da acceso a MediaStore.
 */
class SafManager(private val context: Context) {

    companion object {
        private const val TAG = "SafManager"
        private const val PREFS = "saf_prefs"
        private const val KEY_TREES = "trees"
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun persistedTrees(): List<Uri> {
        val raw = prefs.getString(KEY_TREES, "") ?: ""
        return raw.split("\n")
            .filter { it.isNotBlank() }
            .mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }
    }

    fun addTree(uri: Uri): Boolean {
        return try {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            val current = persistedTrees().toMutableList()
            if (current.none { it == uri }) current.add(uri)
            persist(current)
            true
        } catch (e: Exception) {
            Log.w(TAG, "addTree: ${e.message}"); false
        }
    }

    fun removeTree(uri: Uri) {
        try {
            context.contentResolver.releasePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) { }
        val current = persistedTrees().toMutableList()
        current.removeAll { it == uri }
        persist(current)
    }

    fun pruneInaccessible(): List<Uri> {
        val current = persistedTrees()
        val valid = current.filter { isTreeAccessible(it) }
        if (valid.size != current.size) persist(valid)
        return valid
    }

    private fun isTreeAccessible(uri: Uri): Boolean = try {
        context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
    } catch (_: Exception) { false }

    private fun persist(list: List<Uri>) {
        prefs.edit().putString(KEY_TREES, list.joinToString("\n") { it.toString() }).apply()
    }
}
