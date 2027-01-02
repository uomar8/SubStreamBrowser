package com.substream.browser.player

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.provider.OpenableColumns
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import com.substream.browser.data.AppSettings
import com.substream.browser.data.MediaSessionRepository
import com.substream.browser.data.PlaybackResumeStore
import com.substream.browser.data.SettingsRepository
import com.substream.browser.model.MediaSessionState
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.SubtitleDisplayMode
import com.substream.browser.model.TargetLanguage
import com.substream.browser.settings.SubtitleStyleControls
import com.substream.browser.subtitle.KeylessGoogleTranslator
import com.substream.browser.subtitle.SubtitleCleaner
import com.substream.browser.subtitle.SubtitleExporter
import com.substream.browser.subtitle.SubtitleLoader
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.URLEncoder
import java.util.Locale

// AI-NOTE: All Player dialogs: TV cast, cue editor, direct URL/RTSP/IPTV, IPTV channel picker, tap-a-word lookup.
// Extracted from PlayerScreen.kt (v1.3.0). Add new dialogs HERE, not in PlayerScreen.kt.

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerModalDialogs(
    showCastDialog: Boolean,
    onDismissCast: () -> Unit,
    activeCastStatus: String?,
    onActiveCastStatusChange: (String?) -> Unit,
    isScanningCast: Boolean,
    onScanningCastChange: (Boolean) -> Unit,
    castDevices: List<TvCastDevice>,
    onCastDevicesChange: (List<TvCastDevice>) -> Unit,
    selectedVideo: com.substream.browser.model.VideoStream?,
    tvCastManager: TvCastManager,
    exoPlayer: androidx.media3.exoplayer.ExoPlayer,
    editingCue: SubtitleCue?,
    onDismissEditCue: () -> Unit,
    editOrigDraft: String,
    onEditOrigDraftChange: (String) -> Unit,
    editTransDraft: String,
    onEditTransDraftChange: (String) -> Unit,
    cues: List<SubtitleCue>,
    playerEngine: PlayerEngine,
    showDirectUrlDialog: Boolean,
    onDismissDirectUrl: () -> Unit,
    directUrlDraft: String,
    onDirectUrlDraftChange: (String) -> Unit,
    httpClient: okhttp3.OkHttpClient,
    repository: MediaSessionRepository,
    onSelectVideoId: (String) -> Unit,
    onStartTorrentStream: (String) -> Unit = {},
    lookupCueText: String?,
    onDismissLookup: () -> Unit,
    selectedLookupWord: String?,
    onSelectedLookupWordChange: (String?) -> Unit,
    lookupWordTranslation: String?,
    onLookupWordTranslationChange: (String?) -> Unit,
    translator: KeylessGoogleTranslator,
    targetLang: TargetLanguage,
    customDictionaryUrl: String,
    onOpenUrlInBrowser: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var iptvChannels by remember { mutableStateOf<List<IptvChannel>>(emptyList()) }
    var iptvSearch by remember { mutableStateOf("") }
    var showIptvDialog by remember { mutableStateOf(false) }

    // TV Casting Dialog (DLNA/UPnP Discovery + Local HTTP Header-Relay Proxy + Wireless Display)
    if (showCastDialog) {
        AlertDialog(
            onDismissRequest = onDismissCast,
            title = { Text("Cast to TV (Google Cast / DLNA)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (com.substream.browser.player.CastPlaybackBridge.isCastAvailable) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Google Cast / Android TV", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            val routeState = androidx.media3.cast.rememberMediaRouteButtonState()
                            androidx.media3.cast.MediaRouteButton(state = routeState)
                        }
                    }
                    if (!activeCastStatus.isNullOrBlank()) {
                        Text(
                            text = activeCastStatus,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (isScanningCast) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.height(18.dp))
                            Text("Scanning Wi-Fi for Smart TVs / DLNA...", style = MaterialTheme.typography.bodySmall)
                        }
                    } else if (castDevices.isEmpty()) {
                        Text(
                            text = "No DLNA Smart TVs found.\nCheck: same Wi-Fi (not Guest), router AP/client isolation OFF, and 2.4/5 GHz on one subnet — or use Google Cast above.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        castDevices.forEach { dev ->
                            OutlinedButton(
                                onClick = {
                                    val v = selectedVideo ?: return@OutlinedButton
                                    scope.launch {
                                        onActiveCastStatusChange("Connecting to ${dev.name}...")
                                        val res = tvCastManager.castVideo(dev, v, cues)
                                        res.onSuccess { msg ->
                                            exoPlayer.pause()
                                            onActiveCastStatusChange(msg)
                                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                        }.onFailure { err ->
                                            onActiveCastStatusChange("Cast failed: ${err.message}")
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("${dev.name} (${dev.host})", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(android.provider.Settings.ACTION_CAST_SETTINGS))
                            }.onFailure {
                                Toast.makeText(context, "Cast settings unavailable", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Open Android Cast / Wireless Display")
                    }
                }
            },
            confirmButton = {
                if (activeCastStatus != null) {
                    TextButton(
                        onClick = {
                            scope.launch {
                                tvCastManager.stopCast()
                                onActiveCastStatusChange(null)
                                Toast.makeText(context, "Stopped casting", Toast.LENGTH_SHORT).show()
                            }
                        },
                    ) {
                        Text("Stop Cast")
                    }
                } else {
                    TextButton(
                        onClick = {
                            scope.launch {
                                onScanningCastChange(true)
                                onCastDevicesChange(tvCastManager.discoverDevices())
                                onScanningCastChange(false)
                            }
                        },
                    ) {
                        Text("Rescan")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissCast) {
                    Text("Close")
                }
            },
        )
    }

    // Inline Cue Editor Dialog (live updates video overlay immediately)
    if (editingCue != null) {
        AlertDialog(
            onDismissRequest = onDismissEditCue,
            title = { Text("Edit Cue (${formatMmSs(editingCue.startMs)} → ${formatMmSs(editingCue.endMs)})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editOrigDraft,
                        onValueChange = onEditOrigDraftChange,
                        label = { Text("Original") },
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = editTransDraft,
                        onValueChange = onEditTransDraftChange,
                        label = { Text("Translated (${targetLang.displayName})") },
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val updated = cues.map { c ->
                            if (c.index == editingCue.index) {
                                c.copy(
                                    text = editOrigDraft.trim().ifEmpty { c.text },
                                    translatedText = editTransDraft.trim().ifEmpty { null },
                                )
                            } else c
                        }
                        playerEngine.updateCues(updated)
                        onDismissEditCue()
                        Toast.makeText(context, "Subtitle cue updated", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissEditCue) {
                    Text("Cancel")
                }
            },
        )
    }

    // Direct Stream URL / RTSP / IPTV (.m3u) Dialog
    if (showDirectUrlDialog) {
        AlertDialog(
            onDismissRequest = onDismissDirectUrl,
            title = { Text("Direct Stream / RTSP / IPTV") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = directUrlDraft,
                        onValueChange = onDirectUrlDraftChange,
                        placeholder = { Text("https://, rtsp://, magnet:? or .torrent") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(
                        onClick = {
                            val trimmed = directUrlDraft.trim()
                            if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
                                Toast.makeText(context, "Enter an http(s) .m3u/.m3u8 playlist URL", Toast.LENGTH_SHORT).show()
                                return@OutlinedButton
                            }
                            scope.launch {
                                runCatching { IptvParser.fetchFromUrl(httpClient, trimmed) }
                                    .onSuccess { list ->
                                        if (list.isEmpty()) {
                                            Toast.makeText(context, "No IPTV channels found in playlist", Toast.LENGTH_SHORT).show()
                                        } else {
                                            iptvChannels = list
                                            iptvSearch = ""
                                            onDismissDirectUrl()
                                            showIptvDialog = true
                                        }
                                    }
                                    .onFailure { err ->
                                        Toast.makeText(context, "Playlist load failed: ${err.message}", Toast.LENGTH_SHORT).show()
                                    }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Load as IPTV Channel List (.m3u)")
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = directUrlDraft.trim()
                        val isTorrent = trimmed.startsWith("magnet:", ignoreCase = true) ||
                            trimmed.substringBefore('?').substringBefore('#').endsWith(".torrent", ignoreCase = true)
                        if (isTorrent) {
                            onStartTorrentStream(trimmed)
                            onDismissDirectUrl()
                        } else if (trimmed.startsWith("http://") || trimmed.startsWith("https://") || trimmed.startsWith("rtsp://")) {
                            val type = when {
                                trimmed.startsWith("rtsp://", ignoreCase = true) -> "rtsp"
                                trimmed.contains(".m3u8", ignoreCase = true) -> "hls"
                                trimmed.contains(".mpd", ignoreCase = true) -> "dash"
                                else -> "mp4"
                            }
                            val added = repository.addManualVideo(trimmed, "Direct Stream", type)
                            onSelectVideoId(added.id)
                            onDismissDirectUrl()
                        } else {
                            Toast.makeText(context, "Enter http(s), rtsp://, magnet:, or .torrent URL", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Text("Play")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDirectUrl) {
                    Text("Cancel")
                }
            },
        )
    }

    // Searchable IPTV Channel Picker Dialog
    if (showIptvDialog && iptvChannels.isNotEmpty()) {
        val filteredCh = remember(iptvChannels, iptvSearch) {
            val q = iptvSearch.trim().lowercase()
            if (q.isEmpty()) iptvChannels.take(200)
            else iptvChannels.filter {
                it.name.lowercase().contains(q) || it.group.lowercase().contains(q)
            }.take(200)
        }
        AlertDialog(
            onDismissRequest = { showIptvDialog = false },
            title = { Text("IPTV Channels (${iptvChannels.size})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = iptvSearch,
                        onValueChange = { iptvSearch = it },
                        placeholder = { Text("Search channels or group...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val maxListHeight = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.5f).coerceIn(180f, 520f).dp
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = maxListHeight),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(filteredCh, key = { "${it.name}_${it.url}" }, contentType = { "iptv" }) { ch ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val type = when {
                                            ch.url.startsWith("rtsp://", true) -> "rtsp"
                                            ch.url.contains(".m3u8", true) -> "hls"
                                            ch.url.contains(".mpd", true) -> "dash"
                                            else -> "hls"
                                        }
                                        val added = repository.addManualVideo(ch.url, ch.name, type)
                                        onSelectVideoId(added.id)
                                        showIptvDialog = false
                                    },
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(
                                        text = ch.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (ch.group.isNotBlank()) {
                                        Text(
                                            text = ch.group,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showIptvDialog = false }) {
                    Text("Close")
                }
            },
        )
    }

    // Tap-a-Word Instant Lookup Dialog
    if (lookupCueText != null) {
        val words = remember(lookupCueText) {
            lookupCueText
                .split(Regex("""[\s\n]+"""))
                .map { it.trim(',', '.', '!', '?', '"', '\'', '(', ')', '[', ']', ';', ':') }
                .filter { it.isNotBlank() }
                .distinct()
        }
        AlertDialog(
            onDismissRequest = onDismissLookup,
            title = { Text("Tap a Word to Translate") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        words.forEach { word ->
                            FilterChip(
                                selected = selectedLookupWord == word,
                                onClick = {
                                    onSelectedLookupWordChange(word)
                                    onLookupWordTranslationChange("Translating...")
                                    scope.launch {
                                        val tr = runCatching {
                                            translator.translateSingleLine(word, targetLang.code)
                                        }.getOrElse { "Lookup failed" }
                                        onLookupWordTranslationChange(tr)
                                    }
                                },
                                label = { Text(word) },
                            )
                        }
                    }
                    if (selectedLookupWord != null) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = selectedLookupWord,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                                Text(
                                    text = lookupWordTranslation.orEmpty(),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!selectedLookupWord.isNullOrBlank()) {
                        TextButton(
                            onClick = {
                                val q = URLEncoder.encode(selectedLookupWord, "UTF-8")
                                val dictUrl = customDictionaryUrl.replace("%s", q)
                                onDismissLookup()
                                onOpenUrlInBrowser(dictUrl)
                            },
                        ) {
                            Text("Dictionary")
                        }
                    }
                    Button(
                        onClick = {
                            onDismissLookup()
                            if (!exoPlayer.playWhenReady) {
                                com.substream.browser.model.AiTrace.recordEvent("UI", "CLICK", kv = "src=lookup_resume out=OK")
                                exoPlayer.play()
                            }
                        },
                    ) {
                        Text("Resume")
                    }
                }
            },
        )
    }
}
