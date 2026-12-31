package com.substream.browser.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.substream.browser.ui.components.EmptyState
import com.substream.browser.ui.components.SkeletonListCard
import java.util.Locale

@Composable
fun LibraryLocalVideosTab(
    hasVideoPerm: Boolean,
    scanningVideos: Boolean,
    localVideos: List<LocalVideoItem>,
    selectedFolder: String,
    sortMode: LocalVideoSort,
    searchQuery: String,
    onRequestPermission: () -> Unit,
    onSelectSort: (LocalVideoSort) -> Unit,
    onSelectFolder: (String) -> Unit,
    onRefresh: () -> Unit,
    onPlayLocalMedia: (videoUri: String, title: String, subtitleFilePath: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!hasVideoPerm) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Grant local video permission to browse & play videos from phone storage with dual-subtitle translation.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(onClick = onRequestPermission) {
                    Text("Scan Device Videos")
                }
            }
            return
        }

        val folders = remember(localVideos) {
            listOf("All") + localVideos.map { it.folderName }.distinct().sorted()
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                LocalVideoSort.entries.forEach { s ->
                    FilterChip(
                        selected = sortMode == s,
                        onClick = { onSelectSort(s) },
                        label = { Text(s.label) },
                    )
                }
            }
            IconButton(onClick = onRefresh) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh Local Videos")
            }
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(folders, key = { it }, contentType = { "folder" }) { folder ->
                FilterChip(
                    selected = selectedFolder == folder,
                    onClick = { onSelectFolder(folder) },
                    label = { Text(folder) },
                )
            }
        }

        val visibleVideos = remember(localVideos, selectedFolder, sortMode, searchQuery) {
            val q = searchQuery.trim().lowercase()
            val filtered = localVideos.filter { v ->
                (selectedFolder == "All" || v.folderName == selectedFolder) &&
                    (q.isEmpty() || v.title.lowercase().contains(q) || v.folderName.lowercase().contains(q))
            }
            when (sortMode) {
                LocalVideoSort.DATE -> filtered.sortedByDescending { it.dateAddedSec }
                LocalVideoSort.SIZE -> filtered.sortedByDescending { it.sizeBytes }
                LocalVideoSort.NAME -> filtered.sortedBy { it.title.lowercase() }
            }
        }

        if (scanningVideos) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(3) { SkeletonListCard() }
            }
        } else if (visibleVideos.isEmpty()) {
            EmptyState(
                icon = Icons.Default.VideoLibrary,
                title = "No local videos found",
                message = "Folder: $selectedFolder",
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(visibleVideos, key = { it.id }, contentType = { "local_video" }) { vid ->
                    val mb = vid.sizeBytes / (1024.0 * 1024.0)
                    val mins = (vid.durationMs / 60_000L)
                    val secs = (vid.durationMs / 1000L) % 60L
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPlayLocalMedia(vid.uri.toString(), vid.title, null) },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = vid.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${vid.folderName} · ${String.format(Locale.US, "%d:%02d", mins, secs)} · ${String.format(Locale.US, "%.1f MB", mb)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(Icons.Default.PlayArrow, contentDescription = "Play")
                        }
                    }
                }
            }
        }
    }
}
