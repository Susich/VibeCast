package com.vibecast.app.data

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class DownloadFolderConfig(
    val treeUri: Uri?,
    val displayPath: String,
    val isCustom: Boolean,
)

/**
 * Настройки целевой папки для скачивания треков из интернета.
 * По умолчанию используется системная папка Music/VibeCast, либо выбранная пользователем через SAF папка.
 */
object DownloadPreferences {

    private const val PREFS_NAME = "vibecast_downloads"
    private const val KEY_TREE_URI = "custom_folder_uri"
    private const val KEY_FOLDER_LABEL = "custom_folder_label"
    const val DEFAULT_DISPLAY_PATH = "Music/VibeCast"

    @Volatile
    private var prefs: SharedPreferences? = null

    private val _folder = MutableStateFlow(
        DownloadFolderConfig(
            treeUri = null,
            displayPath = DEFAULT_DISPLAY_PATH,
            isCustom = false,
        ),
    )
    val folder: StateFlow<DownloadFolderConfig> = _folder.asStateFlow()

    fun init(context: Context) {
        if (prefs != null) return
        synchronized(this) {
            if (prefs != null) return
            val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs = sp
            _folder.value = loadConfig(sp)
        }
    }

    fun setCustomFolder(context: Context, treeUri: Uri) {
        init(context)
        val appContext = context.applicationContext
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching {
            appContext.contentResolver.takePersistableUriPermission(treeUri, flags)
        }

        val label = deriveReadableLabel(treeUri)
        prefs?.edit()
            ?.putString(KEY_TREE_URI, treeUri.toString())
            ?.putString(KEY_FOLDER_LABEL, label)
            ?.apply()

        _folder.value = DownloadFolderConfig(
            treeUri = treeUri,
            displayPath = label,
            isCustom = true,
        )
    }

    fun resetToDefault(context: Context) {
        init(context)
        val oldUri = _folder.value.treeUri
        if (oldUri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching {
                context.applicationContext.contentResolver.releasePersistableUriPermission(oldUri, flags)
            }
        }
        prefs?.edit()
            ?.remove(KEY_TREE_URI)
            ?.remove(KEY_FOLDER_LABEL)
            ?.apply()

        _folder.value = DownloadFolderConfig(
            treeUri = null,
            displayPath = DEFAULT_DISPLAY_PATH,
            isCustom = false,
        )
    }

    private fun loadConfig(sp: SharedPreferences): DownloadFolderConfig {
        val rawUri = sp.getString(KEY_TREE_URI, null)?.takeIf { it.isNotBlank() }
        val parsedUri = rawUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (parsedUri == null) {
            return DownloadFolderConfig(
                treeUri = null,
                displayPath = DEFAULT_DISPLAY_PATH,
                isCustom = false,
            )
        }
        val label = sp.getString(KEY_FOLDER_LABEL, null)?.takeIf { it.isNotBlank() }
            ?: deriveReadableLabel(parsedUri)
        return DownloadFolderConfig(
            treeUri = parsedUri,
            displayPath = label,
            isCustom = true,
        )
    }

    private fun deriveReadableLabel(treeUri: Uri): String {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
        if (!docId.isNullOrBlank()) {
            val idx = docId.indexOf(':')
            if (idx >= 0) {
                val volume = docId.substring(0, idx)
                val relPath = docId.substring(idx + 1).trim('/')
                return if (volume.equals("primary", ignoreCase = true)) {
                    relPath.ifBlank { "Внутренняя память" }
                } else {
                    if (relPath.isBlank()) "SD-карта" else "SD/$relPath"
                }
            }
            return docId
        }
        return treeUri.lastPathSegment?.substringAfterLast(':')?.ifBlank { "Выбранная папка" }
            ?: "Выбранная папка"
    }
}
