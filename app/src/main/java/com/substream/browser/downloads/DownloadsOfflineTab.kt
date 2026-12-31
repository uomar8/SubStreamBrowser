package com.substream.browser.downloads

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.substream.browser.ai.AiModelDownloadState
import com.substream.browser.ai.AiModelManager
import com.substream.browser.data.OfflineDownloadItem
import com.substream.browser.data.OfflineDownloadManager
import com.substream.browser.data.SettingsRepository
import com.substream.browser.ui.components.EmptyState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@Composable
fun DownloadsOfflineTab(
    downloads: List<OfflineDownloadItem>,
    activeAiDownloads: List<AiModelDownloadState>,
    vaultDownloadIds: Set<String>,
    searchQuery: String,
    settingsRepository: SettingsRepository,
    downloadManager: OfflineDownloadManager,
    aiModelManager: AiModelManager,
    scope: CoroutineScope,
    onPlayLocalMedia: (videoUri: String, title: String, subtitleFilePath: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val q = searchQuery.trim().lowercase()
    val filteredDl = remember(downloads, vaultDownloadIds, q) {
        val pub = downloads.filter { it.id !in vaultDownloadIds }
        if (q.isEmpty()) pub else pub.filter { it.title.lowercase().contains(q) }
    }
    if (filteredDl.isEmpty() && activeAiDownloads.isEmpty()) {
        EmptyState(
            icon = Icons.Default.Download,
            title = "No downloads yet",
            message = "Tap Download on any stream in Video Pick, or tap + to add a URL.",
        )
        return
    }
    LazyColumn(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(activeAiDownloads, key = { "ai_${it.spec.id}" }, contentType = { "ai_dl" }) { ai ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("AI Model: ${ai.spec.name}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text(ai.statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { aiModelManager.cancelDownload(ai.spec.id) }) {
                            Icon(Icons.Default.Close, contentDescription = "Cancel")
                        }
                    }
                    LinearProgressIndicator(progress = { ai.progress }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
        items(filteredDl, key = { it.id }, contentType = { "dl_item" }) { dl ->
            val inVault = dl.id in vaultDownloadIds
            Card(
                modifier = Modifier.fillMaxWidth().clickable(enabled = !dl.isDownloading && File(dl.videoPath).exists()) {
                    onPlayLocalMedia(Uri.fromFile(File(dl.videoPath)).toString(), dl.title, dl.subtitlePath)
                },
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(dl.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val mb = dl.sizeBytes / (1024.0 * 1024.0)
                            Text("${dl.statusText} · ${String.format(Locale.US, "%.1f MB", mb)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { scope.launch { settingsRepository.toggleVaultDownload(dl.id) } }) {
                            Text(if (inVault) "🔓" else "🔒")
                        }
                        if (!dl.isDownloading && File(dl.videoPath).exists()) {
                            IconButton(onClick = {
                                scope.launch(Dispatchers.IO) {
                                    val msg = downloadManager.exportToPublicDownloads(context, dl)
                                        .fold(onSuccess = { "Saved to $it" }, onFailure = { "Export failed: ${it.message}" })
                                    withContext(Dispatchers.Main) { Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
                                }
                            }) { Icon(Icons.Default.Download, contentDescription = "Save to Public Downloads") }
                            IconButton(onClick = {
                                onPlayLocalMedia(Uri.fromFile(File(dl.videoPath)).toString(), dl.title, dl.subtitlePath)
                            }) { Icon(Icons.Default.PlayArrow, contentDescription = "Play") }
                        }
                        IconButton(onClick = { downloadManager.cancelOrDelete(dl.id) }) {
                            Icon(Icons.Default.Close, contentDescription = "Delete")
                        }
                    }
                    if (dl.isDownloading) {
                        LinearProgressIndicator(progress = { dl.progress }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}
