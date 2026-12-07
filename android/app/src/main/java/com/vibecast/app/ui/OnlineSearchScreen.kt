package com.vibecast.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vibecast.app.data.DownloadFolderConfig
import com.vibecast.app.data.DownloadPreferences
import com.vibecast.app.data.DownloadState
import com.vibecast.app.data.MusicSource
import com.vibecast.app.data.OnlinePreviewPlayer
import com.vibecast.app.data.OnlineTrack
import com.vibecast.app.data.OnlineTrackSearchService
import com.vibecast.app.data.PreviewState
import com.vibecast.app.data.TrackDownloadManager
import com.vibecast.app.ui.theme.VibeAmber
import com.vibecast.app.ui.theme.VibeCyan
import com.vibecast.app.ui.theme.VibeGreen
import com.vibecast.app.ui.theme.VibeMuted
import com.vibecast.app.ui.theme.VibeRed
import com.vibecast.app.ui.theme.VibeSurface
import com.vibecast.app.ui.theme.VibeSurfaceBorder
import com.vibecast.app.ui.theme.VibeSurfaceHigh
import com.vibecast.app.ui.theme.VibeText
import kotlinx.coroutines.launch
import java.util.Locale

private val SUGGESTED_GENRES = listOf(
    "lofi",
    "ambient",
    "synthwave",
    "rock",
    "piano",
    "electronic",
    "hip hop",
    "jazz",
    "русский рок",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnlineSearchScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current

    LaunchedEffect(Unit) {
        DownloadPreferences.init(context)
    }

    DisposableEffect(Unit) {
        onDispose {
            OnlinePreviewPlayer.stop()
        }
    }

    val folderConfig by DownloadPreferences.folder.collectAsStateWithLifecycle()
    val downloadStates by TrackDownloadManager.states.collectAsStateWithLifecycle()
    val previewState by OnlinePreviewPlayer.state.collectAsStateWithLifecycle()

    var query by remember { mutableStateOf("") }
    var selectedSource by remember { mutableStateOf(MusicSource.ALL) }
    var isSearching by remember { mutableStateOf(false) }
    var hasSearched by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf<List<OnlineTrack>>(emptyList()) }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            DownloadPreferences.setCustomFolder(context, uri)
        }
    }

    fun executeSearch(targetQuery: String = query, targetSource: MusicSource = selectedSource) {
        val clean = targetQuery.trim()
        if (clean.isBlank()) return
        keyboard?.hide()
        OnlinePreviewPlayer.stop()
        scope.launch {
            isSearching = true
            hasSearched = true
            errorText = null
            val response = OnlineTrackSearchService.search(clean, targetSource)
            results = response.tracks
            errorText = response.error
            isSearching = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(18.dp))

        // Header
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Brush.linearGradient(listOf(VibeGreen, VibeCyan))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.CloudDownload,
                    contentDescription = "Поиск треков",
                    tint = Color(0xFF06210F),
                    modifier = Modifier.size(24.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Поиск треков",
                    color = VibeText,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Бесплатные сайты · скачивание в папку",
                    color = VibeMuted,
                    fontSize = 12.sp,
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // Designated Download Folder Card
        DownloadFolderCard(
            config = folderConfig,
            onChooseFolder = { folderPickerLauncher.launch(folderConfig.treeUri) },
            onResetFolder = { DownloadPreferences.resetToDefault(context) },
        )

        Spacer(Modifier.height(12.dp))

        // Search Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = {
                    Text(
                        "Название трека, артист или жанр…",
                        color = VibeMuted,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                singleLine = true,
                maxLines = 1,
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = if (query.isNotEmpty()) VibeGreen else VibeMuted,
                        modifier = Modifier.size(20.dp),
                    )
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Очистить",
                                tint = VibeMuted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { executeSearch() }),
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = VibeGreen,
                    unfocusedBorderColor = VibeSurfaceBorder,
                    focusedContainerColor = VibeSurface,
                    unfocusedContainerColor = VibeSurface,
                    focusedTextColor = VibeText,
                    unfocusedTextColor = VibeText,
                    cursorColor = VibeGreen,
                ),
            )

            Button(
                onClick = { executeSearch() },
                enabled = query.isNotBlank() && !isSearching,
                colors = ButtonDefaults.buttonColors(
                    containerColor = VibeGreen,
                    disabledContainerColor = VibeSurfaceHigh,
                ),
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
                modifier = Modifier.height(54.dp),
            ) {
                Text(
                    text = "Найти",
                    color = if (query.isNotBlank() && !isSearching) Color(0xFF06210F) else VibeMuted,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // Source Filter Chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MusicSource.entries.forEach { source ->
                val isSelected = selectedSource == source
                Surface(
                    onClick = {
                        if (selectedSource != source) {
                            selectedSource = source
                            if (query.isNotBlank()) {
                                executeSearch(query, source)
                            }
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    color = if (isSelected) VibeGreen.copy(alpha = 0.16f) else VibeSurfaceHigh,
                    border = BorderStroke(
                        1.dp,
                        if (isSelected) VibeGreen.copy(alpha = 0.7f) else VibeSurfaceBorder,
                    ),
                ) {
                    Text(
                        text = source.label,
                        color = if (isSelected) VibeGreen else VibeText,
                        fontSize = 12.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // Content Area
        when {
            isSearching -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(
                            color = VibeGreen,
                            modifier = Modifier.size(36.dp),
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = "Ищем бесплатные треки…",
                            color = VibeMuted,
                            fontSize = 14.sp,
                        )
                    }
                }
            }

            errorText != null -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = VibeSurface),
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(1.dp, VibeRed.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = errorText ?: "Ошибка поиска",
                                color = VibeText,
                                fontSize = 14.sp,
                                textAlign = TextAlign.Center,
                            )
                            Spacer(Modifier.height(12.dp))
                            Button(
                                onClick = { executeSearch() },
                                colors = ButtonDefaults.buttonColors(containerColor = VibeGreen),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    tint = Color(0xFF06210F),
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("Повторить", color = Color(0xFF06210F), fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            !hasSearched -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = VibeSurface),
                            shape = RoundedCornerShape(20.dp),
                            border = BorderStroke(1.dp, VibeSurfaceBorder),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(18.dp)) {
                                Text(
                                    text = "Быстрый поиск по жанрам",
                                    color = VibeText,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "Поиск идёт по открытым библиотекам Openverse (Jamendo), ccMixter и Internet Archive. Нажмите на тег или введите свой запрос.",
                                    color = VibeMuted,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                )
                                Spacer(Modifier.height(14.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    SUGGESTED_GENRES.forEach { genre ->
                                        Surface(
                                            onClick = {
                                                query = genre
                                                executeSearch(genre, selectedSource)
                                            },
                                            shape = RoundedCornerShape(10.dp),
                                            color = VibeSurfaceHigh,
                                            border = BorderStroke(1.dp, VibeSurfaceBorder),
                                        ) {
                                            Text(
                                                text = "#$genre",
                                                color = VibeGreen,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Medium,
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            results.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Rounded.MusicNote,
                            contentDescription = null,
                            tint = VibeMuted,
                            modifier = Modifier.size(40.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = "Ничего не найдено",
                            color = VibeText,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Попробуйте другой запрос или выберите источник «Все»",
                            color = VibeMuted,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    item {
                        Text(
                            text = "Найдено треков: ${results.size}",
                            color = VibeMuted,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }

                    items(results, key = { it.id }) { track ->
                        OnlineTrackCard(
                            track = track,
                            downloadState = downloadStates[track.id] ?: DownloadState.Idle,
                            previewState = previewState,
                            onPreviewClick = { OnlinePreviewPlayer.togglePreview(track) },
                            onDownloadClick = { TrackDownloadManager.download(context, track) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadFolderCard(
    config: DownloadFolderConfig,
    onChooseFolder: () -> Unit,
    onResetFolder: () -> Unit,
) {
    Surface(
        color = VibeSurface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, VibeSurfaceBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(VibeGreen.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.FolderOpen,
                    contentDescription = null,
                    tint = VibeGreen,
                    modifier = Modifier.size(19.dp),
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Папка для скачивания",
                    color = VibeMuted,
                    fontSize = 11.sp,
                )
                Text(
                    text = config.displayPath,
                    color = VibeText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (config.isCustom) {
                IconButton(
                    onClick = onResetFolder,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Сбросить папку",
                        tint = VibeMuted,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            OutlinedButton(
                onClick = onChooseFolder,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, VibeGreen.copy(alpha = 0.55f)),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.height(34.dp),
            ) {
                Text(
                    text = "Выбрать",
                    color = VibeGreen,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun OnlineTrackCard(
    track: OnlineTrack,
    downloadState: DownloadState,
    previewState: PreviewState,
    onPreviewClick: () -> Unit,
    onDownloadClick: () -> Unit,
) {
    val isThisPreview = previewState.trackId == track.id
    val isPreparingPreview = isThisPreview && previewState.isPreparing
    val isPlayingPreview = isThisPreview && previewState.isPlaying
    val previewError = if (isThisPreview) previewState.error else null

    Surface(
        color = VibeSurface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            1.dp,
            if (isPlayingPreview) VibeGreen.copy(alpha = 0.55f) else VibeSurfaceBorder,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                // Preview Play/Stop button
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(if (isPlayingPreview) VibeGreen else VibeSurfaceHigh)
                        .border(
                            1.dp,
                            if (isPlayingPreview) VibeGreen else VibeSurfaceBorder,
                            CircleShape,
                        )
                        .clickable(onClick = onPreviewClick),
                    contentAlignment = Alignment.Center,
                ) {
                    if (isPreparingPreview) {
                        CircularProgressIndicator(
                            color = VibeGreen,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Icon(
                            imageVector = if (isPlayingPreview) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlayingPreview) "Стоп" else "Прослушать",
                            tint = if (isPlayingPreview) Color(0xFF06210F) else VibeText,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                Spacer(Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        color = VibeText,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = track.artist,
                        color = VibeMuted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MetaBadge(text = track.sourceLabel, highlight = false)
                        if (track.durationMs > 0L) {
                            MetaBadge(text = formatOnlineDuration(track.durationMs), highlight = false)
                        }
                        if (track.isLive) {
                            MetaBadge(text = "LIVE", highlight = true)
                        } else {
                            MetaBadge(text = track.fileExtension.uppercase(Locale.ROOT), highlight = true)
                        }
                        if (track.sizeBytes > 0L) {
                            MetaBadge(text = formatBytes(track.sizeBytes), highlight = false)
                        }
                    }
                }

                Spacer(Modifier.width(8.dp))

                // Compact download trigger for idle/completed/failed states (hidden for live radio streams)
                if (!track.isLive) {
                    when (downloadState) {
                        is DownloadState.Idle -> {
                            Button(
                                onClick = onDownloadClick,
                                colors = ButtonDefaults.buttonColors(containerColor = VibeGreen),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.height(36.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = "Скачать",
                                    tint = Color(0xFF06210F),
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = "Скачать",
                                    color = Color(0xFF06210F),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                        is DownloadState.Completed -> {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = "Скачано",
                                tint = VibeGreen,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                        is DownloadState.Failed -> {
                            OutlinedButton(
                                onClick = onDownloadClick,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, VibeRed.copy(alpha = 0.6f)),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.height(34.dp),
                            ) {
                                Text(
                                    text = "Повтор",
                                    color = VibeRed,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                        is DownloadState.Resolving, is DownloadState.Downloading -> {
                            // Progress row shown below
                        }
                    }
                }
            }

            if (previewError != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = previewError,
                    color = VibeAmber,
                    fontSize = 11.sp,
                )
            }

            if (!track.isLive) {
                when (downloadState) {
                    is DownloadState.Resolving -> {
                        Spacer(Modifier.height(10.dp))
                        LinearProgressIndicator(
                            color = VibeGreen,
                            trackColor = VibeSurfaceHigh,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp)),
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Получение ссылки на аудиофайл…",
                            color = VibeMuted,
                            fontSize = 11.sp,
                        )
                    }

                    is DownloadState.Downloading -> {
                        Spacer(Modifier.height(10.dp))
                        if (downloadState.progress != null) {
                            LinearProgressIndicator(
                                progress = { downloadState.progress },
                                color = VibeGreen,
                                trackColor = VibeSurfaceHigh,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                            )
                        } else {
                            LinearProgressIndicator(
                                color = VibeGreen,
                                trackColor = VibeSurfaceHigh,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        val pct = downloadState.progress?.let { "${(it * 100).toInt()}% · " } ?: ""
                        val sizeInfo = if (downloadState.totalBytes > 0L) {
                            "${formatBytes(downloadState.bytesRead)} / ${formatBytes(downloadState.totalBytes)}"
                        } else {
                            formatBytes(downloadState.bytesRead)
                        }
                        Text(
                            text = "Скачивание: $pct$sizeInfo",
                            color = VibeGreen,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }

                    is DownloadState.Completed -> {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "Сохранено в ${downloadState.folderLabel}: ${downloadState.fileName}",
                            color = VibeGreen,
                            fontSize = 11.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    is DownloadState.Failed -> {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = downloadState.message,
                            color = VibeRed,
                            fontSize = 11.sp,
                        )
                    }

                    is DownloadState.Idle -> Unit
                }
            }
        }
    }
}

@Composable
private fun MetaBadge(text: String, highlight: Boolean) {
    Surface(
        color = if (highlight) VibeGreen.copy(alpha = 0.14f) else VibeSurfaceHigh,
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = text,
            color = if (highlight) VibeGreen else VibeMuted,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

private fun formatOnlineDuration(durationMs: Long): String {
    val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", min, sec)
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes Б"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.0f КБ", kb)
    val mb = kb / 1024.0
    return String.format(Locale.US, "%.1f МБ", mb)
}
