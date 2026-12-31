package com.substream.browser.player

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.substream.browser.data.LogSanitizer
import com.substream.browser.data.TranslationEngineMode
import com.substream.browser.model.AiTrace
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.SubtitleTrack
import java.util.Locale

private enum class DebugHudMode(val label: String) {
    COMPACT("Compact"),
    FULL("Full"),
    LOGS("Live Logs"),
    ;

    fun next(): DebugHudMode = entries[(ordinal + 1) % entries.size]
}

/**
 * AI-NOTE: Interactive on-video Debug HUD overlay ("Stats for Nerds" + live AI / Whisper /
 * Pipeline / Subtitle / Live Log Console). Tap the mode pill to cycle Compact → Full → Live Logs,
 * or tap Copy to copy a redacted diagnostic snapshot straight to clipboard without leaving the video.
 */
@Composable
fun VideoDebugHud(
    stats: VideoDebugStats,
    bufferedAheadMs: Long,
    pipelineStatus: PipelineStatus,
    engineMode: TranslationEngineMode,
    selectedSubtitle: SubtitleTrack?,
    cues: List<SubtitleCue>,
    activeCue: SubtitleCue?,
    subOffsetMs: Long,
    currentPosMs: Long,
    debugLogs: List<String>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val ai by AiTrace.snapshot.collectAsStateWithLifecycle()
    var mode by rememberSaveable { mutableStateOf(DebugHudMode.FULL) }

    val aheadSec = (bufferedAheadMs / 1000L).coerceAtLeast(0L)
    val translatedCount = cues.count { !it.translatedText.isNullOrBlank() }
    val brStr = when {
        stats.bitrateKbps >= 1000 -> String.format(Locale.US, "%.1f Mbps", stats.bitrateKbps / 1000f)
        stats.bitrateKbps > 0 -> "${stats.bitrateKbps} kbps"
        else -> "—"
    }

    Column(
        modifier = modifier
            .widthIn(max = 340.dp)
            .background(Color(0xCC0B1020), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // Header bar: AI dot + Mode toggle + Copy snapshot + Close
        val liveLlmState by AiTrace.liveLlmState.collectAsStateWithLifecycle()
        val hudDotColor = when (liveLlmState) {
            com.substream.browser.model.AiRunState.ON_HOLD,
            com.substream.browser.model.AiRunState.ACTIVE -> Color(0xFF22C55E)
            com.substream.browser.model.AiRunState.LOADING -> Color(0xFFF59E0B)
            com.substream.browser.model.AiRunState.IDLE -> Color(0xFF94A3B8)
            com.substream.browser.model.AiRunState.ERROR -> Color(0xFFEF4444)
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(hudDotColor, androidx.compose.foundation.shape.CircleShape),
            )
            Text(
                text = "DEBUG · ${mode.label} ▾",
                color = Color(0xFF38BDF8),
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .background(Color(0x3338BDF8), RoundedCornerShape(4.dp))
                    .clickable { mode = mode.next() }
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            )
            Text(
                text = "Copy",
                color = Color(0xFFA7F3D0),
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .background(Color(0x3334D399), RoundedCornerShape(4.dp))
                    .clickable {
                        val report = buildLiveHudSnapshot(stats, aheadSec, pipelineStatus, engineMode, selectedSubtitle, cues.size, translatedCount, subOffsetMs, ai, debugLogs)
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("SubStream Live Debug", report))
                        Toast.makeText(context, "Live debug snapshot copied", Toast.LENGTH_SHORT).show()
                    }
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            )
            Text(
                text = "✕",
                color = Color(0xFFFCA5A5),
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .background(Color(0x33EF4444), RoundedCornerShape(4.dp))
                    .clickable(onClick = onDismiss)
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }

        // Line 1 (always shown): Video FPS / Rendered FPS / Drop / CPU / RAM
        val rFpsTag = if (stats.renderedFps > 0) " (${stats.renderedFps}r${if (stats.framesChanging) "✓" else "!"})" else ""
        HudLine(
            text = "${stats.resolution} @ ${stats.fps}$rFpsTag · Drop ${stats.droppedFrames}/${stats.renderedFrames} · CPU ${stats.cpuPercent}% · RAM ${stats.appRamMb}/${stats.availRamMb}MB",
            color = if (stats.droppedFrames > 10 || stats.availRamMb < 400) Color(0xFFFCA5A5) else Color(0xFF4ADE80),
            bold = true,
        )

        if (mode == DebugHudMode.COMPACT) {
            val llmShort = "${ai.llmDeviceKind}·${ai.llmState.label}·${ai.llmSpeedLabel}" + if (ai.llmLastMs > 0) " ${ai.llmLastMs}ms" else ""
            val asrShort = if (pipelineStatus.active) "CPU·${ai.whisperState.label}·${ai.whisperSpeedLabel} +${pipelineStatus.whisperAheadMs / 1000}s" else "off"
            HudLine("LLM: $llmShort · ASR: $asrShort · Sub: $translatedCount/${cues.size}", Color(0xFFBAE6FD))
            return@Column
        }

        // Video & Decoders
        HudLine(
            text = "Load ${stats.timeToFirstFrameMs}ms · Rebuf ${stats.rebufferCount} (${stats.totalRebufferMs}ms) · $brStr · Buf +${aheadSec}s",
            color = if (stats.rebufferCount > 2) Color(0xFFFCA5A5) else Color(0xFFCBD5E1),
        )
        HudLine("V: ${stats.videoCodec} · ${stats.videoDecoder}", Color(0xFF93C5FD))
        HudLine("Color: ${stats.colorInfo} · A: ${stats.audioCodec} · ${stats.audioDecoder}", Color(0xFFFDE047))

        // Pipeline Buffers
        val pipeColor = when {
            pipelineStatus.bottleneck.equals("Ready", ignoreCase = true) -> Color(0xFF86EFAC)
            pipelineStatus.bottleneck.contains("Video", ignoreCase = true) -> Color(0xFFFCA5A5)
            else -> Color(0xFFFCD34D)
        }
        val rtfStr = if (pipelineStatus.whisperRtf > 0f) String.format(Locale.US, "%.2fx", pipelineStatus.whisperRtf) else "—"
        HudLine(
            text = "Pipe: Vid +${aheadSec}s · ASR +${pipelineStatus.whisperAheadMs / 1000}s · Tr +${pipelineStatus.translatedAheadMs / 1000}s · RTF $rtfStr · ${pipelineStatus.bottleneck}",
            color = pipeColor,
        )

        // On-Device AI (GPU/CPU · ACTIVE/ON HOLD · FAST/MED/SLOW)
        val llmColor = when {
            ai.llmLastError.isNotEmpty() -> Color(0xFFFCA5A5)
            ai.llmState == com.substream.browser.model.AiRunState.ACTIVE -> Color(0xFF4ADE80)
            ai.llmState == com.substream.browser.model.AiRunState.ON_HOLD -> Color(0xFFC4B5FD)
            else -> Color(0xFFCBD5E1)
        }
        val llmMsStr = if (ai.llmAvgMs > 0L) "last ${ai.llmLastMs}ms / avg ${ai.llmAvgMs}ms" else "warm"
        HudLine(
            text = "LLM [${ai.llmDeviceKind}·${ai.llmState.label}·${ai.llmSpeedLabel}]: ${ai.llmModel} · ok ${ai.llmOkWindows}/${ai.llmOkWindows + ai.llmFallbackWindows} · $llmMsStr",
            color = llmColor,
        )
        if (ai.llmLastError.isNotEmpty()) {
            HudLine("LLM ERR: ${ai.llmLastError}", Color(0xFFF87171), maxLines = 2)
        }
        val asrColor = when {
            ai.whisperLastError.isNotEmpty() -> Color(0xFFFCA5A5)
            ai.whisperState == com.substream.browser.model.AiRunState.ACTIVE -> Color(0xFF4ADE80)
            ai.whisperState == com.substream.browser.model.AiRunState.ON_HOLD -> Color(0xFFA5F3FC)
            else -> Color(0xFFCBD5E1)
        }
        val asrThreadsStr = if (ai.whisperThreads > 0) "CPU ${ai.whisperThreads}T" else "CPU"
        HudLine(
            text = "ASR [$asrThreadsStr·${ai.whisperState.label}·${ai.whisperSpeedLabel}]: ${ai.whisperModel} · win=${ai.whisperWindows} · ${ai.whisperLastMs}ms/${ai.whisperLastDurMs / 1000}s",
            color = asrColor,
        )
        if (ai.whisperLastError.isNotEmpty()) {
            HudLine("ASR ERR: ${ai.whisperLastError}", Color(0xFFF87171), maxLines = 2)
        }

        // Active Subtitle & Sync Inspector
        val trackLabel = selectedSubtitle?.let { "${it.label} (${it.source})" } ?: "None"
        val offsetStr = String.format(Locale.US, "%+.1fs", subOffsetMs / 1000f)
        val cueStr = activeCue?.let {
            val trFlag = if (!it.translatedText.isNullOrBlank()) "TR" else "RAW"
            "#${it.index} [${it.startMs / 1000}..${it.endMs / 1000}s] $trFlag"
        } ?: "none @${currentPosMs / 1000}s"
        HudLine("Sub: $trackLabel · $translatedCount/${cues.size} tr · Off $offsetStr · Cue $cueStr", Color(0xFFE2E8F0))

        // Live Log Console (Logs mode)
        if (mode == DebugHudMode.LOGS) {
            HudLine("─── Live Logs (latest 8) ───", Color(0xFF94A3B8), bold = true)
            debugLogs.take(8).forEach { raw ->
                val safe = LogSanitizer.redactUrls(raw)
                val logColor = when {
                    safe.contains("ERR", true) || safe.contains("FAIL", true) -> Color(0xFFF87171)
                    safe.contains("paused", true) || safe.contains("fallback", true) -> Color(0xFFFBBF24)
                    safe.contains("ready", true) || safe.contains("ok ", true) -> Color(0xFF4ADE80)
                    else -> Color(0xFFCBD5E1)
                }
                Text(
                    text = safe,
                    color = logColor,
                    fontSize = 8.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun HudLine(text: String, color: Color, bold: Boolean = false, maxLines: Int = 1) {
    Text(
        text = text,
        color = color,
        fontSize = 9.sp,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
        fontFamily = FontFamily.Monospace,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

private fun buildLiveHudSnapshot(
    stats: VideoDebugStats,
    aheadSec: Long,
    pipe: PipelineStatus,
    engineMode: TranslationEngineMode,
    sub: SubtitleTrack?,
    totalCues: Int,
    translatedCues: Int,
    subOffsetMs: Long,
    ai: com.substream.browser.model.AiDebugSnapshot,
    logs: List<String>,
): String = buildString {
    appendLine("=== SubStream Live Video Debug Snapshot ===")
    appendLine("Video: ${stats.resolution} @ ${stats.fps} · Drop=${stats.droppedFrames}/${stats.renderedFrames} · Bitrate=${stats.bitrateKbps}kbps · Buf=+${aheadSec}s")
    appendLine("Decoders: V=${stats.videoCodec} (${stats.videoDecoder}) · Color=${stats.colorInfo} · A=${stats.audioCodec} (${stats.audioDecoder})")
    appendLine("Perf: CPU=${stats.cpuPercent}% · AppRAM=${stats.appRamMb}MB · FreeRAM=${stats.availRamMb}MB")
    appendLine("Pipeline: active=${pipe.active} · ASR=+${pipe.whisperAheadMs / 1000}s · Tr=+${pipe.translatedAheadMs / 1000}s · RTF=${String.format(Locale.US, "%.2fx", pipe.whisperRtf)} · Bottleneck=${pipe.bottleneck}")
    appendLine("LLM [$engineMode]: ${ai.llmBackend} · model=${ai.llmModel} · ok=${ai.llmOkWindows} fb=${ai.llmFallbackWindows} · lastMs=${ai.llmLastMs} · think=${ai.llmThinkOn} · err=${ai.llmLastError}")
    appendLine("Whisper: model=${ai.whisperModel} · wins=${ai.whisperWindows} · lastMs=${ai.whisperLastMs}/${ai.whisperLastDurMs} · err=${ai.whisperLastError}")
    appendLine("Subtitle: ${sub?.lang ?: "none"} (${sub?.format ?: "-"} · ${sub?.source ?: "-"}) · cues=$translatedCues/$totalCues · offset=${subOffsetMs}ms")
    appendLine("Logs (latest 60):")
    logs.take(60).forEach { appendLine("  ${LogSanitizer.redactUrls(it)}") }
}
