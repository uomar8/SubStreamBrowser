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

// AI-NOTE: Hub page "Browser & Add-ons" (search engine, HTTPS-only, popups, AMO add-ons, per-domain prefs).

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BrowserSettingsPage(
    settings: AppSettings,
    settingsRepository: SettingsRepository,
    adguardState: AdGuardState,
    addonStates: List<FirefoxAddonState>,
    onToggleAdGuard: (Boolean) -> Unit,
    onToggleAddon: (key: String, enabled: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var homeUrlDraft by remember(settings.homeUrl) { mutableStateOf(settings.homeUrl) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = homeUrlDraft,
                onValueChange = { homeUrlDraft = it },
                label = { Text("Home / Startup URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = {
                    scope.launch { settingsRepository.setHomeUrl(homeUrlDraft) }
                    Toast.makeText(context, "Home URL saved", Toast.LENGTH_SHORT).show()
                },
            ) {
                Text("Save Home URL")
            }

            HorizontalDivider()

            Text("Default Search Engine", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SearchEngine.entries.forEach { engine ->
                    FilterChip(
                        selected = settings.searchEngine == engine,
                        onClick = { scope.launch { settingsRepository.setSearchEngine(engine) } },
                        label = { Text(engine.displayName) },
                    )
                }
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Firefox Add-ons (Mozilla AMO)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (addonStates.isNotEmpty()) {
                addonStates.forEach { addon ->
                    SettingSwitchRow(
                        title = addon.name,
                        subtitle = if (addon.isInstalled || addon.isBusy) addon.statusText else addon.description,
                        checked = addon.isEnabled,
                        enabled = !addon.isBusy,
                        onCheckedChange = { onToggleAddon(addon.key, it) },
                    )
                }
            } else {
                SettingSwitchRow(
                    title = "AdGuard AdBlocker (Firefox Add-on)",
                    subtitle = adguardState.statusText,
                    checked = adguardState.isEnabled,
                    enabled = !adguardState.isBusy,
                    onCheckedChange = onToggleAdGuard,
                )
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Privacy & Navigation", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            SettingSwitchRow(
                title = "Desktop Website Mode",
                subtitle = "Genuine Firefox Desktop User-Agent (Cloudflare-safe)",
                checked = settings.desktopMode,
                onCheckedChange = { scope.launch { settingsRepository.setDesktopMode(it) } },
            )
            SettingSwitchRow(
                title = "Tracking & Ad Protection",
                subtitle = "GeckoView built-in anti-tracking & safe browsing",
                checked = settings.trackingProtectionEnabled,
                onCheckedChange = { scope.launch { settingsRepository.setTrackingProtection(it) } },
            )
            SettingSwitchRow(
                title = "Auto-Block Site Popups",
                subtitle = "Silently block websites from opening popup ad tabs",
                checked = settings.autoBlockSitePopups,
                onCheckedChange = { scope.launch { settingsRepository.setAutoBlockSitePopups(it) } },
            )
            SettingSwitchRow(
                title = "HTTPS-Only Mode",
                subtitle = "Automatically upgrade connections to encrypted HTTPS",
                checked = settings.httpsOnlyMode,
                onCheckedChange = { scope.launch { settingsRepository.setHttpsOnlyMode(it) } },
            )
            SettingSwitchRow(
                title = "Bottom Address Bar",
                subtitle = "Move browser toolbar to the bottom for one-handed reach",
                checked = settings.bottomAddressBar,
                onCheckedChange = { scope.launch { settingsRepository.setBottomAddressBar(it) } },
            )
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Streaming Shield & Detection", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            SettingSwitchRow(
                title = "Block External App Launches",
                subtitle = "Stop intent:// and Play Store redirects from hijacking streaming taps",
                checked = settings.blockExternalAppLaunches,
                onCheckedChange = { scope.launch { settingsRepository.setBlockExternalAppLaunches(it) } },
            )
            SettingSwitchRow(
                title = "Block JS Alert / Confirm Dialogs",
                subtitle = "Silence spammy JavaScript popup alerts on streaming sites",
                checked = settings.blockJsDialogs,
                onCheckedChange = { scope.launch { settingsRepository.setBlockJsDialogs(it) } },
            )
            SettingSwitchRow(
                title = "Clear Video List on URL Change",
                subtitle = "Clear old streams automatically when switching pages or episodes (SPA-safe)",
                checked = settings.clearVideosOnUrlChange,
                onCheckedChange = { scope.launch { settingsRepository.setClearVideosOnUrlChange(it) } },
            )
            SettingSwitchRow(
                title = "Hide Audio-less .m3u8 Variants",
                subtitle = "Hide video-only adaptive HLS playlists when a master playlist is available",
                checked = settings.hideAudioLessM3u8,
                onCheckedChange = { scope.launch { settingsRepository.setHideAudioLessM3u8(it) } },
            )
            SettingSwitchRow(
                title = "Disable MPEG-DASH (.mpd)",
                subtitle = "Skip .mpd streams so sites fall back to cleaner .m3u8 HLS or .mp4",
                checked = settings.disableMpegDash,
                onCheckedChange = { scope.launch { settingsRepository.setDisableMpegDash(it) } },
            )
            SettingSwitchRow(
                title = "Require Touch to Play Video",
                subtitle = "Block silent autoplay videos on websites until you tap play",
                checked = settings.requireTouchToPlayVideo,
                onCheckedChange = { scope.launch { settingsRepository.setRequireTouchToPlayVideo(it) } },
            )
        }
    }
    androidx.compose.material3.OutlinedButton(
        onClick = {
            scope.launch { settingsRepository.resetBrowserSettings() }
            Toast.makeText(context, "Browser & shield settings reset to defaults", Toast.LENGTH_SHORT).show()
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Reset Browser Settings to Defaults") }
}
