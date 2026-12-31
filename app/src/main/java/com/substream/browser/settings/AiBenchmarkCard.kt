package com.substream.browser.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.substream.browser.ai.AiModelManager
import com.substream.browser.ai.AiTuningConfig
import com.substream.browser.model.AiTrace
import com.substream.browser.model.TargetLanguage
import com.substream.browser.subtitle.KeylessGoogleTranslator
import com.substream.browser.subtitle.LocalLlmTranslator
import kotlinx.coroutines.launch

/**
 * AI-NOTE: Modular Settings card for (1) Live AI Hardware/State/Speed inspector,
 * (2) Custom System Prompt editor with quick style presets, and
 * (3) 1-tap Live AI Benchmark Test without needing to open a video.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AiBenchmarkAndPromptCard(
    selectedLang: TargetLanguage,
    translator: KeylessGoogleTranslator,
    aiModelManager: AiModelManager,
) {
    val scope = rememberCoroutineScope()
    val cfg by aiModelManager.tuning.config.collectAsStateWithLifecycle()
    val aiSnap by AiTrace.snapshot.collectAsStateWithLifecycle()

    var sampleInput by rememberSaveable {
        mutableStateOf(
            "Hello, Mr. Snail! How are you doing today?\nWe need to hurry before the storm hits.\nDon't worry, I've got your back.",
        )
    }
    var testing by remember { mutableStateOf(false) }
    var lastResult by remember { mutableStateOf<LocalLlmTranslator.LlmTestResult?>(null) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("System Prompt & Live AI Test", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

            // Live AI Engine Status summary (GPU/CPU, Active/On Hold, Speed)
            val llmStatusLine = "LLM: ${aiSnap.llmDeviceKind} · ${aiSnap.llmState.label} · ${aiSnap.llmSpeedLabel}" +
                if (aiSnap.llmAvgMs > 0L) " (${aiSnap.llmAvgMs}ms avg)" else ""
            val asrStatusLine = "Whisper: CPU ${if (aiSnap.whisperThreads > 0) "${aiSnap.whisperThreads}T" else ""} · ${aiSnap.whisperState.label} · ${aiSnap.whisperSpeedLabel}"
            Text(
                text = "$llmStatusLine\n$asrStatusLine",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium,
            )

            // 1. Custom System Prompt Editor
            HorizontalDivider()
            Text("Custom System Prompt (Local LLM)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Text(
                "Optional style instruction prepended before translation. Use {lang} for the target language (${selectedLang.displayName}).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AiTuningConfig.PROMPT_PRESETS.forEach { (label, promptText) ->
                    FilterChip(
                        selected = cfg.llmSystemPrompt.trim() == promptText.trim(),
                        onClick = { aiModelManager.tuning.update { it.copy(llmSystemPrompt = promptText) } },
                        label = { Text(label) },
                    )
                }
            }
            OutlinedTextField(
                value = cfg.llmSystemPrompt,
                onValueChange = { v -> aiModelManager.tuning.update { it.copy(llmSystemPrompt = v) } },
                label = { Text("System Prompt (leave blank for default)") },
                placeholder = { Text(AiTuningConfig.DEFAULT_SYSTEM_PROMPT) },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )

            // 2. Live AI Benchmark Test
            HorizontalDivider()
            Text("Test & Benchmark Active Local LLM", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(
                value = sampleInput,
                onValueChange = { sampleInput = it },
                label = { Text("Sample subtitle lines (1 per line → ${selectedLang.displayName})") },
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    enabled = !testing && translator.localLlm?.isModelAvailable() == true,
                    onClick = {
                        val llm = translator.localLlm ?: return@Button
                        testing = true
                        scope.launch {
                            lastResult = llm.runDiagnosticTest(sampleInput.lines(), selectedLang.code)
                            testing = false
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    if (testing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text("  Running on AI...", modifier = Modifier.padding(start = 4.dp))
                    } else {
                        Text("Run Live AI Test")
                    }
                }
                if (cfg.llmSystemPrompt.isNotBlank()) {
                    OutlinedButton(onClick = { aiModelManager.tuning.update { it.copy(llmSystemPrompt = "") } }) {
                        Text("Reset Prompt")
                    }
                }
            }

            if (translator.localLlm?.isModelAvailable() != true) {
                Text(
                    "Download a Local LLM model below first to run the benchmark test.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            lastResult?.let { res ->
                val speedRating = when {
                    res.error != null -> "ERROR"
                    res.elapsedMs <= 6_000L -> "FAST"
                    res.elapsedMs <= 12_000L -> "MEDIUM"
                    else -> "SLOW"
                }
                val perLineMs = if (res.totalCount > 0) res.elapsedMs / res.totalCount else 0L
                Text(
                    text = if (res.error != null) {
                        "Test failed (${res.elapsedMs}ms): ${res.error}"
                    } else {
                        "${res.backend} · $speedRating · ${res.elapsedMs}ms (~${perLineMs}ms/line) · Aligned ${res.alignedCount}/${res.totalCount} · ${res.modelName}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (res.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
                if (res.outputs.isNotEmpty()) {
                    res.outputs.forEachIndexed { idx, out ->
                        Text(
                            text = "[${idx + 1}] $out",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}
