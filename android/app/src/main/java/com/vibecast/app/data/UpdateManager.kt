package com.vibecast.app.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import com.vibecast.app.BuildConfig
import com.vibecast.app.MainActivity
import com.vibecast.app.R
import com.vibecast.app.service.ServerService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class AppUpdateInfo(
    val hasUpdate: Boolean,
    val currentVersion: String,
    val latestVersion: String,
    val releaseUrl: String,
    val apkDownloadUrl: String?,
    val releaseNotes: String?,
)

sealed interface UpdateInstallState {
    data object Idle : UpdateInstallState
    data class Downloading(val progress: Float?, val bytesRead: Long, val totalBytes: Long) : UpdateInstallState
    data class NeedInstallPermission(val apkPath: String, val version: String) : UpdateInstallState
    data object Installing : UpdateInstallState
    data class Failed(val message: String) : UpdateInstallState
}

object UpdateManager {
    const val GITHUB_REPO_URL = "https://github.com/Susich/VibeCast"
    private const val GITHUB_API_LATEST = "https://api.github.com/repos/Susich/VibeCast/releases/latest"
    private const val GITHUB_API_RELEASES = "https://api.github.com/repos/Susich/VibeCast/releases?per_page=10"
    private const val TAG = "VibeCastUpdater"
    internal const val PREFS_UPDATER = "vibecast_updater"
    internal const val KEY_PENDING_RELAUNCH = "pending_relaunch"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null

    private val _installState = MutableStateFlow<UpdateInstallState>(UpdateInstallState.Idle)
    val installState: StateFlow<UpdateInstallState> = _installState.asStateFlow()

    suspend fun checkForUpdates(): Result<AppUpdateInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val currentVer = BuildConfig.VERSION_NAME.removePrefix("v").trim()
            val latestResult = fetchJson(GITHUB_API_LATEST)
            if (latestResult == null) {
                return@runCatching AppUpdateInfo(
                    hasUpdate = false,
                    currentVersion = currentVer,
                    latestVersion = currentVer,
                    releaseUrl = GITHUB_REPO_URL,
                    apkDownloadUrl = null,
                    releaseNotes = "У вас установлена актуальная версия.",
                )
            }

            var targetRelease = JSONObject(latestResult)
            var apkUrl = extractApkUrl(targetRelease)

            // Если самый свежий релиз не содержит APK (например, релиз только для ПК),
            // ищем последний релиз с прикреплённым APK.
            if (apkUrl == null) {
                val listText = fetchJson(GITHUB_API_RELEASES)
                if (listText != null) {
                    val arr = JSONArray(listText)
                    for (i in 0 until arr.length()) {
                        val rel = arr.optJSONObject(i) ?: continue
                        if (rel.optBoolean("draft", false)) continue
                        val candidateApk = extractApkUrl(rel)
                        if (candidateApk != null) {
                            targetRelease = rel
                            apkUrl = candidateApk
                            break
                        }
                    }
                }
            }

            val tagName = targetRelease.optString("tag_name", "").removePrefix("v").trim()
            val htmlUrl = targetRelease.optString("html_url", GITHUB_REPO_URL)
            val body = targetRelease.optString("body", "")
            val hasUpdate = apkUrl != null && isNewer(tagName, currentVer)

            AppUpdateInfo(
                hasUpdate = hasUpdate,
                currentVersion = currentVer,
                latestVersion = tagName.ifEmpty { currentVer },
                releaseUrl = htmlUrl,
                apkDownloadUrl = apkUrl,
                releaseNotes = body.ifEmpty { null },
            )
        }
    }

    fun downloadAndInstall(context: Context, apkUrl: String, version: String) {
        val current = _installState.value
        if (current is UpdateInstallState.Downloading || current is UpdateInstallState.Installing) {
            return
        }
        val appContext = context.applicationContext
        downloadJob?.cancel()
        _installState.value = UpdateInstallState.Downloading(progress = null, bytesRead = 0L, totalBytes = 0L)

        downloadJob = scope.launch {
            try {
                val updatesDir = File(appContext.cacheDir, "updates").apply { mkdirs() }
                cleanupOldApks(updatesDir)
                val safeVersion = version.replace(Regex("""[^0-9A-Za-z._-]"""), "_").ifBlank { "latest" }
                val apkFile = File(updatesDir, "vibecast-$safeVersion.apk")

                downloadFileWithProgress(apkUrl, apkFile)
                triggerInstall(appContext, apkFile, version)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Update download/install failed: ${t.message}")
                _installState.value = UpdateInstallState.Failed(
                    t.message?.takeIf { it.isNotBlank() } ?: "Не удалось скачать или установить обновление",
                )
            }
        }
    }

    fun retryInstallIfPermitted(context: Context) {
        val current = _installState.value as? UpdateInstallState.NeedInstallPermission ?: return
        val appContext = context.applicationContext
        if (!appContext.packageManager.canRequestPackageInstalls()) return
        val apkFile = File(current.apkPath)
        if (!apkFile.exists() || apkFile.length() <= 0L) {
            _installState.value = UpdateInstallState.Failed("Файл обновления не найден. Скачайте заново.")
            return
        }
        scope.launch {
            runCatching {
                triggerInstall(appContext, apkFile, current.version)
            }.onFailure { t ->
                _installState.value = UpdateInstallState.Failed(
                    t.message?.takeIf { it.isNotBlank() } ?: "Ошибка запуска установки",
                )
            }
        }
    }

    internal fun onInstallStatus(state: UpdateInstallState) {
        _installState.value = state
    }

    internal fun cleanupUpdatesDir(context: Context) {
        val updatesDir = File(context.applicationContext.cacheDir, "updates")
        cleanupOldApks(updatesDir)
    }

    private fun triggerInstall(context: Context, apkFile: File, version: String) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            _installState.value = UpdateInstallState.NeedInstallPermission(apkFile.absolutePath, version)
            return
        }

        context.getSharedPreferences(PREFS_UPDATER, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PENDING_RELAUNCH, true)
            .apply()

        _installState.value = UpdateInstallState.Installing

        try {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
            }
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                session.openWrite("vibecast_update.apk", 0, apkFile.length()).use { out ->
                    FileInputStream(apkFile).use { input ->
                        input.copyTo(out, bufferSize = 32 * 1024)
                    }
                    session.fsync(out)
                }

                val intent = Intent(context, UpdateInstallReceiver::class.java)
                val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val callbackIntent = PendingIntent.getBroadcast(context, sessionId, intent, piFlags)
                session.commit(callbackIntent.intentSender)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "PackageInstaller failed, falling back to ACTION_VIEW: ${t.message}")
            launchFallbackInstaller(context, apkFile)
        }
    }

    private fun launchFallbackInstaller(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
        _installState.value = UpdateInstallState.Idle
    }

    private fun downloadFileWithProgress(urlString: String, targetFile: File, maxRedirects: Int = 5) {
        var currentUrl = urlString
        for (hop in 0..maxRedirects) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "VibeCast-Android/${BuildConfig.VERSION_NAME}")
                setRequestProperty("Accept", "*/*")
            }
            try {
                val code = conn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")
                        ?: throw IllegalStateException("Пустой redirect при скачивании ($code)")
                    currentUrl = URL(URL(currentUrl), location).toString()
                    continue
                }
                if (code !in 200..299) {
                    throw IllegalStateException("Сервер вернул статус $code")
                }

                val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: -1L
                val buffer = ByteArray(16 * 1024)
                var bytesRead = 0L
                var lastEmit = 0L

                conn.inputStream.use { input ->
                    FileOutputStream(targetFile).use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            bytesRead += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmit >= 100L) {
                                lastEmit = now
                                val progress = if (totalBytes > 0L) {
                                    (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    null
                                }
                                _installState.value = UpdateInstallState.Downloading(progress, bytesRead, totalBytes)
                            }
                        }
                        output.flush()
                    }
                }
                _installState.value = UpdateInstallState.Downloading(1f, bytesRead, totalBytes.coerceAtLeast(bytesRead))
                return
            } finally {
                conn.disconnect()
            }
        }
        throw IllegalStateException("Слишком много перенаправлений при скачивании APK")
    }

    private fun fetchJson(urlString: String): String? {
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            connectTimeout = 7_000
            readTimeout = 7_000
            setRequestProperty("User-Agent", "VibeCast-Android/${BuildConfig.VERSION_NAME}")
            setRequestProperty("Accept", "application/vnd.github.v3+json")
        }
        return try {
            when (conn.responseCode) {
                404 -> null
                200 -> conn.inputStream.bufferedReader().use { it.readText() }
                else -> throw IllegalStateException("GitHub API вернул статус ${conn.responseCode}")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun extractApkUrl(releaseJson: JSONObject): String? {
        val assets = releaseJson.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "")
            if (name.endsWith(".apk", ignoreCase = true)) {
                val url = asset.optString("browser_download_url", "")
                if (url.isNotBlank()) return url
            }
        }
        return null
    }

    private fun cleanupOldApks(dir: File) {
        if (!dir.exists()) return
        dir.listFiles()?.forEach { file ->
            runCatching { file.delete() }
        }
    }

    private fun isNewer(latest: String, current: String): Boolean {
        if (latest.isEmpty() || latest == current) return false
        val latestParts = latest.split('.').mapNotNull { it.toIntOrNull() }
        val currentParts = current.split('.').mapNotNull { it.toIntOrNull() }
        for (i in 0 until maxOf(latestParts.size, currentParts.size)) {
            val l = latestParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (l > c) return true
            if (l < c) return false
        }
        return false
    }
}

class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirmIntent) }
                        .onFailure {
                            UpdateManager.onInstallStatus(
                                UpdateInstallState.Failed("Не удалось открыть экран подтверждения установки"),
                            )
                        }
                }
            }

            PackageInstaller.STATUS_SUCCESS -> {
                UpdateManager.cleanupUpdatesDir(context)
                UpdateManager.onInstallStatus(UpdateInstallState.Idle)
            }

            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                UpdateManager.onInstallStatus(UpdateInstallState.Idle)
            }

            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                    ?.takeIf { it.isNotBlank() }
                    ?: "Ошибка установки обновления (код $status)"
                UpdateManager.onInstallStatus(UpdateInstallState.Failed(msg))
            }
        }
    }
}

class PackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        val prefs = context.getSharedPreferences(UpdateManager.PREFS_UPDATER, Context.MODE_PRIVATE)
        val shouldRelaunch = prefs.getBoolean(UpdateManager.KEY_PENDING_RELAUNCH, false)
        prefs.edit().remove(UpdateManager.KEY_PENDING_RELAUNCH).apply()

        UpdateManager.cleanupUpdatesDir(context)
        runCatching { ServerService.start(context) }

        if (shouldRelaunch) {
            val launchIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                )
            }
            val started = runCatching { context.startActivity(launchIntent) }.isSuccess
            postUpdatedNotification(context, launchIntent, highPriority = !started)
        }
    }

    private fun postUpdatedNotification(context: Context, launchIntent: Intent, highPriority: Boolean) {
        val channelId = "vibecast_updates"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                channelId,
                "Обновления VibeCast",
                if (highPriority) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT,
            )
            manager?.createNotificationChannel(channel)
        }

        val pi = PendingIntent.getActivity(
            context,
            2026,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_stat_vibecast)
            .setContentTitle("VibeCast обновлён до v${BuildConfig.VERSION_NAME}")
            .setContentText("Нажмите, чтобы открыть приложение")
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        runCatching {
            NotificationManagerCompat.from(context).notify(2026, notification)
        }
    }
}
