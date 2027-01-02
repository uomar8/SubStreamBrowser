package com.substream.browser.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.substream.browser.ai.AiModelKind
import com.substream.browser.ai.AiModelManager
import com.substream.browser.ai.AiStrengthPreset
import com.substream.browser.ai.LlmBackendPref
import kotlin.math.roundToInt

/**
 * AI-NOTE: Modular UI for Auto/Manual AI model selection (GPU/CPU/RAM profiler),
 * AI Strength Presets (Fast / Balanced / Quality Think / Max Cinema), and fine-grained
 * LLM + Whisper parameter sliders. Kept separate so AiModelsSettingsPage stays small.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiTuningSection(aiModelManager: AiModelManager) {
    val context = LocalContext.current
    val cfg by aiModelManager.tuning.config.collectAsStateWithLifecycle()
    val modelStates by aiModelManager.states.collectAsStateWithLifecycle()
    val selectedLlmId by aiModelManager.selectedLlmId.collectAsStateWithLifecycle()
    val selectedWhisperId by aiModelManager.selectedWhisperId.collectAsStateWithLifecycle()
    val profile = remember(aiModelManager) { aiModelManager.deviceProfile }
    var showAdvanced by remember { mutableStateOf(false) }

    val downloadedLlms = remember(modelStates) { modelStates.filter { it.isDownloaded && it.spec.kind == AiModelKind.LLM } }
    val downloadedWhispers = remember(modelStates) { modelStates.filter { it.isDownloaded && it.spec.kind == AiModelKind.WHISPER } }

    // 1. Hardware Profiler + Auto/Manual Model Selector Card
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Device AI Profile & Model Selection", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(profile.summaryText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text("Auto-Select Models (GPU/CPU/RAM)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        if (cfg.autoSelectModels) "Auto picks best downloaded model for your hardware" else "Manual: pick your exact downloaded models below",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = cfg.autoSelectModels,
                    onCheckedChange = { on -> aiModelManager.tuning.update { it.copy(autoSelectModels = on) } },
                )
            }
            if (downloadedLlms.isNotEmpty()) {
                Text("Active Local LLM", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    downloadedLlms.forEach { st ->
                        val active = remember(cfg.autoSelectModels, selectedLlmId, modelStates) { aiModelManager.isActiveSelection(st.spec) }
                        FilterChip(
                            selected = active,
                            onClick = {
                                aiModelManager.selectModel(st.spec)
                                Toast.makeText(context, "LLM: ${st.spec.name}", Toast.LENGTH_SHORT).show()
                            },
                            label = { Text(st.spec.name.substringBefore(" (")) },
                        )
                    }
                }
            }
            if (downloadedWhispers.isNotEmpty()) {
                Text("Active Whisper ASR", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    downloadedWhispers.forEach { st ->
                        val active = remember(cfg.autoSelectModels, selectedWhisperId, modelStates) { aiModelManager.isActiveSelection(st.spec) }
                        FilterChip(
                            selected = active,
                            onClick = {
                                aiModelManager.selectModel(st.spec)
                                Toast.makeText(context, "Whisper: ${st.spec.name}", Toast.LENGTH_SHORT).show()
                            },
                            label = { Text(st.spec.name.substringBefore(" (")) },
                        )
                    }
                }
            }
        }
    }

    // 2. AI Strength Presets + Expandable Parameters Card
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("AI Strength & Buffering Tuning", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    val presetSubtitle = if (cfg.preset == AiStrengthPreset.AUTO) {
                        "Auto · ${profile.tier.label} → ${profile.recommendedPreset.label} (${profile.recommendedThreads} threads)"
                    } else cfg.preset.subtitle
                    Text(presetSubtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { showAdvanced = !showAdvanced }) {
                    Text(if (showAdvanced) "Hide Params" else "All Params")
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AiStrengthPreset.entries.forEach { p ->
                    FilterChip(
                        selected = cfg.preset == p,
                        onClick = { aiModelManager.tuning.applyPreset(p) },
                        label = { Text(p.label) },
                    )
                }
            }
            Text(
                "Hardware-Aware Profile (${profile.tier.label})",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val activePerf = when (cfg.preset) {
                AiStrengthPreset.FAST -> com.substream.browser.ai.AiPerformanceProfile.FAST
                AiStrengthPreset.MAX_QUALITY, AiStrengthPreset.QUALITY -> com.substream.browser.ai.AiPerformanceProfile.MAX_QUALITY
                else -> com.substream.browser.ai.AiPerformanceProfile.BALANCED
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                com.substream.browser.ai.AiPerformanceProfile.entries.forEach { perf ->
                    FilterChip(
                        selected = activePerf == perf,
                        onClick = {
                            aiModelManager.tuning.applyPerformanceProfile(perf)
                            val resolved = com.substream.browser.ai.DeviceAiProfiler.resolveTuning(profile, perf)
                            (context.applicationContext as com.substream.browser.SubStreamApp).container.ocrTuningPrefs.applyPerformanceProfile(resolved)
                        },
                        label = { Text(perf.label) },
                    )
                }
            }

            if (showAdvanced) {
                HorizontalDivider()
                Text("Local LLM Parameters", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Deep Thinking Mode (Qwen 3)", style = MaterialTheme.typography.bodyMedium)
                        Text("Takes longer to think before translating for higher quality", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = cfg.enableThinking, onCheckedChange = { on -> aiModelManager.tuning.update { it.copy(enableThinking = on) } })
                }
                if (cfg.enableThinking) {
                    TuningSlider("Thinking Budget", "${cfg.thinkingBudgetTokens} tokens", cfg.thinkingBudgetTokens.toFloat(), 64f..1024f) { v ->
                        aiModelManager.tuning.update { it.copy(thinkingBudgetTokens = (v.roundToInt() / 32) * 32) }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("MTP GPU Acceleration (2× Decode)", style = MaterialTheme.typography.bodyMedium)
                        Text("Multi-Token Prediction speculative decoding on mobile GPUs", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = cfg.enableMtpSpeculative, onCheckedChange = { on -> aiModelManager.tuning.update { it.copy(enableMtpSpeculative = on) } })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("GPU Ready Mode (Pre-Warm LLM)", style = MaterialTheme.typography.bodyMedium)
                        Text("Loads active LLM into GPU on startup for instant translation", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = cfg.gpuPrewarmReady, onCheckedChange = { on -> aiModelManager.tuning.update { it.copy(gpuPrewarmReady = on) } })
                }
                Text("LLM Compute Backend", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LlmBackendPref.entries.forEach { b ->
                        FilterChip(
                            selected = cfg.llmBackend == b,
                            onClick = { aiModelManager.tuning.update { it.copy(llmBackend = b) } },
                            label = { Text(b.label) },
                        )
                    }
                }
                TuningSlider("Temperature (lower = more faithful)", String.format(java.util.Locale.US, "%.2f", cfg.llmTemperature), cfg.llmTemperature, 0f..1.2f) { v ->
                    aiModelManager.tuning.update { it.copy(llmTemperature = (v * 20f).roundToInt() / 20f) }
                }
                TuningSlider("Top-K Sampling", "${cfg.llmTopK}", cfg.llmTopK.toFloat(), 1f..100f) { v ->
                    aiModelManager.tuning.update { it.copy(llmTopK = v.roundToInt()) }
                }
                TuningSlider("Top-P (Nucleus)", String.format(java.util.Locale.US, "%.2f", cfg.llmTopP), cfg.llmTopP, 0.5f..1.0f) { v ->
                    aiModelManager.tuning.update { it.copy(llmTopP = (v * 20f).roundToInt() / 20f) }
                }
                TuningSlider("Max Context Tokens", "${cfg.llmMaxTokens}", cfg.llmMaxTokens.toFloat(), 1024f..4096f) { v ->
                    aiModelManager.tuning.update { it.copy(llmMaxTokens = (v.roundToInt() / 256) * 256) }
                }
                TuningSlider("Subtitle Lines per Batch", "${cfg.llmWindowSize} cues", cfg.llmWindowSize.toFloat(), 2f..10f) { v ->
                    aiModelManager.tuning.update { it.copy(llmWindowSize = v.roundToInt()) }
                }
                TuningSlider("Prior Dialogue Context", "${cfg.llmContextLines} lines", cfg.llmContextLines.toFloat(), 0f..5f) { v ->
                    aiModelManager.tuning.update { it.copy(llmContextLines = v.roundToInt()) }
                }

                HorizontalDivider()
                Text("Whisper ASR & Buffering Parameters", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                TuningSlider("Whisper CPU Threads", "${cfg.whisperThreads} threads", cfg.whisperThreads.toFloat(), 2f..8f) { v ->
                    aiModelManager.tuning.update { it.copy(whisperThreads = v.roundToInt()) }
                }
                TuningSlider("Audio Chunk Size", "${cfg.whisperWindowSec}s", cfg.whisperWindowSec.toFloat(), 5f..25f) { v ->
                    aiModelManager.tuning.update { it.copy(whisperWindowSec = v.roundToInt()) }
                }
                TuningSlider("Pre-Buffer Before Play", "${cfg.whisperPreBufferSec}s", cfg.whisperPreBufferSec.toFloat(), 5f..120f) { v ->
                    aiModelManager.tuning.update { it.copy(whisperPreBufferSec = v.roundToInt()) }
                }
                TuningSlider("Max Buffer Ahead", "${cfg.whisperMaxLeadSec}s", cfg.whisperMaxLeadSec.toFloat(), 30f..600f) { v ->
                    aiModelManager.tuning.update { it.copy(whisperMaxLeadSec = (v.roundToInt() / 10) * 10) }
                }
                TuningSlider("Silence Skip Threshold", "RMS ${cfg.whisperSilenceRms}", cfg.whisperSilenceRms.toFloat(), 20f..200f) { v ->
                    aiModelManager.tuning.update { it.copy(whisperSilenceRms = (v.roundToInt() / 10) * 10) }
                }

                OutlinedButton(
                    onClick = {
                        aiModelManager.tuning.resetToAuto(profile)
                        Toast.makeText(context, "Reset AI tuning to Auto (${profile.recommendedPreset.label})", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Reset to Device Auto Defaults") }
            }
        }
    }
}

@Composable
private fun TuningSlider(
    title: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            Text(valueLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
    }
}
