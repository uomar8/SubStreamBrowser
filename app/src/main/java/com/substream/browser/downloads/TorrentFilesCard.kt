package com.substream.browser.downloads

import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.substream.browser.data.MediaSessionRepository
import com.substream.browser.data.TorrentFileEntry
import com.substream.browser.data.TorrentSessionState
import com.substream.browser.model.MediaSessionState

@Composable
fun TorrentFilesCard(
    torrentState: TorrentSessionState,
    mediaState: MediaSessionState,
    repository: MediaSessionRepository,
    onOpenPlayer: () -> Unit,
    onStopTorrentStream: () -> Unit,
    onSelectTorrentFile: (Int) -> Unit,
) {
    val context = LocalContext.current
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(torrentState.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(torrentState.statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = onOpenPlayer) { Text("Player") }
                IconButton(onClick = onStopTorrentStream) { Icon(Icons.Default.Close, contentDescription = "Stop Torrent") }
            }
            LinearProgressIndicator(progress = { torrentState.bufferProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
            val showFiles = torrentState.files.size > 1 || torrentState.videoCount > 1
            if (showFiles) {
                HorizontalDivider(modifier = Modifier.padding(top = 4.dp))
                Text(
                    if (torrentState.videoCount > 1) "Select video or subtitle inside torrent (${torrentState.files.size})"
                    else "Files in torrent (${torrentState.files.size})",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    torrentState.files.forEach { entry ->
                        TorrentFileRow(
                            entry = entry,
                            isActiveSub = entry.isSubtitle && mediaState.subtitles.any {
                                it.id == mediaState.selectedSubtitleId && it.label == entry.name
                            },
                            onClick = {
                                if (entry.isVideo) {
                                    onSelectTorrentFile(entry.index)
                                    Toast.makeText(context, if (entry.isReady) "Playing ${entry.name}" else "Buffering ${entry.name}…", Toast.LENGTH_SHORT).show()
                                } else if (entry.isSubtitle) {
                                    val sub = mediaState.subtitles.firstOrNull { it.label == entry.name }
                                    if (sub != null) {
                                        repository.selectSubtitle(sub.id)
                                        Toast.makeText(context, "Subtitle selected: ${entry.name}", Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast.makeText(context, "Subtitle still downloading…", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TorrentFileRow(
    entry: TorrentFileEntry,
    isActiveSub: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val sizeText = Formatter.formatShortFileSize(context, entry.sizeBytes.coerceAtLeast(0L))
    val pct = if (entry.sizeBytes > 0L) ((entry.doneBytes * 100L) / entry.sizeBytes).toInt().coerceIn(0, 100) else 0
    val status = when {
        entry.isVideo && entry.isSelected && entry.isReady -> "Selected · Ready"
        entry.isVideo && entry.isSelected -> "Buffering · $pct%"
        entry.isVideo && entry.isReady -> "Ready"
        entry.isSubtitle && isActiveSub -> "Selected Sub"
        entry.isSubtitle && entry.isReady -> "Sub Ready"
        else -> "$pct%"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = when {
                entry.isSubtitle -> Icons.Default.Subtitles
                entry.isSelected || entry.isReady -> Icons.Default.CheckCircle
                else -> Icons.Default.PlayArrow
            },
            contentDescription = null,
            tint = if (entry.isSelected || isActiveSub) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                entry.name,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (entry.isSelected || isActiveSub) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${if (entry.isVideo) "Video" else "Subtitle"} · $sizeText · $status",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}
