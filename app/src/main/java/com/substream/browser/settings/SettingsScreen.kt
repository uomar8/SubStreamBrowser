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
import androidx.compose.foundation.layout.widthIn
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

// AI-NOTE: Settings hub (category cards + search + AnimatedContent sub-pages + BackHandler). Each category page
// lives in its own *SettingsPage.kt file. To add a setting: edit the page file, add it to SettingsCategory keywords
// (so Search finds it), and persist via SettingsRepository.


private enum class SettingsCategory(
    val title: String,
    val icon: ImageVector,
    val keywords: String,
) {
    TRANSLATION(
        title = "Subtitles & Translation",
        icon = Icons.Default.Translate,
        keywords = "language google mlkit llm auto translate glossary dictionary spam ads dual",
    ),
    AI_MODELS(
        title = "On-Device AI Models",
        icon = Icons.Default.Memory,
        keywords = "litert qwen whisper offline download import model asr voice llm",
    ),
    SUBTITLE_STYLE(
        title = "Subtitle Appearance",
        icon = Icons.Default.Subtitles,
        keywords = "font size color opacity background shadow bold radius margin rtl preview",
    ),
    BROWSER(
        title = "Browser & Add-ons",
        icon = Icons.Default.Language,
        keywords = "home url search engine adguard ublock dark reader sponsorblock desktop tracking popup https bottom address bar",
    ),
    APPEARANCE_PLAYER(
        title = "Theme & Player",
        icon = Icons.Default.Palette,
        keywords = "amoled black dynamic color material you software decoder gpu cache clear media",
    ),
    GESTURES(
        title = "Gestures & Shortcuts",
        icon = Icons.Default.TouchApp,
        keywords = "swipe double tap hold speed brightness volume pinch zoom cheat sheet",
    ),
    DEBUG(
        title = "Debug Diagnostics",
        icon = Icons.Default.BugReport,
        keywords = "debug hud fps telemetry crash report export txt logs",
    ),
}

@Composable
fun SettingsScreen(
    settings: AppSettings,
    settingsRepository: SettingsRepository,
    mediaState: MediaSessionState,
    mediaRepository: MediaSessionRepository,
    translator: KeylessGoogleTranslator,
    aiModelManager: AiModelManager,
    adguardState: AdGuardState,
    addonStates: List<FirefoxAddonState> = emptyList(),
    onToggleAdGuard: (Boolean) -> Unit,
    onToggleAddon: (key: String, enabled: Boolean) -> Unit = { _, _ -> },
    videoDebugStats: VideoDebugStats = VideoDebugStats(),
    modifier: Modifier = Modifier,
) {
    val aiModelStates by aiModelManager.states.collectAsStateWithLifecycle()
    var activeCategoryName by rememberSaveable { mutableStateOf<String?>(null) }
    val activeCategory = remember(activeCategoryName) {
        activeCategoryName?.let { name -> runCatching { SettingsCategory.valueOf(name) }.getOrNull() }
    }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val selectedLang = remember(settings.defaultTargetLangCode) {
        TargetLanguage.supported.firstOrNull { it.code == settings.defaultTargetLangCode }
            ?: TargetLanguage.supported.first()
    }

    // System Back button returns from a category sub-page back to the Settings Hub
    BackHandler(enabled = activeCategory != null) {
        activeCategoryName = null
    }

    AnimatedContent(
        targetState = activeCategory,
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        label = "settings_nav",
        modifier = modifier.fillMaxSize(),
    ) { category ->
        if (category == null) {
            SettingsHomeHub(
                settings = settings,
                settingsRepository = settingsRepository,
                selectedLang = selectedLang,
                aiModelStates = aiModelStates,
                addonStates = addonStates,
                searchQuery = searchQuery,
                onSearchQueryChange = { searchQuery = it },
                onSelectCategory = { activeCategoryName = it.name },
            )
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                // Sub-page Material 3 top bar
                Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { activeCategoryName = null }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Settings")
                        }
                        Text(
                            text = category.title,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 780.dp)
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                    when (category) {
                        SettingsCategory.TRANSLATION -> TranslationSettingsPage(
                            settings = settings,
                            settingsRepository = settingsRepository,
                            selectedLang = selectedLang,
                        )
                        SettingsCategory.AI_MODELS -> AiModelsSettingsPage(
                            selectedLang = selectedLang,
                            translator = translator,
                            aiModelManager = aiModelManager,
                            aiModelStates = aiModelStates,
                        )
                        SettingsCategory.SUBTITLE_STYLE -> Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                SubtitleStyleControls(
                                    settings = settings,
                                    settingsRepository = settingsRepository,
                                    isRtlPreview = selectedLang.isRtl,
                                    showPreview = true,
                                )
                            }
                        }
                        SettingsCategory.BROWSER -> BrowserSettingsPage(
                            settings = settings,
                            settingsRepository = settingsRepository,
                            adguardState = adguardState,
                            addonStates = addonStates,
                            onToggleAdGuard = onToggleAdGuard,
                            onToggleAddon = onToggleAddon,
                        )
                        SettingsCategory.APPEARANCE_PLAYER -> AppearancePlayerSettingsPage(
                            settings = settings,
                            settingsRepository = settingsRepository,
                            mediaRepository = mediaRepository,
                            translator = translator,
                        )
                        SettingsCategory.GESTURES -> GesturesCheatSheetPage()
                        SettingsCategory.DEBUG -> DebugDiagnosticsPage(
                            settings = settings,
                            settingsRepository = settingsRepository,
                            mediaState = mediaState,
                            mediaRepository = mediaRepository,
                            videoDebugStats = videoDebugStats,
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsHomeHub(
    settings: AppSettings,
    settingsRepository: SettingsRepository,
    selectedLang: TargetLanguage,
    aiModelStates: List<AiModelDownloadState>,
    addonStates: List<FirefoxAddonState>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onSelectCategory: (SettingsCategory) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val downloadedAiCount = aiModelStates.count { it.isDownloaded }
    val downloadingAiCount = aiModelStates.count { it.isDownloading }
    val enabledAddonsCount = addonStates.count { it.isEnabled }

    val categories = remember(AppConfig.SHOW_DEBUG_SETTINGS) {
        SettingsCategory.entries.filter { it != SettingsCategory.DEBUG || AppConfig.SHOW_DEBUG_SETTINGS }
    }
    val filtered = remember(categories, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) categories
        else categories.filter {
            it.title.lowercase().contains(q) || it.keywords.contains(q)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 780.dp)
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Settings",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Text(
                    text = "v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }

        AiMasterToggleCard(
            enabled = settings.aiFeaturesEnabled,
            onToggle = { enabled -> scope.launch { settingsRepository.setAiFeaturesEnabled(enabled) } },
        )

        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { onSearchQueryChange("") }) {
                        Icon(Icons.Default.Close, contentDescription = "Clear search")
                    }
                }
            },
            placeholder = {
                Text(
                    text = "Search settings (Whisper, AMOLED, AdGuard...)",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            modifier = Modifier.fillMaxWidth(),
        )

        if (searchQuery.isBlank()) {
            val aiSnap by com.substream.browser.model.AiTrace.snapshot.collectAsStateWithLifecycle()
            Surface(
                onClick = { onSelectCategory(SettingsCategory.AI_MODELS) },
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (downloadedAiCount > 0) "On-Device AI Ready ($downloadedAiCount models)" else "Set Up Offline AI Models",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        val liveInfo = if (aiSnap.llmModel != "—") {
                            "LLM: ${aiSnap.llmDeviceKind} · ${aiSnap.llmState.label} · ${aiSnap.llmModel}"
                        } else {
                            "${selectedLang.displayName} · ${settings.translationEngineMode.displayName}"
                        }
                        Text(
                            text = liveInfo,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        filtered.forEach { cat ->
            val summary = when (cat) {
                SettingsCategory.TRANSLATION ->
                    "${selectedLang.displayName} · ${settings.translationEngineMode.displayName}"
                SettingsCategory.AI_MODELS -> when {
                    downloadingAiCount > 0 -> "Downloading $downloadingAiCount model(s)..."
                    downloadedAiCount > 0 -> "$downloadedAiCount local model(s) ready · LiteRT-LM & Whisper"
                    else -> "Qwen 2.5 Context LLM & Whisper.cpp Offline ASR"
                }
                SettingsCategory.SUBTITLE_STYLE ->
                    "${settings.subtitleFontSizeSp.toInt()}sp · ${settings.defaultDisplayMode.label} · ${(settings.subtitleBgOpacity * 100).toInt()}% bg"
                SettingsCategory.BROWSER ->
                    "${settings.searchEngine.displayName} · $enabledAddonsCount add-on(s) active"
                SettingsCategory.APPEARANCE_PLAYER -> buildList {
                    if (settings.amoledBlackTheme) add("AMOLED Black")
                    if (settings.dynamicColorTheme) add("Material You")
                    if (settings.preferSoftwareDecoder) add("SW Decoder")
                }.ifEmpty { listOf("Midnight Slate · HW/GPU Decoder · Caches") }.joinToString(" · ")
                SettingsCategory.GESTURES ->
                    "Double-tap ±10s, hold 2x, swipe scrub, pinch zoom"
                SettingsCategory.DEBUG ->
                    if (settings.showVideoDebugStats) "Stability HUD ON · Export .txt report"
                    else "Video telemetry, crash log & .txt report"
            }

            val liveLlmState by com.substream.browser.model.AiTrace.liveLlmState.collectAsStateWithLifecycle()
            val aiDotColor = when (liveLlmState) {
                com.substream.browser.model.AiRunState.ON_HOLD,
                com.substream.browser.model.AiRunState.ACTIVE -> Color(0xFF22C55E)
                com.substream.browser.model.AiRunState.LOADING -> Color(0xFFF59E0B)
                com.substream.browser.model.AiRunState.IDLE -> Color(0xFF94A3B8)
                com.substream.browser.model.AiRunState.ERROR -> Color(0xFFEF4444)
            }
            SettingsCategoryCard(
                icon = cat.icon,
                title = cat.title,
                subtitle = summary,
                isHighlighted = cat == SettingsCategory.AI_MODELS && downloadingAiCount > 0,
                statusDotColor = if (cat == SettingsCategory.DEBUG || cat == SettingsCategory.AI_MODELS) aiDotColor else null,
                onClick = { onSelectCategory(cat) },
            )
        }

        if (filtered.isEmpty()) {
            Text(
                text = "No settings matched \"$searchQuery\".",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SettingsCategoryCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    isHighlighted: Boolean = false,
    statusDotColor: Color? = null,
    onClick: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isHighlighted) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceContainer,
        ),
        border = androidx.compose.foundation.BorderStroke(
            width = 1.dp,
            color = if (isHighlighted) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
            else MaterialTheme.colorScheme.outlineVariant,
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (statusDotColor != null) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(statusDotColor),
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
