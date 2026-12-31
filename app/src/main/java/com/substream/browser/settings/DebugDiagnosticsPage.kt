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

// AI-NOTE: Debug page + `buildDebugReport`. Must stay gated by AppConfig.SHOW_DEBUG_SETTINGS and pass all
// text through LogSanitizer (AGENTS.md invariants #5, #6). Export is a .txt share, never Copy.

@Composable
internal fun DebugDiagnosticsPage(
    settings: AppSettings,
    settingsRepository: SettingsRepository,
    mediaState: MediaSessionState,
    mediaRepository: MediaSessionRepository,
    videoDebugStats: VideoDebugStats,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var lastCrash by remember { mutableStateOf<String?>(null) }
    androidx.compose.runtime.LaunchedEffect(mediaState.debugLogs.size) {
        lastCrash = withContext(Dispatchers.IO) { CrashRecorder.readLastCrash(context) }
    }
    var diagRecoveryOn by remember { mutableStateOf(CrashRecorder.isLogcatInDebugEnabled(context)) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingSwitchRow(
                title = "Debug Mode & Video Stability HUD",
                subtitle = "When OFF: zero CPU, RAM, or logging overhead. When ON: live HUD + full AI/video trace.",
                checked = settings.showVideoDebugStats,
                onCheckedChange = { enabled ->
                    com.substream.browser.model.AiTrace.debugEnabled = enabled
                    scope.launch { settingsRepository.setShowVideoDebugStats(enabled) }
                },
            )
            SettingSwitchRow(
                title = "Startup Recovery & Logcat in Debug",
                subtitle = "Catches startup crashes without PC and appends this app's logcat to substream_debug_report.txt.",
                checked = diagRecoveryOn,
                onCheckedChange = { enabled ->
                    diagRecoveryOn = enabled
                    CrashRecorder.setDiagnosticsEnabled(context, enabled)
                },
            )
            HorizontalDivider()
            Text(
                text = "Telemetry: ${videoDebugStats.resolution} @ ${videoDebugStats.fps} · Drop ${videoDebugStats.droppedFrames}/${videoDebugStats.renderedFrames}\n" +
                    "Load: ${videoDebugStats.timeToFirstFrameMs}ms · Rebuf: ${videoDebugStats.rebufferCount} (${videoDebugStats.totalRebufferMs}ms)\n" +
                    "V: ${videoDebugStats.videoCodec} (${videoDebugStats.videoDecoder})\n" +
                    "Color: ${videoDebugStats.colorInfo} · A: ${videoDebugStats.audioCodec}\n" +
                    "CPU: ${videoDebugStats.cpuPercent}% · App RAM: ${videoDebugStats.appRamMb} MB · Free: ${videoDebugStats.availRamMb} MB",
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            val crashText = lastCrash
            if (!crashText.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF2D1215), RoundedCornerShape(8.dp))
                        .padding(10.dp),
                ) {
                    Text(
                        text = "Last Crash:\n${crashText.take(700)}",
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFFFCA5A5),
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        scope.launch {
                            runCatching {
                                val uri = withContext(Dispatchers.IO) {
                                    val aiTuning = com.substream.browser.ai.AiTuningPrefs(
                                        context,
                                        com.substream.browser.ai.DeviceAiProfiler.inspect(context),
                                    ).config.value
                                    val ocrTuning = (context.applicationContext as com.substream.browser.SubStreamApp).container.ocrTuningPrefs.config.value
                                    val report = buildDebugReport(
                                        state = mediaState,
                                        videoStats = videoDebugStats,
                                        lastCrash = CrashRecorder.readLastCrash(context),
                                        settings = settings,
                                        clearNavRuntime = mediaRepository.clearVideosOnUrlChange,
                                        noDashRuntime = mediaRepository.disableMpegDash,
                                        aiTuning = aiTuning,
                                        ocrTuning = ocrTuning,
                                        selfLogcat = if (CrashRecorder.isLogcatInDebugEnabled(context)) CrashRecorder.readSelfLogcat(150) else null,
                                    )
                                    val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
                                    val outFile = File(outDir, "substream_debug_report.txt")
                                    outFile.writeText(report)
                                    FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.fileprovider",
                                        outFile,
                                    )
                                }
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    putExtra(Intent.EXTRA_SUBJECT, "SubStream Browser Debug Report")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(shareIntent, "Export Debug Report (.txt)"))
                            }.onFailure { err ->
                                Toast.makeText(context, "Export failed: ${err.message}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                ) {
                    Text("Export (.txt)")
                }
                OutlinedButton(
                    onClick = {
                        mediaRepository.clearDebugLogs()
                        CrashRecorder.clearLastCrash(context)
                    },
                ) {
                    Text("Clear Logs")
                }
            }

            if (mediaState.debugLogs.isNotEmpty()) {
                Text("Recent Events (links hidden):", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF0B0D13), RoundedCornerShape(8.dp))
                        .padding(10.dp),
                ) {
                    Text(
                        text = mediaState.debugLogs.take(35).joinToString("\n"),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFFCBD5E1),
                    )
                }
            }
        }
    }
    DebugAiLabCard(targetLangCode = settings.defaultTargetLangCode)
    DebugRuntimeAuditCard()
}

internal fun buildDebugReport(
    state: MediaSessionState,
    videoStats: VideoDebugStats,
    lastCrash: String?,
    settings: AppSettings? = null,
    clearNavRuntime: Boolean? = null,
    noDashRuntime: Boolean? = null,
    aiTuning: com.substream.browser.ai.AiTuningConfig? = null,
    ocrTuning: com.substream.browser.ai.OcrTuningConfig? = null,
    selfLogcat: String? = null,
): String = buildString {
    appendLine("=== SubStream Browser Debug Report (Links Redacted) ===")
    appendLine("Page: [hidden]")
    appendLine("Lifecycle: ${state.mediaLifecycle} · RescanNonce: ${state.rescanNonce}")
    appendLine("Video Telemetry: ${videoStats.resolution} @ ${videoStats.fps} · Drop=${videoStats.droppedFrames}/${videoStats.renderedFrames} · Bitrate=${videoStats.bitrateKbps}kbps · Pixels=${if (videoStats.framesChanging) "CHANGING (${videoStats.renderedFps}fps)" else "STATIC/STOPPED"}")
    appendLine("Stability: Load=${videoStats.timeToFirstFrameMs}ms · Rebuf=${videoStats.rebufferCount} (${videoStats.totalRebufferMs}ms)")
    appendLine("Decoders: V=${videoStats.videoCodec} (${videoStats.videoDecoder}) · Color=${videoStats.colorInfo} · A=${videoStats.audioCodec} (${videoStats.audioDecoder})")
    val fdCount = runCatching { java.io.File("/proc/self/fd").listFiles()?.size ?: -1 }.getOrDefault(-1)
    appendLine("Device: ${android.os.Build.MODEL} · API ${android.os.Build.VERSION.SDK_INT} · ABI=${android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "?"} · FDs=$fdCount · Threads=${Thread.activeCount()}")
    appendLine("Perf: CPU=${videoStats.cpuPercent}% · AppRAM=${videoStats.appRamMb}MB · FreeRAM=${videoStats.availRamMb}MB")
    com.substream.browser.data.RuntimeHealthTracker.formatReportOrNull()?.let {
        appendLine("Runtime Health: $it")
    }
    if (settings != null) {
        appendLine(
            "Settings (Sub/Trans): lang=${settings.defaultTargetLangCode} · mode=${settings.defaultDisplayMode.name} · engine=${settings.translationEngineMode.name} · " +
                "autoTrans=${settings.autoTranslate} · cleanAds=${settings.cleanSubtitleAds} · aiOn=${settings.aiFeaturesEnabled} · ocrOn=${settings.bitmapSubtitleOcrEnabled} · glossary=${settings.parsedGlossary().size} · " +
                "font=${settings.subtitleFontSizeSp.toInt()}/${settings.originalFontSizeSp.toInt()}sp",
        )
        appendLine(
            "Settings (Browser/Player): track=${settings.trackingProtectionEnabled} · https=${settings.httpsOnlyMode} · desktop=${settings.desktopMode} · " +
                "adPopups=${settings.autoBlockSitePopups} · extApps=${settings.blockExternalAppLaunches} · jsDlg=${settings.blockJsDialogs} · " +
                "touchPlay=${settings.requireTouchToPlayVideo} · clearNav=${settings.clearVideosOnUrlChange}(rt=${clearNavRuntime ?: "?"}) · " +
                "hideNoAudio=${settings.hideAudioLessM3u8} · noDash=${settings.disableMpegDash}(rt=${noDashRuntime ?: "?"}) · " +
                "swDec=${settings.preferSoftwareDecoder}(dec=${videoStats.videoDecoder}) · cache=${settings.mediaCacheLimitMb}MB · " +
                "autoBuf=${settings.autoBufferMode}(${settings.bufferTargetSec}s) · pausePrep=${settings.pauseWhileBufferingOrTranslating} · " +
                "amoled=${settings.amoledBlackTheme} · dynColor=${settings.dynamicColorTheme} · bottomBar=${settings.bottomAddressBar} · hud=${settings.showVideoDebugStats}",
        )
    }
    if (aiTuning != null) {
        appendLine(
            "Settings (AI Tuning): preset=${aiTuning.preset.name} · autoModel=${aiTuning.autoSelectModels} · backend=${aiTuning.llmBackend.name} · " +
                "prewarm=${aiTuning.gpuPrewarmReady} · mtp=${aiTuning.enableMtpSpeculative} · think=${aiTuning.enableThinking}(${aiTuning.thinkingBudgetTokens}) · " +
                "temp=${aiTuning.llmTemperature} · topK=${aiTuning.llmTopK} · topP=${aiTuning.llmTopP} · maxTok=${aiTuning.llmMaxTokens} · " +
                "win=${aiTuning.llmWindowSize} · ctx=${aiTuning.llmContextLines} · wT=${aiTuning.whisperThreads} · " +
                "wWin=${aiTuning.whisperWindowSec}s · wPre=${aiTuning.whisperPreBufferSec}s · wLead=${aiTuning.whisperMaxLeadSec}s",
        )
    }
    if (ocrTuning != null) {
        appendLine("Settings (OCR Tuning): ${ocrTuning.toSummaryString()}")
    }
    com.substream.browser.ai.DeviceAiProfiler.cachedProfile?.let { hw ->
        val perf = when (aiTuning?.preset) {
            com.substream.browser.ai.AiStrengthPreset.FAST -> com.substream.browser.ai.AiPerformanceProfile.FAST
            com.substream.browser.ai.AiStrengthPreset.MAX_QUALITY, com.substream.browser.ai.AiStrengthPreset.QUALITY -> com.substream.browser.ai.AiPerformanceProfile.MAX_QUALITY
            else -> com.substream.browser.ai.AiPerformanceProfile.BALANCED
        }
        appendLine("Hardware Profile: ${hw.summaryText}")
        appendLine("Resolved AI Tuning (${perf.name}): ${com.substream.browser.ai.DeviceAiProfiler.resolveTuning(hw, perf).toSummaryString()}")
    }
    val aiSnap = com.substream.browser.model.AiTrace.snapshot.value
    appendLine(
        "AI Status: LLM=[${aiSnap.llmDeviceKind} · ${aiSnap.llmState.label} · ${aiSnap.llmSpeedLabel} · ${aiSnap.llmBackend} · ${aiSnap.llmModel} · ok=${aiSnap.llmOkWindows}/${aiSnap.llmOkWindows + aiSnap.llmFallbackWindows} · last=${aiSnap.llmLastMs}ms avg=${aiSnap.llmAvgMs}ms · think=${aiSnap.llmThinkOn}] · " +
            "Whisper=[CPU ${aiSnap.whisperThreads}T · ${aiSnap.whisperState.label} · ${aiSnap.whisperSpeedLabel} · ${aiSnap.whisperModel} · win=${aiSnap.whisperWindows} · last=${aiSnap.whisperLastMs}ms/${aiSnap.whisperLastDurMs}ms]",
    )
    appendLine("AI Last Events: LLM=[${com.substream.browser.model.AiTrace.lastLlmInit} | ${com.substream.browser.model.AiTrace.lastLlmEvent}] · Whisper=[${com.substream.browser.model.AiTrace.lastWhisperEvent}] · OCR=[${com.substream.browser.model.AiTrace.lastOcrEvent}]")
    appendLine("Last Player Error: ${LogSanitizer.redactUrls(com.substream.browser.model.AiTrace.lastPlayerError.ifBlank { "none" })}")
    appendLine("Buffer Policy: ${com.substream.browser.model.AiTrace.lastBufferPolicy}")
    appendLine("Torrent: ${com.substream.browser.model.AiTrace.lastTorrentStatus}")
    appendLine("Coordinator: ${LogSanitizer.redactUrls(com.substream.browser.model.AiTrace.lastCoordinatorStatus)}")
    val redactedSubDiag = LogSanitizer.redactUrls(state.lastSubtitleDiagnostic).replace(Regex("\"[^\"]*\""), "\"[hidden-text]\"")
    appendLine("Last Subtitle Load: $redactedSubDiag")
    appendLine("Videos (${state.videos.size}):")
    state.videos.forEach { v ->
        appendLine("  - [${v.streamType}/${v.evidence}/${v.source}] score=${v.score} playing=${v.isPlaying} audio=${v.companionAudioUrl != null} hdrs=${v.headers.keys} url=${LogSanitizer.redactUrl(v.url)}")
    }
    appendLine("Subtitles (${state.subtitles.size}):")
    state.subtitles.forEach { s ->
        val safeLabel = if (s.source == "local-file" || s.label.contains('.')) "[hidden-label]" else LogSanitizer.redactUrls(s.label)
        appendLine("  - [${s.format}/${s.source}] lang=${s.lang} label=$safeLabel sel=${s.isSelected} inline=${s.inlineContent?.length ?: 0}B url=${LogSanitizer.redactUrl(s.url)}")
    }
    if (!lastCrash.isNullOrBlank()) {
        appendLine("=== Last Crash ===")
        appendLine(LogSanitizer.redactUrls(lastCrash))
    }
    if (com.substream.browser.model.AiTrace.lastLlmLabReport.isNotBlank() ||
        com.substream.browser.model.AiTrace.lastWhisperLabReport.isNotBlank() ||
        com.substream.browser.model.AiTrace.lastOcrLabReport.isNotBlank()
    ) {
        appendLine("=== AI Debug Lab ===")
        if (com.substream.browser.model.AiTrace.lastLlmLabReport.isNotBlank()) {
            appendLine(LogSanitizer.redactUrls(com.substream.browser.model.AiTrace.lastLlmLabReport))
        }
        if (com.substream.browser.model.AiTrace.lastWhisperLabReport.isNotBlank()) {
            appendLine(LogSanitizer.redactUrls(com.substream.browser.model.AiTrace.lastWhisperLabReport))
        }
        if (com.substream.browser.model.AiTrace.lastOcrLabReport.isNotBlank()) {
            appendLine(LogSanitizer.redactUrls(com.substream.browser.model.AiTrace.lastOcrLabReport))
        }
    }
    val ringErrors = com.substream.browser.model.AiTrace.getRecentErrors()
    if (ringErrors.isNotEmpty()) {
        appendLine("Recent Errors (${ringErrors.size}):")
        ringErrors.takeLast(30).forEach { appendLine("  ${LogSanitizer.redactUrls(it)}") }
    }
    appendLine("Logs:")
    state.debugLogs.take(100).forEach { line ->
        val safe = LogSanitizer.redactUrls(line)
            .replace(Regex("""MANUAL_VIDEO: Loaded .+ \((\w+)\)"""), "MANUAL_VIDEO: Loaded [hidden-video] ($1)")
            .replace(Regex("""LOCAL_SUB: Loaded .+? \(([^)]+)\)"""), "LOCAL_SUB: Loaded [hidden-sub] ($1)")
            .replace(Regex("""EXT\[TORRENT_DETECTED\]: (\[[^\]]+\]) .+"""), "EXT[TORRENT_DETECTED]: $1 [hidden-title]")
            .replace(Regex("\"[^\"]*\""), "\"[hidden-text]\"")
        appendLine("  $safe")
    }
    if (!selfLogcat.isNullOrBlank()) {
        appendLine("=== App Logcat (self-PID, Links Redacted) ===")
        appendLine(LogSanitizer.redactUrls(selfLogcat))
    }
}
