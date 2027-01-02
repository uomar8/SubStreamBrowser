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

// AI-NOTE: Player "Tools" bottom sheet (subtitle delay, EQ, speed, audio boost, sleep timer, etc.).
// Extracted from PlayerScreen.kt (v1.3.0). State is hoisted: this file only renders + invokes callbacks.

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun PlayerToolsSheet(
    playerSnap: PlayerSnapshot,
    playerEngine: PlayerEngine,
    settings: AppSettings,
    settingsRepository: SettingsRepository,
    whisperEngine: com.substream.browser.subtitle.WhisperSubtitleEngine,
    selectedVideo: com.substream.browser.model.VideoStream?,
    pageTitle: String,
    cues: List<SubtitleCue>,
    displayMode: SubtitleDisplayMode,
    downloadManager: com.substream.browser.data.OfflineDownloadManager,
    ttsEnabled: Boolean,
    onTtsEnabledChange: (Boolean) -> Unit,
    nightModeEnabled: Boolean,
    onNightModeChange: (Boolean) -> Unit,
    sleepTimerRemainingSec: Int,
    onSleepTimerChange: (Int) -> Unit,
    asrEnabled: Boolean,
    onAsrEnabledChange: (Boolean) -> Unit,
    onRequestAsrPermission: () -> Unit,
    onOpenCast: () -> Unit,
    onOpenLocalVideo: () -> Unit,
    onOpenDirectUrl: () -> Unit,
    onDismiss: () -> Unit,
    onCloseActiveVideo: (() -> Unit)? = null,
    uiSnapshotProvider: (() -> com.substream.browser.model.AiTrace.UiControlSnapshot)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    AdaptiveSheetContainer(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Player Tools & Comfort",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )

            // Audio Boost (100% - 200%)
            Column {
                Text(
                    text = "Audio Boost: ${playerSnap.audioBoostPercent}%",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Slider(
                    value = playerSnap.audioBoostPercent.toFloat(),
                    onValueChange = { playerEngine.setAudioBoostPercent(it.toInt()) },
                    valueRange = 100f..200f,
                    steps = 9,
                )
            }

            // Audio Equalizer Presets
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Audio Equalizer: ${playerSnap.eqPreset.label}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    EqPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = playerSnap.eqPreset == preset,
                            onClick = { playerEngine.setEqPreset(preset) },
                            label = { Text(preset.label) },
                        )
                    }
                }
            }

            // Skip Silence
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Skip Silence", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        "Automatically skip quiet pauses in lectures & videos",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = playerSnap.skipSilence,
                    onCheckedChange = { playerEngine.setSkipSilence(it) },
                )
            }

            // Read Subtitles Aloud (Offline Android TTS)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Read Subtitles Aloud (TTS)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        "Speak translated cues using built-in offline Android voice",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = ttsEnabled, onCheckedChange = onTtsEnabledChange)
            }

            // Night Mode
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Night Mode Filter", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        "Warm dim overlay for comfortable late-night watching",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = nightModeEnabled, onCheckedChange = onNightModeChange)
            }

            // Video Stability Debug Stats Overlay
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Video Stability Stats (Debug HUD)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        "Live FPS, dropped frames, codec, color space, GPU/HW decoder, CPU & RAM",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = settings.showVideoDebugStats,
                    onCheckedChange = { enabled ->
                        playerEngine.setEventLoggerEnabled(enabled)
                        scope.launch { settingsRepository.setShowVideoDebugStats(enabled) }
                    },
                )
            }

            // Sleep Timer
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (sleepTimerRemainingSec > 0) {
                        "Sleep Timer (${sleepTimerRemainingSec / 60}m ${sleepTimerRemainingSec % 60}s left)"
                    } else {
                        "Sleep Timer"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "Off", 15 to "15m", 30 to "30m", 60 to "60m").forEach { (mins, label) ->
                        val isSelected = when (mins) {
                            0 -> sleepTimerRemainingSec <= 0
                            15 -> sleepTimerRemainingSec in 1..900
                            30 -> sleepTimerRemainingSec in 901..1800
                            else -> sleepTimerRemainingSec > 1800
                        }
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                onSleepTimerChange(mins * 60)
                                Toast.makeText(
                                    context,
                                    if (mins == 0) "Sleep timer off" else "Sleep timer set for $mins min",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            },
                            label = { Text(label) },
                        )
                    }
                }
            }

            // Offline Voice-to-Subtitle (Direct Audio Pro Gemma 4 OR Two-Stage Whisper.cpp OR Android mic ASR)
            val appContainer = remember(context) { (context.applicationContext as com.substream.browser.SubStreamApp).container }
            val aiTuning by appContainer.aiModelManager.tuning.config.collectAsStateWithLifecycle()
            val directReady = appContainer.aiModelManager.getActiveLlmModelFile() != null
            val whisperReady = whisperEngine.isModelAvailable()
            val usingDirect = aiTuning.subtitleAudioMode == com.substream.browser.ai.SubtitleAudioMode.DIRECT_AUDIO_PRO && directReady
            val silentReady = usingDirect || whisperReady
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            usingDirect -> "Voice-to-Subtitle (Direct Audio Pro · Gemma 4)"
                            whisperReady -> "Voice-to-Subtitle (Whisper.cpp Offline)"
                            else -> "Voice-to-Subtitle (Live AI ASR)"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = when {
                            usingDirect -> "Single-pass audio→subtitle (no Whisper needed, faster, SRC:/TR: pause-aligned)"
                            whisperReady -> "Taps video audio directly (no mic needed, works with headphones, 99 languages)"
                            else -> "Uses live mic ASR (download Gemma 4 or Whisper Tiny in Settings for silent audio tap)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = asrEnabled,
                    onCheckedChange = { want ->
                        com.substream.browser.model.AiTrace.recordEvent("UI", "CLICK", kv = "src=audio_ai_toggle want=$want direct=$directReady whisper=$whisperReady")
                        if (!want) {
                            onAsrEnabledChange(false)
                        } else if (silentReady) {
                            onAsrEnabledChange(true)
                        } else {
                            val granted = androidx.core.content.ContextCompat.checkSelfPermission(
                                context,
                                android.Manifest.permission.RECORD_AUDIO,
                            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                            if (granted) onAsrEnabledChange(true) else onRequestAsrPermission()
                        }
                    },
                )
            }
            if (directReady || whisperReady) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    com.substream.browser.ai.SubtitleAudioMode.entries.forEach { mode ->
                        FilterChip(
                            selected = aiTuning.subtitleAudioMode == mode,
                            onClick = {
                                com.substream.browser.model.AiTrace.recordEvent("UI", "CLICK", kv = "src=audio_ai_mode mode=${mode.name}")
                                appContainer.aiModelManager.tuning.update { it.copy(subtitleAudioMode = mode) }
                            },
                            label = { Text(mode.label) },
                        )
                    }
                }
            }

            // 1-Tap Translation Engine Switcher (no need to leave Player for Settings)
            Text("Translation Engine", style = MaterialTheme.typography.labelLarge)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                com.substream.browser.data.TranslationEngineMode.entries.forEach { mode ->
                    val shortLabel = when (mode) {
                        com.substream.browser.data.TranslationEngineMode.AUTO_FALLBACK -> "Auto"
                        com.substream.browser.data.TranslationEngineMode.ONLINE_GOOGLE -> "Google Online"
                        com.substream.browser.data.TranslationEngineMode.OFFLINE_MLKIT -> "ML Kit (Offline)"
                        com.substream.browser.data.TranslationEngineMode.LOCAL_LLM_LITERT -> "Local LLM"
                    }
                    FilterChip(
                        selected = settings.translationEngineMode == mode,
                        onClick = { scope.launch { settingsRepository.setTranslationEngineMode(mode) } },
                        label = { Text(shortLabel) },
                    )
                }
            }

            // Offline Download + Cast to TV
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    enabled = selectedVideo != null && !selectedVideo.isBlob && selectedVideo.streamType != "torrent" && !selectedVideo.url.startsWith("content://") && !selectedVideo.url.startsWith("file://"),
                    onClick = {
                        val v = selectedVideo ?: return@Button
                        val title = pageTitle.ifBlank { v.label }
                        downloadManager.startDownload(v, title, cues, displayMode)
                        onDismiss()
                        Toast.makeText(context, "Downloading offline — check Library → Downloads", Toast.LENGTH_LONG).show()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Save Offline", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    enabled = selectedVideo != null && !selectedVideo.isBlob,
                    onClick = onOpenCast,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Cast to TV", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = onOpenLocalVideo, modifier = Modifier.weight(1f)) {
                    Text("Open Local Video", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(onClick = onOpenDirectUrl, modifier = Modifier.weight(1f)) {
                    Text("Open Stream URL", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            // External Player Handoff (VLC / MX Player / MPV)
            OutlinedButton(
                enabled = selectedVideo != null && !selectedVideo.url.isBlank(),
                onClick = {
                    val video = selectedVideo ?: return@OutlinedButton
                    onDismiss()
                    playerEngine.exoPlayer.pause()
                    runCatching {
                        val headerPairs = video.headers.flatMap { (k, v) -> listOf(k, v) }.toTypedArray()
                        val intent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(Uri.parse(video.url), "video/*")
                            putExtra("title", video.label)
                            if (headerPairs.isNotEmpty()) putExtra("headers", headerPairs)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(intent, "Open in External Player"))
                    }.onFailure {
                        Toast.makeText(context, "No external video player found: ${it.message}", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Open in External Player (VLC / MX / MPV)")
            }

            OutlinedButton(
                onClick = {
                    val run = { onCloseActiveVideo?.invoke() ?: playerEngine.stopPlaybackAndBuffering() }
                    val snap = uiSnapshotProvider
                    if (snap != null) com.substream.browser.model.AiTrace.traceUiClick("tools_stop", snap, run) else run()
                    onDismiss()
                    Toast.makeText(context, "Stopped playback & background buffering", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Stop Background Buffering")
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}
