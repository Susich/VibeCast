package com.vibecast.app.data

import android.content.ContentValues
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import com.vibecast.app.BuildConfig
import com.vibecast.app.service.ServerService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

sealed interface DownloadState {
    data object Idle : DownloadState
    data object Resolving : DownloadState
    data class Downloading(val progress: Float?, val bytesRead: Long, val totalBytes: Long) : DownloadState
    data class Completed(val fileName: String, val folderLabel: String) : DownloadState
    data class Failed(val message: String) : DownloadState
}

object TrackDownloadManager {

    private const val TAG = "VibeCastDownloader"
    private val INVALID_FILENAME_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
    private val WHITESPACE_RUN = Regex("""\s+""")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _states = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val states: StateFlow<Map<String, DownloadState>> = _states.asStateFlow()

    fun download(context: Context, track: OnlineTrack) {
        if (track.isLive) {
            updateState(track.id, DownloadState.Failed("Радиостанции доступны только для прослушивания"))
            return
        }
        val current = _states.value[track.id]
        if (current is DownloadState.Resolving || current is DownloadState.Downloading) {
            return
        }

        val appContext = context.applicationContext
        DownloadPreferences.init(appContext)
        updateState(track.id, DownloadState.Resolving)

        scope.launch {
            try {
                val (targetUrl, ext) = OnlineTrackSearchService.resolveDownloadTarget(track)
                val mimeType = mimeTypeForExtension(ext)
                val fileName = buildFileName(track.artist, track.title, ext)
                val folderConfig = DownloadPreferences.folder.value

                updateState(track.id, DownloadState.Downloading(progress = null, bytesRead = 0L, totalBytes = 0L))

                val savedName = openDownloadStream(targetUrl) { inputStream, totalBytes ->
                    saveStreamToFolder(
                        context = appContext,
                        folderConfig = folderConfig,
                        track = track,
                        fileName = fileName,
                        mimeType = mimeType,
                        inputStream = inputStream,
                        totalBytes = totalBytes,
                    )
                }

                updateState(
                    track.id,
                    DownloadState.Completed(
                        fileName = savedName,
                        folderLabel = folderConfig.displayPath,
                    ),
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Download failed for ${track.id}: ${t.message}")
                val msg = t.message?.takeIf { it.isNotBlank() } ?: "Не удалось скачать трек"
                updateState(track.id, DownloadState.Failed(msg))
            }
        }
    }

    private fun updateState(trackId: String, state: DownloadState) {
        _states.update { map -> map + (trackId to state) }
    }

    private fun <T> openDownloadStream(
        urlString: String,
        maxRedirects: Int = 5,
        block: (InputStream, Long) -> T,
    ): T {
        var currentUrl = urlString
        for (hop in 0..maxRedirects) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "VibeCast-Android/${BuildConfig.VERSION_NAME}")
                setRequestProperty("Accept", "*/*")
            }
            var shouldDisconnect = true
            try {
                val code = conn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")
                        ?: throw IllegalStateException("Пустой redirect при скачивании ($code)")
                    currentUrl = URL(URL(currentUrl), location).toString()
                    continue
                }
                if (code !in 200..299) {
                    throw IllegalStateException("Сервер вернул ошибку HTTP $code")
                }
                val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: -1L
                shouldDisconnect = false
                return try {
                    conn.inputStream.use { input ->
                        block(input, totalBytes)
                    }
                } finally {
                    conn.disconnect()
                }
            } finally {
                if (shouldDisconnect) conn.disconnect()
            }
        }
        throw IllegalStateException("Слишком много перенаправлений при скачивании")
    }

    private fun saveStreamToFolder(
        context: Context,
        folderConfig: DownloadFolderConfig,
        track: OnlineTrack,
        fileName: String,
        mimeType: String,
        inputStream: InputStream,
        totalBytes: Long,
    ): String {
        val treeUri = folderConfig.treeUri
        return if (treeUri != null) {
            saveViaSaf(
                context = context,
                treeUri = treeUri,
                trackId = track.id,
                fileName = fileName,
                mimeType = mimeType,
                inputStream = inputStream,
                totalBytes = totalBytes,
            )
        } else {
            saveToDefaultMusicFolder(
                context = context,
                track = track,
                fileName = fileName,
                mimeType = mimeType,
                inputStream = inputStream,
                totalBytes = totalBytes,
            )
        }
    }

    private fun saveViaSaf(
        context: Context,
        treeUri: Uri,
        trackId: String,
        fileName: String,
        mimeType: String,
        inputStream: InputStream,
        totalBytes: Long,
    ): String {
        val resolver = context.contentResolver
        val treeDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
            ?: throw IllegalStateException("Нет доступа к выбранной папке. Выберите папку заново.")
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        val createdUri = runCatching {
            DocumentsContract.createDocument(resolver, parentUri, mimeType, fileName)
        }.getOrNull()
            ?: throw IllegalStateException("Нет доступа к выбранной папке. Выберите папку заново.")

        try {
            val out = resolver.openOutputStream(createdUri)
                ?: throw IllegalStateException("Не удалось открыть файл для записи в выбранной папке")
            out.use { output ->
                copyWithProgress(trackId, inputStream, output, totalBytes)
            }
        } catch (t: Throwable) {
            runCatching { DocumentsContract.deleteDocument(resolver, createdUri) }
            throw t
        }

        if (treeDocId.startsWith("primary:", ignoreCase = true)) {
            val rel = treeDocId.substringAfter(':').trim('/')
            val root = Environment.getExternalStorageDirectory().absolutePath
            val fullPath = if (rel.isBlank()) "$root/$fileName" else "$root/$rel/$fileName"
            MediaScannerConnection.scanFile(
                context,
                arrayOf(fullPath),
                arrayOf(mimeType),
            ) { _, _ ->
                ServerService.rescan(context)
            }
        }
        ServerService.rescan(context)
        return fileName
    }

    private fun saveToDefaultMusicFolder(
        context: Context,
        track: OnlineTrack,
        fileName: String,
        mimeType: String,
        inputStream: InputStream,
        totalBytes: Long,
    ): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Audio.Media.TITLE, track.title)
                put(MediaStore.Audio.Media.ARTIST, track.artist)
                put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
                put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/VibeCast")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val itemUri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Не удалось создать аудиофайл в Music/VibeCast")
            try {
                val out = resolver.openOutputStream(itemUri)
                    ?: throw IllegalStateException("Не удалось открыть поток записи для Music/VibeCast")
                out.use { output ->
                    copyWithProgress(track.id, inputStream, output, totalBytes)
                }
                val doneValues = ContentValues().apply {
                    put(MediaStore.Audio.Media.IS_PENDING, 0)
                }
                resolver.update(itemUri, doneValues, null, null)
            } catch (t: Throwable) {
                runCatching { resolver.delete(itemUri, null, null) }
                throw t
            }
            ServerService.rescan(context)
            return fileName
        } else {
            @Suppress("DEPRECATION")
            val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
            val targetDir = File(musicDir, "VibeCast")
            if (!targetDir.exists() && !targetDir.mkdirs()) {
                throw IllegalStateException("Не удалось создать папку ${targetDir.absolutePath}")
            }
            val targetFile = deduplicateFile(targetDir, fileName)
            try {
                FileOutputStream(targetFile).use { output ->
                    copyWithProgress(track.id, inputStream, output, totalBytes)
                }
            } catch (t: Throwable) {
                runCatching { targetFile.delete() }
                throw t
            }
            MediaScannerConnection.scanFile(
                context,
                arrayOf(targetFile.absolutePath),
                arrayOf(mimeType),
            ) { _, _ ->
                ServerService.rescan(context)
            }
            ServerService.rescan(context)
            return targetFile.name
        }
    }

    private fun copyWithProgress(
        trackId: String,
        input: InputStream,
        output: OutputStream,
        totalBytes: Long,
    ) {
        val buffer = ByteArray(16 * 1024)
        var bytesRead = 0L
        var lastEmitMs = 0L
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            output.write(buffer, 0, count)
            bytesRead += count
            val now = System.currentTimeMillis()
            if (now - lastEmitMs >= 100L) {
                lastEmitMs = now
                val progress = if (totalBytes > 0L) (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null
                updateState(trackId, DownloadState.Downloading(progress, bytesRead, totalBytes))
            }
        }
        output.flush()
    }

    private fun deduplicateFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dotIdx = fileName.lastIndexOf('.')
        val base = if (dotIdx > 0) fileName.substring(0, dotIdx) else fileName
        val ext = if (dotIdx > 0) fileName.substring(dotIdx) else ""
        var index = 1
        while (candidate.exists() && index < 500) {
            candidate = File(dir, "$base ($index)$ext")
            index++
        }
        return candidate
    }

    private fun buildFileName(artist: String, title: String, ext: String): String {
        val cleanArtist = sanitizePart(artist)
        val cleanTitle = sanitizePart(title)
        val combined = when {
            cleanArtist.isBlank() -> cleanTitle.ifBlank { "track" }
            cleanTitle.isBlank() -> cleanArtist
            cleanTitle.startsWith(cleanArtist, ignoreCase = true) && cleanTitle.contains(" - ") -> cleanTitle
            else -> "$cleanArtist - $cleanTitle"
        }
        val trimmedBase = combined.take(100).trim().ifBlank { "track_${System.currentTimeMillis()}" }
        val cleanExt = ext.lowercase(Locale.ROOT).trim('.').ifBlank { "mp3" }
        return "$trimmedBase.$cleanExt"
    }

    private fun sanitizePart(raw: String): String =
        raw.replace(INVALID_FILENAME_CHARS, " ")
            .replace(WHITESPACE_RUN, " ")
            .trim()
            .trim('.')

    private fun mimeTypeForExtension(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
        "mp3" -> "audio/mpeg"
        "ogg" -> "audio/ogg"
        "flac" -> "audio/flac"
        "m4a" -> "audio/mp4"
        "wav" -> "audio/wav"
        else -> "audio/mpeg"
    }
}

data class PreviewState(
    val trackId: String? = null,
    val isPreparing: Boolean = false,
    val isPlaying: Boolean = false,
    val error: String? = null,
)

/**
 * Проигрыватель для быстрого предпрослушивания треков перед скачиванием.
 */
object OnlinePreviewPlayer {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(PreviewState())
    val state: StateFlow<PreviewState> = _state.asStateFlow()

    private var player: MediaPlayer? = null
    private var prepareJob: Job? = null

    fun togglePreview(track: OnlineTrack) {
        val current = _state.value
        if (current.trackId == track.id && (current.isPreparing || current.isPlaying)) {
            stop()
            return
        }

        stop()
        _state.value = PreviewState(trackId = track.id, isPreparing = true)

        prepareJob = scope.launch {
            try {
                val url = withContext(Dispatchers.IO) {
                    OnlineTrackSearchService.resolveDownloadTarget(track).first
                }
                if (_state.value.trackId != track.id) return@launch

                val mp = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build(),
                    )
                    setOnPreparedListener { readyPlayer ->
                        if (_state.value.trackId == track.id) {
                            runCatching { readyPlayer.start() }
                                .onSuccess {
                                    _state.value = PreviewState(trackId = track.id, isPlaying = true)
                                }
                                .onFailure {
                                    stopWithError(track.id, "Ошибка воспроизведения")
                                }
                        }
                    }
                    setOnCompletionListener {
                        if (_state.value.trackId == track.id) {
                            stop()
                        }
                    }
                    setOnErrorListener { _, _, _ ->
                        stopWithError(track.id, "Не удалось воспроизвести предпросмотр")
                        true
                    }
                    setDataSource(url)
                    prepareAsync()
                }
                player = mp
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                stopWithError(track.id, t.message ?: "Ошибка предпросмотра")
            }
        }
    }

    fun stop() {
        prepareJob?.cancel()
        prepareJob = null
        releasePlayer()
        _state.value = PreviewState()
    }

    private fun stopWithError(trackId: String, message: String) {
        releasePlayer()
        if (_state.value.trackId == trackId) {
            _state.value = PreviewState(trackId = trackId, error = message)
        }
    }

    private fun releasePlayer() {
        val mp = player
        player = null
        if (mp != null) {
            runCatching { if (mp.isPlaying) mp.stop() }
            runCatching { mp.release() }
        }
    }
}
