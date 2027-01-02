package com.substream.browser.settings

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.substream.browser.SubStreamApp
import com.substream.browser.model.AiTrace
import com.substream.browser.model.TargetLanguage
import com.substream.browser.subtitle.LocalLlmTranslator
import com.substream.browser.subtitle.WhisperSubtitleEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private val DIFFICULT_CONTEXT = listOf(
    "Dr. Tanaka warned her not to open the encrypted drive.",
    "We only have four minutes before the blackout.",
)

private val DIFFICULT_LINES = """
Look, I'm not saying you're wrong, I'm just saying my grandma codes faster than that.
Wait—did Dr. Tanaka give her the drive, or did he leave it in Sector 7?
Break a leg out there, kid. Don't let the big shots rattle you.
Three hundred and forty-two miles in a beat-up van with zero AC? Pass.
She told him that she wouldn't go unless he promised to stay quiet.
Cut the chatter! Incoming bogeys at 12 o'clock—brace for impact!
""".trim()

/**
 * AI-NOTE: Full AI & Sound-to-Subtitle Debug Lab inside Settings -> Debug & Diagnostics.
 * Exposes exact parameters, verbatim prompt sent, raw model output, and parsed/cleaned results
 * for both Local LLM Translation and Whisper.cpp Speech-to-Subtitle.
 */
@Composable
internal fun DebugAiLabCard(targetLangCode: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val container = remember(context) { (context.applicationContext as SubStreamApp).container }
    val llm = container.localLlmTranslator
    val whisper = container.whisperEngine

    var activeTab by rememberSaveable { mutableIntStateOf(0) } // 0 = LLM Translate Lab, 1 = Sound-to-Sub Lab
    var contextInput by rememberSaveable { mutableStateOf(DIFFICULT_CONTEXT.joinToString("\n")) }
    var llmInput by rememberSaveable { mutableStateOf(DIFFICULT_LINES) }
    var llmBusy by remember { mutableStateOf(false) }
    var llmResult by remember { mutableStateOf<LocalLlmTranslator.LlmTestResult?>(null) }

    var whisperBusy by remember { mutableStateOf(false) }
    var whisperResult by remember { mutableStateOf<WhisperSubtitleEngine.WhisperTestResult?>(null) }

    val micPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            whisperBusy = true
            scope.launch {
                val prev = AiTrace.debugEnabled
                AiTrace.debugEnabled = true
                val pcm = withContext(Dispatchers.IO) { record5sMic16kMono() }
                whisperResult = if (pcm.isEmpty()) {
                    WhisperSubtitleEngine.WhisperTestResult("Mic 5s", "—", "", 0, 0, 0.0, 0, 0, "", emptyList(), emptyList(), "AudioRecord failed to capture audio.")
                } else {
                    whisper.runDiagnosticAudioTest(pcm, "Live Mic (5s, 16kHz)")
                }
                AiTrace.debugEnabled = prev
                whisperBusy = false
            }
        }
    }

    val langName = TargetLanguage.supported.firstOrNull { it.code == targetLangCode }?.displayName ?: targetLangCode
    var llmAvailable by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        llmAvailable = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { llm.isModelAvailable() }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("AI Debug Lab (Input / Prompt / Params / Raw Output)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(selected = activeTab == 0, onClick = { activeTab = 0 }, label = { Text("LLM Translate Lab") })
                FilterChip(selected = activeTab == 1, onClick = { activeTab = 1 }, label = { Text("Sound-to-Sub Lab") })
                FilterChip(selected = activeTab == 2, onClick = { activeTab = 2 }, label = { Text("OCR Lab") })
            }

            if (activeTab == 2) {
                DebugOcrLabTab(container = container)
            } else if (activeTab == 0) {
                OutlinedTextField(
                    value = contextInput,
                    onValueChange = { contextInput = it },
                    label = { Text("Prior Context Lines (for pronoun/gender continuity)") },
                    minLines = 2,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = llmInput,
                    onValueChange = { llmInput = it },
                    label = { Text("Difficult Test Lines (→ $langName)") },
                    minLines = 4,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        enabled = !llmBusy && llmAvailable,
                        onClick = {
                            llmBusy = true
                            scope.launch {
                                val prev = AiTrace.debugEnabled
                                AiTrace.debugEnabled = true
                                val res = llm.runDiagnosticTest(llmInput.lines(), targetLangCode, contextInput.lines())
                                llmResult = res
                                AiTrace.lastLlmLabReport = buildString {
                                    appendLine("[LLM Translate Lab] ${res.backend} · ${res.modelName} · ${res.elapsedMs}ms · aligned ${res.alignedCount}/${res.totalCount}")
                                    appendLine("Params: ${res.paramsSummary}")
                                    res.error?.let { appendLine("Error: $it") }
                                    if (res.promptSent.isNotBlank()) {
                                        appendLine("Prompt Sent:")
                                        appendLine(res.promptSent.trimEnd())
                                    }
                                    if (res.rawOutput.isNotBlank()) {
                                        appendLine("Raw Output:")
                                        appendLine(res.rawOutput.trimEnd())
                                    }
                                    if (res.outputs.isNotEmpty()) {
                                        appendLine("Parsed Output:")
                                        res.outputs.forEachIndexed { i, s -> appendLine("  [${i + 1}] $s") }
                                    }
                                }.trimEnd()
                                AiTrace.recordEvent("LM", "LLM_LAB", durMs = res.elapsedMs, kv = "aligned=${res.alignedCount}/${res.totalCount},err=${res.error != null}")
                                AiTrace.debugEnabled = prev
                                llmBusy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        if (llmBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text("  Testing LLM...", modifier = Modifier.padding(start = 4.dp))
                        } else {
                            Text("Run Difficult LLM Test")
                        }
                    }
                    OutlinedButton(onClick = {
                        contextInput = DIFFICULT_CONTEXT.joinToString("\n")
                        llmInput = DIFFICULT_LINES
                    }) { Text("Reset Suite") }
                }

                llmResult?.let { res ->
                    DebugTraceBlock("STATUS & PARAMS", "${res.backend} · ${res.modelName} · ${res.elapsedMs}ms · aligned ${res.alignedCount}/${res.totalCount}\n${res.paramsSummary}", isError = res.error != null)
                    res.error?.let { DebugTraceBlock("ERROR", it, isError = true) }
                    if (res.promptSent.isNotBlank()) DebugTraceBlock("EXACT PROMPT SENT", res.promptSent)
                    if (res.rawOutput.isNotBlank()) DebugTraceBlock("RAW MODEL OUTPUT", res.rawOutput)
                    if (res.outputs.isNotEmpty()) {
                        DebugTraceBlock(
                            "PARSED OUTPUT (${res.alignedCount}/${res.totalCount})",
                            res.outputs.mapIndexed { i, s -> "[${i + 1}] $s" }.joinToString("\n"),
                        )
                    }
                }
            } else {
                Text(
                    "Tests the full Whisper.cpp pipeline (Audio Input → RMS Gate → Model/Threads → Raw Segments → Hallucination Filter).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !whisperBusy && whisper.isModelAvailable(),
                        onClick = {
                            whisperBusy = true
                            scope.launch {
                                val prev = AiTrace.debugEnabled
                                AiTrace.debugEnabled = true
                                val pcm = withContext(Dispatchers.IO) { whisper.loadAssetWav16kMono("whisper_test_sample.wav") }
                                val res = whisper.runDiagnosticAudioTest(
                                    pcm16kMono = pcm,
                                    sourceLabel = "Bundled Default Speech (11s, 16kHz)",
                                    expectedTranscript = "And so my fellow Americans: ask not what your country can do for you — ask what you can do for your country.",
                                )
                                whisperResult = res
                                AiTrace.lastWhisperLabReport = formatWhisperLabReport(res)
                                val rtf = if (res.durationMs > 0) res.processingMs.toFloat() / res.durationMs else 0f
                                val wKv = "audioMs=${res.durationMs},rtf=${String.format(Locale.US, "%.2f", rtf)},cues=${res.cleanedCues.size}"
                                AiTrace.log("WHISPER_LAB", wKv, durMs = res.processingMs)
                                if (AiTrace.snapshot.value.whisperState != com.substream.browser.model.AiRunState.ACTIVE &&
                                    !container.playerCoordinator.uiState.value.asrEnabled
                                ) {
                                    whisper.release()
                                }
                                AiTrace.debugEnabled = prev
                                whisperBusy = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        if (whisperBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text("  Running...", modifier = Modifier.padding(start = 4.dp))
                        } else {
                            Text("Default Speech (11s)")
                        }
                    }
                    OutlinedButton(
                        enabled = !whisperBusy && whisper.isModelAvailable(),
                        onClick = {
                            val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                            if (granted) {
                                whisperBusy = true
                                scope.launch {
                                    val prev = AiTrace.debugEnabled
                                    AiTrace.debugEnabled = true
                                    val pcm = withContext(Dispatchers.IO) { record5sMic16kMono() }
                                    val res = if (pcm.isEmpty()) {
                                        WhisperSubtitleEngine.WhisperTestResult("Mic 5s", "—", "", 0, 0, 0.0, 0, 0, "", emptyList(), emptyList(), "AudioRecord failed.")
                                    } else {
                                        whisper.runDiagnosticAudioTest(pcm, "Live Mic Speech (5s, 16kHz)")
                                    }
                                    whisperResult = res
                                    AiTrace.lastWhisperLabReport = formatWhisperLabReport(res)
                                    if (AiTrace.snapshot.value.whisperState != com.substream.browser.model.AiRunState.ACTIVE &&
                                        !container.playerCoordinator.uiState.value.asrEnabled
                                    ) {
                                        whisper.release()
                                    }
                                    AiTrace.debugEnabled = prev
                                    whisperBusy = false
                                }
                            } else {
                                micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                    ) { Text("Mic (5s)") }
                }

                whisperResult?.let { r ->
                    val rtf = if (r.durationMs > 0) r.processingMs.toFloat() / r.durationMs else 0f
                    DebugTraceBlock(
                        "INPUT & PARAMS",
                        "Source: ${r.sourceLabel} · Samples: ${r.sampleCount} (${r.durationMs}ms)\n" +
                            "RMS: ${String.format(Locale.US, "%.1f", r.measuredRms)} (threshold ${r.silenceThreshold}, pass=${r.measuredRms >= r.silenceThreshold})\n" +
                            "RTF: ${String.format(Locale.US, "%.2fx", rtf)} (${r.processingMs}ms)\n${r.paramsSummary}",
                        isError = r.error != null,
                    )
                    r.error?.let { DebugTraceBlock("ERROR", it, isError = true) }
                    if (r.expectedTranscript.isNotBlank()) {
                        DebugTraceBlock("EXPECTED ANSWER (GROUND TRUTH)", r.expectedTranscript)
                    }
                    DebugTraceBlock("RAW WHISPER OUTPUT", "text: ${r.rawText.ifBlank { "(empty)" }}\n" + r.rawSegments.joinToString("\n").ifBlank { "(no segments)" })
                    DebugTraceBlock("CLEANED SUBTITLE OUTPUT (${r.cleanedCues.size})", r.cleanedCues.joinToString("\n").ifBlank { "(filtered / empty)" })
                }
            }
        }
    }
}

@Composable
internal fun DebugTraceBlock(title: String, body: String, isError: Boolean = false) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isError) Color(0xFF2D1215) else Color(0xFF0B0D13), RoundedCornerShape(8.dp))
            .padding(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = if (isError) Color(0xFFFCA5A5) else Color(0xFF38BDF8))
            Text(body, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = if (isError) Color(0xFFFECACA) else Color(0xFFCBD5E1))
        }
    }
}

@SuppressLint("MissingPermission")
private fun record5sMic16kMono(): ShortArray {
    val sr = 16_000
    val totalSamples = sr * 5
    val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        .coerceAtLeast(4096)
    val recorder = runCatching {
        AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
    }.getOrNull() ?: return ShortArray(0)
    if (recorder.state != AudioRecord.STATE_INITIALIZED) {
        recorder.release()
        return ShortArray(0)
    }
    val out = ShortArray(totalSamples)
    return try {
        recorder.startRecording()
        var offset = 0
        while (offset < totalSamples) {
            val read = recorder.read(out, offset, (totalSamples - offset).coerceAtMost(2048))
            if (read <= 0) break
            offset += read
        }
        if (offset == totalSamples) out else out.copyOf(offset)
    } finally {
        runCatching { recorder.stop() }
        runCatching { recorder.release() }
    }
}

private fun formatWhisperLabReport(r: WhisperSubtitleEngine.WhisperTestResult): String = buildString {
    val rtf = if (r.durationMs > 0) r.processingMs.toFloat() / r.durationMs else 0f
    appendLine("[Sound-to-Sub Lab] ${r.sourceLabel} · ${r.modelName} · ${r.processingMs}ms (RTF=${String.format(Locale.US, "%.2fx", rtf)})")
    appendLine("Input: samples=${r.sampleCount} (${r.durationMs}ms) · rms=${String.format(Locale.US, "%.1f", r.measuredRms)} (threshold=${r.silenceThreshold})")
    appendLine("Params: ${r.paramsSummary}")
    r.error?.let { appendLine("Error: $it") }
    if (r.expectedTranscript.isNotBlank()) appendLine("Expected: ${r.expectedTranscript}")
    appendLine("Raw Text: ${r.rawText.ifBlank { "(empty)" }}")
    if (r.rawSegments.isNotEmpty()) {
        appendLine("Raw Segments:")
        r.rawSegments.forEach { appendLine("  $it") }
    }
    appendLine("Cleaned Cues (${r.cleanedCues.size}):")
    r.cleanedCues.forEach { appendLine("  $it") }
}.trimEnd()
