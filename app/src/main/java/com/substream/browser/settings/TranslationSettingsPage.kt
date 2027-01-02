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

// AI-NOTE: Hub page "Subtitles & Translation" (engine mode, target language, glossary, dictionary, linter).

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TranslationSettingsPage(
    settings: AppSettings,
    settingsRepository: SettingsRepository,
    selectedLang: TargetLanguage,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showLangMenu by remember { mutableStateOf(false) }
    var glossaryDraft by remember(settings.customGlossary) { mutableStateOf(settings.customGlossary) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Default Target Language", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Box {
                    OutlinedButton(onClick = { showLangMenu = true }) {
                        Text(selectedLang.displayName)
                    }
                    DropdownMenu(expanded = showLangMenu, onDismissRequest = { showLangMenu = false }) {
                        TargetLanguage.supported.forEach { lang ->
                            DropdownMenuItem(
                                text = { Text(lang.displayName) },
                                onClick = {
                                    scope.launch { settingsRepository.setDefaultTargetLang(lang.code) }
                                    showLangMenu = false
                                },
                            )
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Translation Engine (Free, Zero API Keys)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    TranslationEngineMode.entries.forEach { engine ->
                        FilterChip(
                            selected = settings.translationEngineMode == engine,
                            onClick = { scope.launch { settingsRepository.setTranslationEngineMode(engine) } },
                            label = { Text(engine.displayName) },
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Default Subtitle Mode", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SubtitleDisplayMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.defaultDisplayMode == mode,
                            onClick = { scope.launch { settingsRepository.setDefaultDisplayMode(mode) } },
                            label = { Text(mode.label) },
                        )
                    }
                }
            }

            HorizontalDivider()

            SettingSwitchRow(
                title = "Auto-Translate (Subtitles & Audio AI)",
                subtitle = "Automatically translates loaded subtitles and AI audio-to-subtitle while buffering",
                checked = settings.autoTranslate,
                onCheckedChange = { scope.launch { settingsRepository.setAutoTranslate(it) } },
            )
            SettingSwitchRow(
                title = "Clean Subtitle Ads & Watermarks",
                subtitle = "Auto-hide VIP / website spam lines & balance long translations",
                checked = settings.cleanSubtitleAds,
                onCheckedChange = { scope.launch { settingsRepository.setCleanSubtitleAds(it) } },
            )
            SettingSwitchRow(
                title = "Bitmap Subtitle OCR (PGS / VobSub)",
                subtitle = if (settings.aiFeaturesEnabled) {
                    "Offline ML Kit reads image-based MKV subtitles so they can be translated"
                } else {
                    "Turn on AI Features on the Settings screen to enable OCR"
                },
                checked = settings.bitmapSubtitleOcrEnabled && settings.aiFeaturesEnabled,
                onCheckedChange = { if (settings.aiFeaturesEnabled) scope.launch { settingsRepository.setBitmapSubtitleOcrEnabled(it) } },
            )
            if (settings.aiFeaturesEnabled && settings.bitmapSubtitleOcrEnabled) {
                val ocrPrefs = remember(context) { (context.applicationContext as com.substream.browser.SubStreamApp).container.ocrTuningPrefs }
                OcrTuningSection(ocrTuningPrefs = ocrPrefs, enabled = true)
            }

            HorizontalDivider()

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Word Lookup Dictionary (Tap-a-Word)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    DictionaryPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = settings.customDictionaryUrl == preset.urlTemplate,
                            onClick = { scope.launch { settingsRepository.setCustomDictionaryUrl(preset.urlTemplate) } },
                            label = { Text(preset.displayName) },
                        )
                    }
                }
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Custom Glossary / Term Lock", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                "Lock character names or terms (one per line: Source = Target) so translation never alters them.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = glossaryDraft,
                onValueChange = { glossaryDraft = it },
                placeholder = { Text("Example:\nMr. D = السيد د\nSubStream = سب ستريم") },
                minLines = 2,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
                textStyle = MaterialTheme.typography.bodySmall,
            )
            Button(
                onClick = {
                    scope.launch { settingsRepository.setCustomGlossary(glossaryDraft) }
                    Toast.makeText(
                        context,
                        "Glossary saved (${glossaryDraft.lines().count { it.contains('=') }} rules)",
                        Toast.LENGTH_SHORT,
                    ).show()
                },
            ) {
                Text("Save Glossary")
            }
        }
    }
    androidx.compose.material3.OutlinedButton(
        onClick = {
            scope.launch {
                settingsRepository.resetTranslationSettings()
                glossaryDraft = ""
            }
            Toast.makeText(context, "Translation settings reset to defaults", Toast.LENGTH_SHORT).show()
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Reset Translation Settings to Defaults") }
}
