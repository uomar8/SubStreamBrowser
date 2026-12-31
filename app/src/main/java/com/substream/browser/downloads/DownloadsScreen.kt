package com.substream.browser.downloads

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.substream.browser.ai.AiModelManager
import com.substream.browser.data.AppSettings
import com.substream.browser.data.MediaSessionRepository
import com.substream.browser.data.OfflineDownloadManager
import com.substream.browser.data.SettingsRepository
import com.substream.browser.data.TorrentSessionState
import com.substream.browser.library.LocalVideoItem
import com.substream.browser.library.LocalVideoScanner
import com.substream.browser.library.LocalVideoSort
import com.substream.browser.model.MediaSessionState
import com.substream.browser.model.SubtitleDisplayMode
import com.substream.browser.player.VideoStreamFormatter
import com.substream.browser.subtitle.SubtitleCharsetDecoder
import com.substream.browser.ui.components.EmptyState
import com.substream.browser.ui.components.SkeletonListCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@Composable
fun DownloadsScreen(
    mediaState: MediaSessionState,
    settings: AppSettings,
    settingsRepository: SettingsRepository,
    repository: MediaSessionRepository,
    downloadManager: OfflineDownloadManager,
    aiModelManager: AiModelManager,
    torrentState: TorrentSessionState?,
    onRescanPage: () -> Unit,
    onOpenPlayer: () -> Unit,
    onStartTorrentStream: (String) -> Unit,
    onStopTorrentStream: () -> Unit,
    onSelectTorrentFile: (Int) -> Unit = {},
    onPlayLocalMedia: (videoUri: String, title: String, subtitleFilePath: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var subTab by rememberSaveable { mutableIntStateOf(0) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showAddUrlDialog by rememberSaveable { mutableStateOf(false) }
    var urlInput by rememberSaveable { mutableStateOf("") }

    val downloads by downloadManager.downloads.collectAsStateWithLifecycle()
    val aiModels by aiModelManager.states.collectAsStateWithLifecycle()
    val activeAiDownloads = remember(aiModels) { aiModels.filter { it.isDownloading } }

    val sortedVideos = remember(mediaState.videos, settings.hideAudioLessM3u8) {
        VideoStreamFormatter.sortForPicker(
            VideoStreamFormatter.filterForPicker(mediaState.videos, settings.hideAudioLessM3u8),
        ).filterNot { it.url.startsWith("http://127.0.0.1") }
    }

    val localVideoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val name = uri.lastPathSegment?.substringAfterLast('/') ?: "Local Video"
            val ext = name.substringAfterLast('.', "mp4").lowercase(Locale.US)
            repository.addManualVideo(uri.toString(), name, ext)
            onOpenPlayer()
        }
    }

    val localSubPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
                    val text = SubtitleCharsetDecoder.decodeBytes(bytes)
                    val name = uri.lastPathSegment?.substringAfterLast('/') ?: "local.srt"
                    val fmt = name.substringAfterLast('.', "srt").lowercase(Locale.US)
                    withContext(Dispatchers.Main) {
                        repository.addLocalSubtitle(name, fmt, text, autoSelect = true)
                        Toast.makeText(context, "Loaded subtitle: $name", Toast.LENGTH_SHORT).show()
                        onOpenPlayer()
                    }
                }.onFailure { err ->
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Failed to read subtitle: ${err.message}", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    val torrentFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onStartTorrentStream(uri.toString())
    }

    val videoPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_VIDEO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    var hasVideoPerm by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, videoPermission) == PackageManager.PERMISSION_GRANTED)
    }
    var localVideos by remember { mutableStateOf<List<LocalVideoItem>>(emptyList()) }
    var scanningVideos by remember { mutableStateOf(false) }
    var selectedFolder by rememberSaveable { mutableStateOf("All") }
    var sortMode by rememberSaveable { mutableStateOf(LocalVideoSort.DATE) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasVideoPerm = granted
        if (granted) {
            scope.launch { scanningVideos = true; localVideos = LocalVideoScanner.scanVideos(context); scanningVideos = false }
        }
    }
    LaunchedEffect(subTab, hasVideoPerm) {
        if (subTab == 2 && hasVideoPerm && localVideos.isEmpty()) {
            scanningVideos = true
            localVideos = LocalVideoScanner.scanVideos(context)
            scanningVideos = false
        }
    }

    if (showAddUrlDialog) {
        AlertDialog(
            onDismissRequest = { showAddUrlDialog = false },
            title = { Text("Add Stream, Magnet, or .torrent URL") },
            text = {
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    placeholder = { Text("https://... / magnet:?xt=... / .m3u8") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            val trimmed = urlInput.trim()
                            if (com.substream.browser.data.InputSecurityGuard.isSafeWebMediaUrl(trimmed, allowBlob = false)) {
                                val type = when {
                                    trimmed.contains(".m3u8", true) -> "hls"
                                    trimmed.contains(".mpd", true) -> "dash"
                                    else -> "mp4"
                                }
                                val v = repository.addManualVideo(trimmed, "Direct Download", type, makeActive = false)
                                downloadManager.startDownload(v, "Direct Download", emptyList(), SubtitleDisplayMode.DUAL)
                                Toast.makeText(context, "Added to Downloads", Toast.LENGTH_SHORT).show()
                                showAddUrlDialog = false
                                subTab = 1
                            } else {
                                Toast.makeText(context, "Enter a valid public HTTP/HTTPS URL", Toast.LENGTH_SHORT).show()
                            }
                        },
                    ) { Text("Download") }
                    Button(
                        onClick = {
                            val trimmed = urlInput.trim()
                            if (trimmed.startsWith("magnet:", true) || trimmed.substringBefore('?').endsWith(".torrent", true)) {
                                showAddUrlDialog = false
                                onStartTorrentStream(trimmed)
                            } else if (com.substream.browser.data.InputSecurityGuard.isSafeWebMediaUrl(trimmed, allowBlob = false) || trimmed.startsWith("rtsp://", true)) {
                                val type = when {
                                    trimmed.startsWith("rtsp://", true) -> "rtsp"
                                    trimmed.contains(".m3u8", true) -> "hls"
                                    trimmed.contains(".mpd", true) -> "dash"
                                    else -> "mp4"
                                }
                                repository.addManualVideo(trimmed, "Direct Stream", type, makeActive = true)
                                showAddUrlDialog = false
                                onOpenPlayer()
                            } else {
                                Toast.makeText(context, "Enter a valid URL or magnet link", Toast.LENGTH_SHORT).show()
                            }
                        },
                    ) { Text("Play") }
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddUrlDialog = false }) { Text("Cancel") }
            },
        )
    }

    Column(modifier = modifier.fillMaxSize()) {
        PrimaryTabRow(selectedTabIndex = subTab) {
            Tab(selected = subTab == 0, onClick = { subTab = 0 }, text = { Text("Video Pick (${sortedVideos.size})", maxLines = 1) })
            val publicDlCount = downloads.count { it.id !in settings.vaultDownloadIds }
            Tab(selected = subTab == 1, onClick = { subTab = 1 }, text = { Text("Downloads (${publicDlCount + activeAiDownloads.size})", maxLines = 1) })
            Tab(selected = subTab == 2, onClick = { subTab = 2 }, text = { Text("File Select", maxLines = 1) })
        }

        Column(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .widthIn(max = 920.dp)
                .fillMaxSize()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    placeholder = {
                        Text(when (subTab) { 0 -> "Filter detected videos & subs..."; 1 -> "Search downloads..."; else -> "Search device videos..." })
                    },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                if (subTab == 0) {
                    IconButton(onClick = onRescanPage) {
                        Icon(Icons.Default.Refresh, contentDescription = "Rescan Page")
                    }
                } else if (subTab == 1) {
                    IconButton(onClick = { showAddUrlDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = "Add URL or Magnet")
                    }
                }
            }

            when (subTab) {
                0 -> {
                    val nowMs = remember(sortedVideos) { System.currentTimeMillis() }
                    val q = searchQuery.trim().lowercase()
                    val filteredVideos = remember(sortedVideos, q) {
                        if (q.isEmpty()) sortedVideos
                        else sortedVideos.filter { it.label.lowercase().contains(q) || it.streamType.lowercase().contains(q) }
                    }
                    val filteredSubs = remember(mediaState.subtitles, q) {
                        if (q.isEmpty()) mediaState.subtitles
                        else mediaState.subtitles.filter { it.label.lowercase().contains(q) || it.lang.lowercase().contains(q) }
                    }

                    if (torrentState != null) {
                        TorrentFilesCard(
                            torrentState = torrentState,
                            mediaState = mediaState,
                            repository = repository,
                            onOpenPlayer = onOpenPlayer,
                            onStopTorrentStream = onStopTorrentStream,
                            onSelectTorrentFile = onSelectTorrentFile,
                        )
                    }

                    if (filteredVideos.isEmpty() && filteredSubs.isEmpty()) {
                        EmptyState(
                            icon = Icons.Default.VideoLibrary,
                            title = "No streams detected yet",
                            message = "Play a video in Browser or tap Refresh to rescan the current page.",
                        )
                    } else {
                        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(filteredVideos, key = { it.id }, contentType = { "picked_video" }) { v ->
                                val isActiveTorrent = v.streamType == "torrent" && torrentState?.sourceUri == v.url
                                Card(
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        if (v.streamType == "torrent") {
                                            if (isActiveTorrent && torrentState.isReadyToPlay) onOpenPlayer()
                                            else onStartTorrentStream(v.url)
                                        } else {
                                            repository.selectVideo(v.id)
                                            onOpenPlayer()
                                        }
                                    },
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = VideoStreamFormatter.dropdownTitle(v, detailed = true),
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            val subLine = if (isActiveTorrent) {
                                                torrentState.statusText
                                            } else {
                                                VideoStreamFormatter.dropdownSubtitle(v, nowMs)
                                            }
                                            Text(
                                                text = subLine,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (isActiveTorrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            val extraInfo = VideoStreamFormatter.pickerExtraInfo(v)
                                            if (extraInfo.isNotBlank()) {
                                                Text(
                                                    text = extraInfo,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                        }
                                        if (v.streamType != "torrent") {
                                            IconButton(onClick = {
                                                val title = v.label.ifBlank { mediaState.pageTitle.ifBlank { "Video" } }
                                                downloadManager.startDownload(v, title, emptyList(), SubtitleDisplayMode.DUAL)
                                                Toast.makeText(context, "Downloading $title", Toast.LENGTH_SHORT).show()
                                                subTab = 1
                                            }) {
                                                Icon(Icons.Default.Download, contentDescription = "Download Video")
                                            }
                                        }
                                        IconButton(onClick = {
                                            if (v.streamType == "torrent") {
                                                if (isActiveTorrent && torrentState.isReadyToPlay) onOpenPlayer()
                                                else onStartTorrentStream(v.url)
                                            } else {
                                                repository.selectVideo(v.id)
                                                onOpenPlayer()
                                            }
                                        }) {
                                            Icon(Icons.Default.PlayArrow, contentDescription = "Play")
                                        }
                                    }
                                }
                            }
                            if (filteredSubs.isNotEmpty()) {
                                item(key = "subs_hdr") {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text("Subtitles (${filteredSubs.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                        if (mediaState.selectedSubtitleId != null) {
                                            TextButton(onClick = { repository.selectSubtitle(null); Toast.makeText(context, "Subtitles turned off", Toast.LENGTH_SHORT).show() }) { Text("Turn Off") }
                                        }
                                    }
                                }
                                items(filteredSubs, key = { it.id }, contentType = { "picked_sub" }) { sub ->
                                    Card(
                                        modifier = Modifier.fillMaxWidth().clickable {
                                            repository.selectSubtitle(sub.id)
                                            Toast.makeText(context, "Selected subtitle: ${sub.label}", Toast.LENGTH_SHORT).show()
                                        },
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(Icons.Default.Subtitles, contentDescription = null, modifier = Modifier.size(20.dp))
                                            Column(modifier = Modifier.weight(1f).padding(horizontal = 10.dp)) {
                                                Text(sub.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                Text(
                                                    "${sub.lang.uppercase()} · ${sub.format} · ${sub.source}${if (sub.isSelected) " · Active" else ""}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            TextButton(onClick = {
                                                repository.selectSubtitle(sub.id)
                                                onOpenPlayer()
                                            }) { Text("Use") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                1 -> DownloadsOfflineTab(
                    downloads = downloads,
                    activeAiDownloads = activeAiDownloads,
                    vaultDownloadIds = settings.vaultDownloadIds,
                    searchQuery = searchQuery,
                    settingsRepository = settingsRepository,
                    downloadManager = downloadManager,
                    aiModelManager = aiModelManager,
                    scope = scope,
                    onPlayLocalMedia = onPlayLocalMedia,
                    modifier = Modifier.weight(1f),
                )

                else -> {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            OutlinedButton(onClick = { localVideoPicker.launch(arrayOf("video/*")) }) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text(" Pick Video", modifier = Modifier.padding(start = 4.dp))
                            }
                        }
                        item {
                            OutlinedButton(onClick = { localSubPicker.launch(arrayOf("text/*", "application/x-subrip", "*/*")) }) {
                                Icon(Icons.Default.Subtitles, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text(" Pick Subtitle", modifier = Modifier.padding(start = 4.dp))
                            }
                        }
                        item {
                            OutlinedButton(onClick = { torrentFilePicker.launch(arrayOf("application/x-bittorrent", "*/*")) }) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Text(" Open .torrent", modifier = Modifier.padding(start = 4.dp))
                            }
                        }
                    }
                    com.substream.browser.library.LibraryLocalVideosTab(
                        hasVideoPerm = hasVideoPerm,
                        scanningVideos = scanningVideos,
                        localVideos = localVideos,
                        selectedFolder = selectedFolder,
                        sortMode = sortMode,
                        searchQuery = searchQuery,
                        onRequestPermission = { permLauncher.launch(videoPermission) },
                        onSelectSort = { sortMode = it },
                        onSelectFolder = { selectedFolder = it },
                        onRefresh = { scope.launch { localVideos = LocalVideoScanner.scanVideos(context) } },
                        onPlayLocalMedia = onPlayLocalMedia,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}
