package com.substream.browser.settings

import android.content.Intent
import android.os.Build
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.substream.browser.BuildConfig
import com.substream.browser.ai.AiModelDownloadState
import com.substream.browser.ai.AiModelManager
import com.substream.browser.browser.AdGuardState
import com.substream.browser.browser.FirefoxAddonState
import com.substream.browser.config.AppConfig
import com.substream.browser.data.AppSettings
import com.substream.browser.data.CrashRecorder
import com.substream.browser.data.DictionaryPreset
import com.substream.browser.data.LogSanitizer
import com.substream.browser.data.MediaSessionRepository
import com.substream.browser.data.SearchEngine
import com.substream.browser.data.SettingsRepository
import com.substream.browser.data.TranslationEngineMode
import com.substream.browser.model.MediaSessionState
import com.substream.browser.model.SubtitleDisplayMode
import com.substream.browser.model.TargetLanguage
import com.substream.browser.player.VideoDebugStats
import com.substream.browser.subtitle.KeylessGoogleTranslator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// AI-NOTE: Hub pages "Theme & Player" and "Gestures & Shortcuts" cheat sheet.

@Composable
internal fun AppearancePlayerSettingsPage(
    settings: AppSettings,
    settingsRepository: SettingsRepository,
    mediaRepository: MediaSessionRepository,
    translator: KeylessGoogleTranslator,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Theme", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            SettingSwitchRow(
                title = "AMOLED Pure-Black Theme",
                subtitle = "True #000000 black surfaces to save OLED battery & boost contrast",
                checked = settings.amoledBlackTheme,
                onCheckedChange = { scope.launch { settingsRepository.setAmoledBlackTheme(it) } },
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                SettingSwitchRow(
                    title = "Material You Dynamic Color",
                    subtitle = "Match app accent colors to your Android wallpaper (Android 12+)",
                    checked = settings.dynamicColorTheme,
                    onCheckedChange = { scope.launch { settingsRepository.setDynamicColorTheme(it) } },
                )
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Video Decoder & Storage", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            SettingSwitchRow(
                title = "Software Video Decoder Fallback",
                subtitle = "Prefer CPU software video decoding if GPU glitches on 10-bit HEVC or AV1",
                checked = settings.preferSoftwareDecoder,
                onCheckedChange = { scope.launch { settingsRepository.setPreferSoftwareDecoder(it) } },
            )
            SettingSwitchRow(
                title = "Detailed Video Stream Info",
                subtitle = "Show resolution, duration, source, score & age in the Player video picker",
                checked = settings.detailedVideoSelector,
                onCheckedChange = { scope.launch { settingsRepository.setDetailedVideoSelector(it) } },
            )
            var cacheStats by remember { mutableStateOf(com.substream.browser.data.MediaCacheManager.stats(context)) }
            HorizontalDivider()
            Text(
                text = "Buffering & Video Cache (Auto-Clean)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            SettingSwitchRow(
                title = "Pause Video While Buffering / Translating",
                subtitle = "Automatically pauses playback to build buffer, disk cache, and AI translations, then auto-resumes",
                checked = settings.pauseWhileBufferingOrTranslating,
                onCheckedChange = { scope.launch { settingsRepository.setPauseWhileBufferingOrTranslating(it) } },
            )
            SettingSwitchRow(
                title = "Auto Buffer Size",
                subtitle = "Dynamically adjusts ahead-buffer (45s–600s) from internet speed, playback speed & AI speed",
                checked = settings.autoBufferMode,
                onCheckedChange = { scope.launch { settingsRepository.setAutoBufferMode(it) } },
            )
            if (!settings.autoBufferMode) {
                Text(
                    text = "Manual Buffer Ahead: ${settings.bufferTargetSec}s (${settings.bufferTargetSec / 60}m ${settings.bufferTargetSec % 60}s)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                androidx.compose.material3.Slider(
                    value = settings.bufferTargetSec.toFloat(),
                    onValueChange = { scope.launch { settingsRepository.setBufferTargetSec(it.toInt()) } },
                    valueRange = 30f..600f,
                    steps = 18,
                )
            }
            Text(
                text = "Disk Cache Limit · Used: ${cacheStats.mediaMb} MB media · ${cacheStats.torrentMb} MB torrents",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(-1 to "Auto", 0 to "Off", 512 to "512 MB", 1024 to "1 GB", 2048 to "2 GB").forEach { (mb, label) ->
                    FilterChip(
                        selected = settings.mediaCacheLimitMb == mb,
                        onClick = { scope.launch { settingsRepository.setMediaCacheLimitMb(mb) } },
                        label = { Text(label, maxLines = 1) },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        mediaRepository.clearDetections()
                        Toast.makeText(context, "Cleared detected streams", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Clear Media", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                OutlinedButton(
                    onClick = {
                        translator.clearCache()
                        com.substream.browser.data.MediaCacheManager.clearAll(context)
                        cacheStats = com.substream.browser.data.MediaCacheManager.stats(context)
                        Toast.makeText(context, "Video, torrent & translation cache cleared", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Clear All (${cacheStats.totalMb} MB)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            OutlinedButton(
                onClick = {
                    scope.launch { settingsRepository.resetAppearancePlayerSettings() }
                    Toast.makeText(context, "Appearance & player settings reset to defaults", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Reset Appearance & Player Defaults") }
        }
    }
}

@Composable
internal fun GesturesCheatSheetPage() {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val tips = listOf(
                "Swipe address bar left / right" to "Switch between open browser tabs",
                "Double-tap left / right (Player)" to "Seek -10s / +10s",
                "Press & hold (Fullscreen)" to "Temporary 2.0x speed until release",
                "Swipe horizontally (Fullscreen)" to "Smooth timeline scrub with timestamp preview",
                "Swipe left / right vertically (Fullscreen)" to "Adjust screen brightness / volume (0–100%)",
                "Pinch with two fingers (Fullscreen)" to "Zoom video 1.0x – 3.0x",
                "Long-press 'Video:' button" to "Copy detected stream URL to clipboard",
                "Long-press any subtitle line" to "Sync subtitle timing to current video time",
                "Tap ☆ / Edit / Words on a subtitle" to "Bookmark (CSV), edit live, or translate a word",
            )
            tips.forEachIndexed { idx, (gesture, action) ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = gesture,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(0.46f).padding(end = 8.dp),
                    )
                    Text(
                        text = action,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(0.54f),
                    )
                }
                if (idx < tips.lastIndex) HorizontalDivider()
            }
        }
    }
}
