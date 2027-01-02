package com.substream.browser.player

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.substream.browser.data.AppSettings
import com.substream.browser.data.OfflineDownloadManager
import com.substream.browser.model.AiRunState
import com.substream.browser.model.AiTrace
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.SubtitleDisplayMode
import com.substream.browser.model.SubtitleTrack
import com.substream.browser.model.TargetLanguage
import com.substream.browser.model.VideoStream
import com.substream.browser.subtitle.SubtitleExporter

/**
 * Modular Video / Subtitle / Language / Translate / Download / Export bar for PlayerScreen.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlayerStreamActionBar(
    videos: List<VideoStream>,
    selectedVideo: VideoStream?,
    onSelectVideo: (String) -> Unit,
    subtitles: List<SubtitleTrack>,
    selectedSubtitle: SubtitleTrack?,
    onSelectSubtitle: (String?) -> Unit,
    onOpenLocalSubtitle: () -> Unit,
    targetLang: TargetLanguage,
    onSelectTargetLang: (String) -> Unit,
    isTranslating: Boolean,
    cues: List<SubtitleCue>,
    onTranslate: () -> Unit,
    pageTitle: String,
    displayMode: SubtitleDisplayMode,
    downloadManager: OfflineDownloadManager,
    settings: AppSettings,
    isGoogleCoolingDown: Boolean = false,
) {
    val context = LocalContext.current
    var showVideoMenu by remember { mutableStateOf(false) }
    var showSubMenu by remember { mutableStateOf(false) }
    var showLangMenu by remember { mutableStateOf(false) }
    var showExportMenu by remember { mutableStateOf(false) }

    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(modifier = Modifier.weight(1f)) {
            androidx.compose.material3.Surface(
                shape = MaterialTheme.shapes.extraLarge,
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                color = Color.Transparent,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .combinedClickable(
                        onClick = { showVideoMenu = true },
                        onLongClick = {
                            val url = selectedVideo?.url
                            if (!url.isNullOrBlank()) {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("Video Stream URL", url))
                                Toast.makeText(context, "Copied video stream URL", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "No video stream to copy", Toast.LENGTH_SHORT).show()
                            }
                        },
                    ),
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 12.dp)) {
                    Text(
                        text = VideoStreamFormatter.buttonLabel(selectedVideo, settings.detailedVideoSelector),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            DropdownMenu(expanded = showVideoMenu, onDismissRequest = { showVideoMenu = false }) {
                val sortedVideos = remember(videos, settings.hideAudioLessM3u8) {
                    VideoStreamFormatter.sortForPicker(
                        VideoStreamFormatter.filterForPicker(videos, settings.hideAudioLessM3u8),
                    )
                }
                val nowMs = remember(videos, showVideoMenu) { System.currentTimeMillis() }
                sortedVideos.forEach { v ->
                    DropdownMenuItem(
                        text = {
                            if (settings.detailedVideoSelector) {
                                Column {
                                    Text(
                                        text = VideoStreamFormatter.dropdownTitle(v, true),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (v.isPlaying || v.id == selectedVideo?.id) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = VideoStreamFormatter.dropdownSubtitle(v, nowMs),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            } else {
                                Text(VideoStreamFormatter.dropdownTitle(v, false))
                            }
                        },
                        onClick = {
                            onSelectVideo(v.id)
                            showVideoMenu = false
                        },
                    )
                }
            }
        }
        if (videos.size > 1) {
            IconButton(
                modifier = Modifier.size(36.dp),
                onClick = {
                    val sorted = VideoStreamFormatter.sortForPicker(
                        VideoStreamFormatter.filterForPicker(videos, settings.hideAudioLessM3u8),
                    )
                    if (sorted.isNotEmpty()) {
                        val idx = sorted.indexOfFirst { it.id == selectedVideo?.id }
                        onSelectVideo(sorted[(idx + 1) % sorted.size].id)
                    }
                },
            ) {
                Icon(Icons.Default.SkipNext, contentDescription = "Next Video", modifier = Modifier.size(20.dp))
            }
        }

        Box(modifier = Modifier.weight(1f)) {
            OutlinedButton(
                onClick = { showSubMenu = true },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = selectedSubtitle?.let { "Sub: ${it.label}" } ?: if (subtitles.isNotEmpty()) "Sub: Off" else "Pick Subtitle",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            DropdownMenu(expanded = showSubMenu, onDismissRequest = { showSubMenu = false }) {
                DropdownMenuItem(
                    text = { Text("Off (No Subtitle)${if (selectedSubtitle == null) " ★" else ""}") },
                    onClick = {
                        onSelectSubtitle(null)
                        showSubMenu = false
                    },
                )
                subtitles.forEach { s ->
                    DropdownMenuItem(
                        text = { Text("${s.label} (${s.lang})${if (s.isSelected) " ★" else ""}") },
                        onClick = {
                            onSelectSubtitle(s.id)
                            showSubMenu = false
                        },
                    )
                }
            }
        }

        IconButton(onClick = onOpenLocalSubtitle, modifier = Modifier.size(40.dp)) {
            Icon(Icons.Default.FolderOpen, contentDescription = "Load Local Subtitle")
        }
    }

    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box {
            OutlinedButton(
                onClick = { showLangMenu = true },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(
                    text = targetLang.displayName,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            DropdownMenu(expanded = showLangMenu, onDismissRequest = { showLangMenu = false }) {
                TargetLanguage.supported.forEach { lang ->
                    DropdownMenuItem(
                        text = { Text(lang.displayName) },
                        onClick = {
                            onSelectTargetLang(lang.code)
                            showLangMenu = false
                        },
                    )
                }
            }
        }

        val liveLlmState by AiTrace.liveLlmState.collectAsStateWithLifecycle()
        val isOnline = remember(context) {
            runCatching {
                val cm = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
                caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            }.getOrDefault(true)
        }
        val dotStatus = TranslationDotResolver.resolve(
            engineMode = settings.translationEngineMode,
            liveLlmState = liveLlmState,
            isNetworkOnline = isOnline,
            isGoogleCoolingDown = isGoogleCoolingDown,
        )
        val llmDotColor = when (dotStatus) {
            TranslationDotStatus.READY -> Color(0xFF22C55E)
            TranslationDotStatus.BUSY -> Color(0xFFF59E0B)
            TranslationDotStatus.IDLE -> Color(0xFF94A3B8)
            TranslationDotStatus.UNAVAILABLE -> Color(0xFFEF4444)
        }
        Button(
            enabled = !isTranslating && cues.isNotEmpty(),
            onClick = onTranslate,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            modifier = Modifier.weight(1f),
        ) {
            Box(modifier = Modifier.size(8.dp).background(llmDotColor, CircleShape))
            Spacer(Modifier.size(6.dp))
            Icon(Icons.Default.Translate, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(6.dp))
            Text(
                text = if (isTranslating) "Translating..." else "Translate",
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }

        IconButton(
            enabled = selectedVideo != null &&
                !selectedVideo.isBlob &&
                selectedVideo.streamType != "torrent" &&
                !selectedVideo.url.startsWith("content://") &&
                !selectedVideo.url.startsWith("file://"),
            modifier = Modifier.size(40.dp),
            onClick = {
                val v = selectedVideo ?: return@IconButton
                val title = pageTitle.ifBlank { v.label }
                downloadManager.startDownload(v, title, cues, displayMode)
                val subMsg = if (cues.isNotEmpty()) " + subtitle" else ""
                Toast.makeText(context, "Downloading video$subMsg → Library → Downloads", Toast.LENGTH_LONG).show()
            },
        ) {
            Icon(Icons.Default.Download, contentDescription = "Download Video & Subtitle")
        }

        Box {
            IconButton(
                enabled = cues.isNotEmpty(),
                onClick = { showExportMenu = true },
                modifier = Modifier.size(40.dp),
            ) {
                Icon(Icons.Default.Share, contentDescription = "Export Subtitles")
            }
            DropdownMenu(expanded = showExportMenu, onDismissRequest = { showExportMenu = false }) {
                DropdownMenuItem(
                    text = { Text("Export .VTT") },
                    onClick = {
                        showExportMenu = false
                        runCatching { SubtitleExporter.shareSubtitles(context, cues, displayMode, targetLang.code, "vtt") }
                            .onFailure { Toast.makeText(context, "Export failed: ${it.message}", Toast.LENGTH_SHORT).show() }
                    },
                )
                DropdownMenuItem(
                    text = { Text("Export .SRT") },
                    onClick = {
                        showExportMenu = false
                        runCatching { SubtitleExporter.shareSubtitles(context, cues, displayMode, targetLang.code, "srt") }
                            .onFailure { Toast.makeText(context, "Export failed: ${it.message}", Toast.LENGTH_SHORT).show() }
                    },
                )
            }
        }
    }
}
