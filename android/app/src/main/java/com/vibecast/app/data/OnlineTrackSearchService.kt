package com.vibecast.app.data

import com.vibecast.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

enum class MusicSource(val id: String, val label: String) {
    ALL("all", "Все"),
    OPENVERSE("openverse", "Openverse"),
    CCMIXTER("ccmixter", "ccMixter"),
    ARCHIVE("archive", "Archive.org"),
    RADIO("radio", "Радио"),
    RADIO_RU("radio_ru", "Радио РФ"),
}

data class OnlineTrack(
    val id: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val source: MusicSource,
    val sourceLabel: String,
    val fileExtension: String = "mp3",
    val downloadUrl: String,
    val archiveIdentifier: String? = null,
    val isLive: Boolean = false,
    val license: String? = null,
)

data class SearchResponse(
    val tracks: List<OnlineTrack>,
    val error: String? = null,
)

/**
 * Поиск бесплатных и свободно распространяемых треков через открытые API:
 * Openverse (Jamendo/Freesound), ccMixter и Internet Archive.
 */
object OnlineTrackSearchService {

    private val AUDIO_EXT_REGEX = Regex("""\.(mp3|ogg|flac|m4a|wav)$""", RegexOption.IGNORE_CASE)

    suspend fun search(
        query: String,
        source: MusicSource = MusicSource.ALL,
    ): SearchResponse = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            return@withContext SearchResponse(emptyList())
        }

        val providers: List<MusicSource> = when (source) {
            MusicSource.ALL -> listOf(
                MusicSource.OPENVERSE,
                MusicSource.CCMIXTER,
                MusicSource.ARCHIVE,
                MusicSource.RADIO,
            )
            else -> listOf(source)
        }

        coroutineScope {
            val deferred = providers.map { provider ->
                provider to async {
                    runCatching {
                        when (provider) {
                            MusicSource.OPENVERSE -> searchOpenverse(trimmed)
                            MusicSource.CCMIXTER -> searchCcMixter(trimmed)
                            MusicSource.ARCHIVE -> searchArchive(trimmed)
                            MusicSource.RADIO -> searchRadio(trimmed, russiaOnly = false)
                            MusicSource.RADIO_RU -> searchRadio(trimmed, russiaOnly = true)
                            MusicSource.ALL -> emptyList()
                        }
                    }
                }
            }

            val lists = mutableListOf<List<OnlineTrack>>()
            val errors = mutableListOf<Throwable>()
            for ((_, job) in deferred) {
                val res = job.await()
                res.onSuccess { list ->
                    if (list.isNotEmpty()) lists += list
                }.onFailure { err ->
                    errors += err
                }
            }

            if (errors.size == providers.size && lists.isEmpty()) {
                val firstErr = errors.firstOrNull()
                val msg = firstErr?.message?.takeIf { it.isNotBlank() } ?: "Ошибка соединения"
                return@coroutineScope SearchResponse(
                    tracks = emptyList(),
                    error = "Не удалось выполнить поиск: $msg",
                )
            }

            val merged = if (source == MusicSource.ALL) {
                interleave(lists)
            } else {
                lists.flatten()
            }
            SearchResponse(tracks = merged)
        }
    }

    suspend fun resolveDownloadTarget(track: OnlineTrack): Pair<String, String> = withContext(Dispatchers.IO) {
        if (track.downloadUrl.isNotBlank()) {
            return@withContext track.downloadUrl to track.fileExtension.ifBlank { "mp3" }
        }
        val identifier = track.archiveIdentifier
            ?: throw IllegalStateException("Отсутствует ссылка на скачивание трека")

        val metaUrl = "https://archive.org/metadata/${encodePathSegment(identifier)}/files"
        val body = httpGetText(metaUrl)
        val root = JSONObject(body)
        val files = root.optJSONArray("result")
            ?: throw IllegalStateException("На Archive.org не найден список файлов")

        data class Candidate(val name: String, val ext: String, val size: Long, val priority: Int)

        val candidates = mutableListOf<Candidate>()
        for (i in 0 until files.length()) {
            val obj = files.optJSONObject(i) ?: continue
            val name = obj.optString("name", "").trim()
            if (name.isBlank()) continue
            val match = AUDIO_EXT_REGEX.find(name) ?: continue
            val ext = match.groupValues[1].lowercase(Locale.ROOT)
            val size = obj.optString("size", "0").toLongOrNull() ?: obj.optLong("size", 0L)
            val priority = when (ext) {
                "mp3" -> if (size > 50_000L) 0 else 2
                "m4a" -> 1
                "ogg" -> 3
                "flac" -> 4
                else -> 5
            }
            candidates += Candidate(name = name, ext = ext, size = size, priority = priority)
        }

        val best = candidates.sortedWith(
            compareBy<Candidate> { it.priority }.thenByDescending { it.size },
        ).firstOrNull()
            ?: throw IllegalStateException("В записи Archive.org нет доступных аудиофайлов")

        val encodedFilePath = best.name.split('/').joinToString("/") { encodePathSegment(it) }
        val url = "https://archive.org/download/${encodePathSegment(identifier)}/$encodedFilePath"
        url to best.ext
    }

    private fun searchOpenverse(query: String): List<OnlineTrack> {
        val encoded = encodeQuery(query)
        val url = "https://api.openverse.org/v1/audio/?q=$encoded&category=music&page_size=20"
        val text = httpGetText(url)
        val json = JSONObject(text)
        val results = json.optJSONArray("results") ?: return emptyList()
        val tracks = ArrayList<OnlineTrack>(results.length())

        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val downloadUrl = item.optString("url", "").trim()
            if (downloadUrl.isBlank()) continue

            val id = item.optString("id", "ov_$i")
            val title = item.optString("title", "").trim().ifBlank { "Без названия" }
            val artist = item.optString("creator", "").trim().ifBlank { "Неизвестный артист" }
            val durationMs = item.optLong("duration", 0L).coerceAtLeast(0L)
            val rawType = item.optString("filetype", "mp3").trim().lowercase(Locale.ROOT)
            val ext = when {
                rawType.startsWith("mp3") -> "mp3"
                rawType in setOf("ogg", "flac", "m4a", "wav") -> rawType
                else -> "mp3"
            }
            val subSource = item.optString("source", "").trim()
            val sourceLabel = if (subSource.isNotBlank()) "Openverse · $subSource" else "Openverse"
            val license = item.optString("license", "").trim().takeIf { it.isNotBlank() }

            tracks += OnlineTrack(
                id = "openverse:$id",
                title = title,
                artist = artist,
                durationMs = durationMs,
                sizeBytes = 0L,
                source = MusicSource.OPENVERSE,
                sourceLabel = sourceLabel,
                fileExtension = ext,
                downloadUrl = downloadUrl,
                license = license,
            )
        }
        return tracks
    }

    private fun searchCcMixter(query: String): List<OnlineTrack> {
        val encoded = encodeQuery(query)
        val url = "https://ccmixter.org/api/query?f=json&search=$encoded&limit=15"
        val text = httpGetText(url)
        val array = JSONArray(text)
        val tracks = ArrayList<OnlineTrack>(array.length())

        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val files = item.optJSONArray("files") ?: continue
            val pickedFile = pickCcMixterFile(files) ?: continue

            val rawUrl = pickedFile.optString("download_url", "").trim()
            if (rawUrl.isBlank()) continue
            val secureUrl = if (rawUrl.startsWith("http://", ignoreCase = true)) {
                "https://" + rawUrl.substring(7)
            } else {
                rawUrl
            }

            val fileName = pickedFile.optString("file_name", "")
            val ext = AUDIO_EXT_REGEX.find(fileName)?.groupValues?.get(1)?.lowercase(Locale.ROOT) ?: "mp3"
            val sizeBytes = pickedFile.optLong("file_rawsize", 0L).coerceAtLeast(0L)
            val formatInfo = pickedFile.optJSONObject("file_format_info")
            val durationMs = parseDurationString(formatInfo?.optString("ps", "") ?: "")

            val id = item.optString("upload_id", "cc_$i")
            val title = item.optString("upload_name", "").trim().ifBlank { "Без названия" }
            val artist = item.optString("user_real_name", "").trim()
                .ifBlank { item.optString("user_name", "").trim() }
                .ifBlank { "ccMixter Artist" }
            val license = item.optString("license_name", "").trim().takeIf { it.isNotBlank() }

            tracks += OnlineTrack(
                id = "ccmixter:$id",
                title = title,
                artist = artist,
                durationMs = durationMs,
                sizeBytes = sizeBytes,
                source = MusicSource.CCMIXTER,
                sourceLabel = "ccMixter",
                fileExtension = ext,
                downloadUrl = secureUrl,
                license = license,
            )
        }
        return tracks
    }

    private fun pickCcMixterFile(files: JSONArray): JSONObject? {
        var fallback: JSONObject? = null
        for (i in 0 until files.length()) {
            val file = files.optJSONObject(i) ?: continue
            val name = file.optString("file_name", "")
            val url = file.optString("download_url", "")
            if (url.isBlank() || !AUDIO_EXT_REGEX.containsMatchIn(name)) continue
            if (name.endsWith(".mp3", ignoreCase = true)) return file
            if (fallback == null) fallback = file
        }
        return fallback
    }

    private fun searchArchive(query: String): List<OnlineTrack> {
        val encodedQuery = encodeQuery("mediatype:audio AND ($query)")
        val url = "https://archive.org/advancedsearch.php?q=$encodedQuery&fl[]=identifier&fl[]=title&fl[]=creator&sort[]=downloads+desc&rows=15&page=1&output=json"
        val text = httpGetText(url)
        val root = JSONObject(text)
        val docs = root.optJSONObject("response")?.optJSONArray("docs") ?: return emptyList()
        val tracks = ArrayList<OnlineTrack>(docs.length())

        for (i in 0 until docs.length()) {
            val doc = docs.optJSONObject(i) ?: continue
            val identifier = doc.optString("identifier", "").trim()
            if (identifier.isBlank()) continue

            val title = extractJsonText(doc, "title").ifBlank { identifier }
            val artist = extractJsonText(doc, "creator").ifBlank { "Internet Archive" }

            tracks += OnlineTrack(
                id = "archive:$identifier",
                title = title,
                artist = artist,
                durationMs = 0L,
                sizeBytes = 0L,
                source = MusicSource.ARCHIVE,
                sourceLabel = "Archive.org",
                fileExtension = "mp3",
                downloadUrl = "",
                archiveIdentifier = identifier,
            )
        }
        return tracks
    }

    private fun searchRadio(query: String, russiaOnly: Boolean): List<OnlineTrack> {
        val encoded = encodeQuery(query)
        val countryParam = if (russiaOnly) "&countrycode=RU" else ""
        val url = "https://de1.api.radio-browser.info/json/stations/search?name=$encoded&limit=20&hidebroken=true&order=clickcount&reverse=true$countryParam"
        val text = httpGetText(url)
        val array = JSONArray(text)
        val tracks = ArrayList<OnlineTrack>(array.length())

        for (i in 0 until array.length()) {
            val station = array.optJSONObject(i) ?: continue
            val streamUrl = station.optString("url_resolved", "").trim()
                .ifBlank { station.optString("url", "").trim() }
            if (streamUrl.isBlank()) continue

            val uuid = station.optString("stationuuid", "rb_$i").trim().ifBlank { "rb_$i" }
            val name = station.optString("name", "").trim().ifBlank { "Онлайн-радио" }
            val country = station.optString("country", "").trim()
                .ifBlank { if (russiaOnly) "Russia" else "Мир" }
            val firstTag = station.optString("tags", "")
                .split(',')
                .firstOrNull()
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            val artist = if (firstTag != null) {
                "Онлайн-радио · $country · $firstTag"
            } else {
                "Онлайн-радио · $country"
            }
            val codec = station.optString("codec", "").trim().lowercase(Locale.ROOT)
                .ifBlank { "mp3" }

            tracks += OnlineTrack(
                id = "radio:$uuid",
                title = name,
                artist = artist,
                durationMs = 0L,
                sizeBytes = 0L,
                source = if (russiaOnly) MusicSource.RADIO_RU else MusicSource.RADIO,
                sourceLabel = "Radio Browser",
                fileExtension = codec,
                downloadUrl = streamUrl,
                isLive = true,
            )
        }
        return tracks
    }

    private fun extractJsonText(obj: JSONObject, key: String): String {
        val raw = obj.opt(key) ?: return ""
        return when (raw) {
            is String -> raw.trim()
            is JSONArray -> {
                val parts = mutableListOf<String>()
                for (i in 0 until raw.length()) {
                    val v = raw.optString(i, "").trim()
                    if (v.isNotBlank()) parts += v
                }
                parts.joinToString(", ")
            }
            else -> raw.toString().trim()
        }
    }

    private fun parseDurationString(raw: String): Long {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return 0L
        val parts = trimmed.split(':').mapNotNull { it.trim().toLongOrNull() }
        return when (parts.size) {
            2 -> (parts[0] * 60 + parts[1]) * 1000L
            3 -> (parts[0] * 3600 + parts[1] * 60 + parts[2]) * 1000L
            else -> 0L
        }
    }

    private fun interleave(lists: List<List<OnlineTrack>>): List<OnlineTrack> {
        if (lists.isEmpty()) return emptyList()
        val maxLen = lists.maxOf { it.size }
        val result = ArrayList<OnlineTrack>(lists.sumOf { it.size })
        for (i in 0 until maxLen) {
            for (list in lists) {
                if (i < list.size) result += list[i]
            }
        }
        return result
    }

    private fun encodeQuery(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private fun encodePathSegment(segment: String): String =
        URLEncoder.encode(segment, StandardCharsets.UTF_8.name()).replace("+", "%20")

    fun httpGetText(urlString: String, maxRedirects: Int = 5): String {
        var currentUrl = urlString
        for (hop in 0..maxRedirects) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 12_000
                setRequestProperty("User-Agent", "VibeCast-Android/${BuildConfig.VERSION_NAME}")
                setRequestProperty("Accept", "application/json")
            }
            try {
                val code = conn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")
                        ?: throw IllegalStateException("Пустой redirect от сервера ($code)")
                    currentUrl = URL(URL(currentUrl), location).toString()
                    continue
                }
                if (code !in 200..299) {
                    throw IllegalStateException("Сервер вернул код $code")
                }
                return conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
            } finally {
                conn.disconnect()
            }
        }
        throw IllegalStateException("Слишком много перенаправлений")
    }
}
