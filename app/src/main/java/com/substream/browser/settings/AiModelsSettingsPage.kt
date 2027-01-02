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

// AI-NOTE: Hub page "On-Device AI Models" (AiModelManager UI: download/pause/resume/delete/import).

@Composable
internal fun AiModelsSettingsPage(
    selectedLang: TargetLanguage,
    translator: KeylessGoogleTranslator,
    aiModelManager: AiModelManager,
    aiModelStates: List<AiModelDownloadState>,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var offlineModelDownloaded by remember { mutableStateOf(false) }
    var offlineModelBusy by remember { mutableStateOf(false) }

    LaunchedEffect(selectedLang.code) {
        offlineModelDownloaded = translator.offlineMlKit.isModelDownloaded(selectedLang.code)
    }

    val importModelLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: "imported_model.litertlm"
            Toast.makeText(context, "Importing $name into app storage...", Toast.LENGTH_SHORT).show()
            aiModelManager.importLocalModel(uri, name)
                .onSuccess { Toast.makeText(context, "Imported ${it.name}!", Toast.LENGTH_LONG).show() }
                .onFailure { Toast.makeText(context, "Import failed: ${it.message}", Toast.LENGTH_LONG).show() }
        }
    }

    // Fast Offline ML Kit Pack (~30 MB)
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    text = "ML Kit Fast Offline Pack (${selectedLang.displayName})",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = when {
                        offlineModelBusy -> "Downloading ~30 MB on-device pack..."
                        offlineModelDownloaded -> "Downloaded on device (100% offline ready)"
                        else -> "Not downloaded (~30 MB, instant offline translation)"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (offlineModelDownloaded) {
                OutlinedButton(
                    enabled = !offlineModelBusy,
                    onClick = {
                        scope.launch {
                            offlineModelBusy = true
                            runCatching { translator.offlineMlKit.deleteModel(selectedLang.code) }
                            offlineModelDownloaded = translator.offlineMlKit.isModelDownloaded(selectedLang.code)
                            offlineModelBusy = false
                            Toast.makeText(context, "Removed offline ${selectedLang.displayName} pack", Toast.LENGTH_SHORT).show()
                        }
                    },
                ) {
                    Text("Delete")
                }
            } else {
                Button(
                    enabled = !offlineModelBusy,
                    onClick = {
                        scope.launch {
                            offlineModelBusy = true
                            runCatching {
                                translator.offlineMlKit.downloadModel("en")
                                translator.offlineMlKit.downloadModel(selectedLang.code)
                            }.onSuccess {
                                Toast.makeText(context, "Offline ${selectedLang.displayName} pack ready!", Toast.LENGTH_SHORT).show()
                            }.onFailure { err ->
                                Toast.makeText(context, "Download failed: ${err.message}", Toast.LENGTH_LONG).show()
                            }
                            offlineModelDownloaded = translator.offlineMlKit.isModelDownloaded(selectedLang.code)
                            offlineModelBusy = false
                        }
                    },
                ) {
                    Text(if (offlineModelBusy) "..." else "Download")
                }
            }
        }
    }

    // Hardware Profiler, Auto/Manual Model Selector, AI Strength Presets & Tuning Parameters
    AiTuningSection(aiModelManager = aiModelManager)
    SplitBufferingTestCard(
        selectedLang = selectedLang,
        translator = translator,
        aiModelManager = aiModelManager,
    )
    AiBenchmarkAndPromptCard(
        selectedLang = selectedLang,
        translator = translator,
        aiModelManager = aiModelManager,
    )

    // LiteRT-LM Context LLMs + Whisper.cpp Offline ASR Models
    Text(
        text = "Context-Aware LLMs & Offline Whisper ASR",
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
    )
    var legacyTaskCount by remember(aiModelStates) { mutableStateOf(aiModelManager.legacyTaskFiles().size) }
    if (legacyTaskCount > 0) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "$legacyTaskCount incompatible legacy .task model(s) found. Delete & re-download .litertlm below.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                OutlinedButton(
                    onClick = {
                        val n = aiModelManager.deleteLegacyTaskModels()
                        legacyTaskCount = 0
                        Toast.makeText(context, "Deleted $n legacy .task model(s)", Toast.LENGTH_SHORT).show()
                    },
                ) { Text("Delete") }
            }
        }
    }
    val selectedLlmId by aiModelManager.selectedLlmId.collectAsStateWithLifecycle()
    val selectedWhisperId by aiModelManager.selectedWhisperId.collectAsStateWithLifecycle()
    aiModelStates.forEach { st ->
        val isActive = remember(st.isDownloaded, selectedLlmId, selectedWhisperId, aiModelStates) {
            st.isDownloaded && aiModelManager.isActiveSelection(st.spec)
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(st.spec.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            if (isActive) {
                                com.substream.browser.ui.components.StatusBadge(
                                    label = "Active",
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                        Text(
                            st.spec.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            st.statusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (st.isDownloaded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        when {
                            st.isDownloading -> {
                                OutlinedButton(onClick = { aiModelManager.cancelDownload(st.spec.id) }) { Text("Pause") }
                                OutlinedButton(
                                    onClick = {
                                        aiModelManager.deleteModel(st.spec.id)
                                        Toast.makeText(context, "Cancelled & deleted ${st.spec.name}", Toast.LENGTH_SHORT).show()
                                    },
                                ) { Text("Delete") }
                            }
                            st.isDownloaded -> {
                                if (!isActive) {
                                    Button(
                                        onClick = {
                                            aiModelManager.selectModel(st.spec)
                                            Toast.makeText(context, "Selected ${st.spec.name}", Toast.LENGTH_SHORT).show()
                                        },
                                    ) { Text("Use") }
                                }
                                OutlinedButton(
                                    onClick = {
                                        aiModelManager.deleteModel(st.spec.id)
                                        Toast.makeText(context, "Deleted ${st.spec.name}", Toast.LENGTH_SHORT).show()
                                    },
                                ) { Text("Delete") }
                            }
                            st.downloadedBytes > 0L -> {
                                Button(onClick = { aiModelManager.startDownload(st.spec.id) }) { Text("Resume") }
                                OutlinedButton(
                                    onClick = {
                                        aiModelManager.deleteModel(st.spec.id)
                                        Toast.makeText(context, "Deleted incomplete ${st.spec.name}", Toast.LENGTH_SHORT).show()
                                    },
                                ) { Text("Delete") }
                            }
                            else -> Button(onClick = { aiModelManager.startDownload(st.spec.id) }) { Text("Download") }
                        }
                    }
                }
                if (st.isDownloading || (!st.isDownloaded && st.downloadedBytes > 0L)) {
                    LinearProgressIndicator(
                        progress = { st.progress },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }

    OutlinedButton(
        onClick = { importModelLauncher.launch(arrayOf("*/*")) },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text("Import Local .litertlm / .bin Model")
    }
}
