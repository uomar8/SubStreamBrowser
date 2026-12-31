package com.substream.browser.library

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddBox
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.VideoLibrary
import com.substream.browser.ui.components.EmptyState
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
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
import com.substream.browser.data.AppSettings
import com.substream.browser.data.OfflineDownloadManager
import com.substream.browser.data.SettingsRepository
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LibraryScreen(
    settings: AppSettings,
    settingsRepository: SettingsRepository,
    downloadManager: OfflineDownloadManager,
    onOpenUrl: (String) -> Unit,
    onOpenInNewTab: (String) -> Unit,
    onPlayLocalMedia: (videoUri: String, title: String, subtitleFilePath: String?) -> Unit,
    modifier: Modifier = Modifier,
    onOpenCommandPalette: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { androidx.compose.material3.SnackbarHostState() }
    var activeSubTab by rememberSaveable { mutableIntStateOf(0) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var sortAlpha by rememberSaveable { mutableStateOf(false) }
    var compactMode by rememberSaveable { mutableStateOf(false) }
    var scanningVideos by remember { mutableStateOf(false) }

    val downloads by downloadManager.downloads.collectAsStateWithLifecycle()

    // Local video folder scanner state
    val videoPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_VIDEO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    var hasVideoPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, videoPermission) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var localVideos by remember { mutableStateOf<List<LocalVideoItem>>(emptyList()) }
    var selectedFolder by rememberSaveable { mutableStateOf("All") }
    var sortMode by rememberSaveable { mutableStateOf(LocalVideoSort.DATE) }

    val permLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasVideoPerm = granted
        if (granted) {
            scope.launch { scanningVideos = true; localVideos = LocalVideoScanner.scanVideos(context); scanningVideos = false }
        }
    }

    LaunchedEffect(activeSubTab, hasVideoPerm) {
        if (activeSubTab == 3 && hasVideoPerm && localVideos.isEmpty()) {
            scanningVideos = true
            localVideos = LocalVideoScanner.scanVideos(context)
            scanningVideos = false
        }
    }

    androidx.compose.foundation.layout.Box(modifier = modifier.fillMaxSize()) {
    Column(modifier = Modifier.fillMaxSize()) {
        androidx.compose.material3.PrimaryScrollableTabRow(selectedTabIndex = activeSubTab, edgePadding = 8.dp) {
            Tab(selected = activeSubTab == 0, onClick = { activeSubTab = 0 }, text = { Text("Bookmarks (${settings.bookmarks.size})") })
            Tab(selected = activeSubTab == 1, onClick = { activeSubTab = 1 }, text = { Text("History (${settings.history.size})") })
            val publicDownloadCount = remember(downloads, settings.vaultDownloadIds) {
                downloads.count { it.id !in settings.vaultDownloadIds }
            }
            Tab(selected = activeSubTab == 2, onClick = { activeSubTab = 2 }, text = { Text("Downloads ($publicDownloadCount)") })
            Tab(selected = activeSubTab == 3, onClick = { activeSubTab = 3 }, text = { Text("Local Videos") })
        }

        Column(
            modifier = Modifier.fillMaxSize().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    IconButton(onClick = onOpenCommandPalette) {
                        Icon(Icons.Default.PlayArrow, contentDescription = "Quick Jump")
                    }
                },
                placeholder = {
                    Text(when (activeSubTab) { 0 -> "Filter bookmarks..."; 1 -> "Search history..."; 2 -> "Search offline downloads..."; else -> "Search local videos..." })
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (activeSubTab == 0 || activeSubTab == 1) {
                ContinueWatchingStrip(
                    downloads = downloads.filter { it.id !in settings.vaultDownloadIds },
                    onPlay = { rec -> onPlayLocalMedia(Uri.fromFile(File(rec.videoPath)).toString(), rec.title, rec.subtitlePath) },
                )
                LibrarySortAndLayoutRow(
                    sortAlpha = sortAlpha,
                    compactMode = compactMode,
                    onToggleSort = { sortAlpha = !sortAlpha },
                    onToggleCompact = { compactMode = !compactMode },
                )
            }

            when (activeSubTab) {
                0 -> {
                    val filtered = remember(settings.bookmarks, searchQuery, sortAlpha) {
                        val q = searchQuery.trim().lowercase()
                        val base = if (q.isEmpty()) settings.bookmarks
                        else settings.bookmarks.filter { it.title.lowercase().contains(q) || it.url.lowercase().contains(q) }
                        if (sortAlpha) base.sortedBy { it.title.lowercase() } else base
                    }

                    if (com.substream.browser.data.AppSettings.defaultBookmarks.any { d -> settings.bookmarks.none { it.url == d.url } }) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            OutlinedButton(onClick = { scope.launch { settingsRepository.restoreDefaultTestBookmarks() } }) { Text("Add Test Sites") }
                        }
                    }

                    if (filtered.isEmpty()) {
                        EmptyState(
                            icon = Icons.Default.BookmarkBorder,
                            title = if (searchQuery.isBlank()) "No bookmarks yet" else "No matching bookmarks",
                            message = if (searchQuery.isBlank()) "Tap the ★ icon in the Browser address bar to save a site." else null,
                        )
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 320.dp),
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(if (compactMode) 4.dp else 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            gridItems(filtered, key = { it.url }, contentType = { "bookmark" }) { bm ->
                                LibraryItemCard(
                                    title = bm.title, subtitle = bm.url,
                                    onOpen = { onOpenUrl(bm.url) }, onOpenNewTab = { onOpenInNewTab(bm.url) },
                                    onDelete = {
                                        scope.launch {
                                            settingsRepository.removeBookmark(bm.url)
                                            if (snackbarHostState.showSnackbar("Removed ${bm.title}", actionLabel = "Undo") == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                                                settingsRepository.toggleBookmark(bm.title, bm.url)
                                            }
                                        }
                                    },
                                )
                            }
                        }
                    }
                }

                1 -> {
                    val filtered = remember(settings.history, searchQuery) {
                        val q = searchQuery.trim().lowercase()
                        if (q.isEmpty()) settings.history
                        else settings.history.filter {
                            it.title.lowercase().contains(q) || it.url.lowercase().contains(q)
                        }
                    }

                    if (settings.history.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch { settingsRepository.clearHistory() }
                                    Toast.makeText(context, "History cleared", Toast.LENGTH_SHORT).show()
                                },
                            ) {
                                Icon(Icons.Default.DeleteSweep, contentDescription = null)
                                Spacer(Modifier.padding(horizontal = 3.dp))
                                Text("Clear History")
                            }
                        }
                    }

                    if (filtered.isEmpty()) {
                        EmptyState(
                            icon = Icons.Default.History,
                            title = if (searchQuery.isBlank()) "No browsing history yet" else "No matching history",
                        )
                    } else {
                        val timeFmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.US) }
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 320.dp),
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            gridItems(filtered, key = { "${it.url}_${it.visitedAtMs}" }, contentType = { "history" }) { item ->
                                val timeLabel = if (item.visitedAtMs > 0L) timeFmt.format(Date(item.visitedAtMs)) else ""
                                LibraryItemCard(
                                    title = item.title,
                                    subtitle = if (timeLabel.isNotEmpty()) "$timeLabel · ${item.url}" else item.url,
                                    onOpen = { onOpenUrl(item.url) },
                                    onOpenNewTab = { onOpenInNewTab(item.url) },
                                    onDelete = { scope.launch { settingsRepository.removeHistoryItem(item.url) } },
                                )
                            }
                        }
                    }
                }

                2 -> LibraryDownloadsVaultTab(
                    downloads = downloads,
                    vaultIds = settings.vaultDownloadIds,
                    searchQuery = searchQuery,
                    settingsRepository = settingsRepository,
                    downloadManager = downloadManager,
                    scope = scope,
                    onPlayLocalMedia = onPlayLocalMedia,
                    modifier = Modifier.weight(1f),
                )

                else -> LibraryLocalVideosTab(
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
    androidx.compose.material3.SnackbarHost(
        hostState = snackbarHostState,
        modifier = Modifier.align(Alignment.BottomCenter),
    )
    }
}

@Composable
private fun LibraryItemCard(
    title: String,
    subtitle: String,
    onOpen: () -> Unit,
    onOpenNewTab: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onOpenNewTab) {
                Icon(Icons.Default.AddBox, contentDescription = "Open in New Tab")
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Close, contentDescription = "Remove")
            }
        }
    }
}
