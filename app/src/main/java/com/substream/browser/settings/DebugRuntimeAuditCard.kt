package com.substream.browser.settings

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.substream.browser.ai.OcrTuningConfig
import com.substream.browser.data.RuntimeHealthTracker
import com.substream.browser.model.AiTrace
import com.substream.browser.model.SubtitleCue
import com.substream.browser.subtitle.BitmapSubtitleOcr
import com.substream.browser.subtitle.SubtitleCleaner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Phone-only Runtime Self-Audit card inside Settings -> Debug Diagnostics.
 * Tracks baseline -> current (Δ) & peak for Java/Native heap, FDs, threads, and thermal status,
 * plus a one-tap adversarial fuzz test for subtitle/OCR parsers.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DebugRuntimeAuditCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var delta by remember { mutableStateOf<com.substream.browser.data.HealthDelta?>(null) }
    var fuzzResult by remember { mutableStateOf<String?>(null) }
    var fuzzBusy by remember { mutableStateOf(false) }
    var soakBusy by remember { mutableStateOf(false) }
    var soakResult by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(context) {
        delta = withContext(Dispatchers.IO) { RuntimeHealthTracker.currentDelta(context) }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "Runtime Health & Leak Audit (Phone-Only)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "Tap Mark Baseline, browse / play videos / run AI for 10–20 min, then Refresh to spot native heap, FD, or thread leaks.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { scope.launch { delta = withContext(Dispatchers.IO) { RuntimeHealthTracker.markBaseline(context) } } }) {
                    Text("Mark Baseline")
                }
                OutlinedButton(onClick = { scope.launch { delta = withContext(Dispatchers.IO) { RuntimeHealthTracker.currentDelta(context) } } }) {
                    Text("Refresh")
                }
                OutlinedButton(
                    enabled = !fuzzBusy,
                    onClick = {
                        fuzzBusy = true
                        scope.launch {
                            fuzzResult = withContext(Dispatchers.Default) { runAdversarialParserFuzz() }
                            AiTrace.log("FUZZ_AUDIT", fuzzResult?.lineSequence()?.firstOrNull().orEmpty())
                            fuzzBusy = false
                        }
                    },
                ) {
                    Text(if (fuzzBusy) "Fuzzing..." else "Run Fuzz Test")
                }
                OutlinedButton(
                    enabled = !soakBusy,
                    onClick = {
                        soakBusy = true
                        scope.launch {
                            val report = withContext(Dispatchers.IO) { runThreeCycleLlmLeakSoak(context) }
                            soakResult = report
                            AiTrace.lastLlmLabReport = report
                            AiTrace.log("LLM_SOAK", report.lineSequence().firstOrNull().orEmpty())
                            soakBusy = false
                        }
                    },
                ) {
                    Text(if (soakBusy) "Soaking..." else "3-Cycle Leak Soak")
                }
            }
            delta?.let { d ->
                val title = if (d.hasLeakWarning()) "DELTA (CHECK LEAK)" else "DELTA (STABLE)"
                DebugTraceBlock(title, d.formatCompact(), isError = d.hasLeakWarning())
            }
            fuzzResult?.let { summary ->
                DebugTraceBlock("ADVERSARIAL FUZZ RESULT", summary, isError = summary.contains("FAIL"))
            }
            soakResult?.let { summary ->
                DebugTraceBlock("3-CYCLE LLM LEAK SOAK", summary, isError = summary.contains("FAIL"))
            }
        }
    }
}

private suspend fun runThreeCycleLlmLeakSoak(context: android.content.Context): String {
    val app = context.applicationContext as? com.substream.browser.SubStreamApp
        ?: return "FAIL: SubStreamApp unavailable"
    val container = app.container
    val modelFile = container.aiModelManager.getActiveLlmModelFile()
        ?: return "SKIP: no local LLM model downloaded"
    val holder = container.llmEngineHolder
    val before = RuntimeHealthTracker.capture(context)
    val lines = mutableListOf<String>()
    repeat(3) { idx ->
        runCatching {
            val res = holder.withLease("SOAK_${idx + 1}", com.substream.browser.subtitle.LlmEngineKey.forModel(modelFile, useGpu = true, maxNumTokens = 2048, enableAudioCpu = true)) { lease ->
                lease.runTurn(
                    com.google.ai.edge.litertlm.ConversationConfig(),
                    com.google.ai.edge.litertlm.Contents.of(com.google.ai.edge.litertlm.Content.Text("Say OK")),
                    maxOutputToken = 8,
                )
            }
            holder.evictNow("soak_cycle_${idx + 1}")
            val snap = RuntimeHealthTracker.capture(context)
            lines += "cycle=${idx + 1} len=${res.length} fd=${snap.fdCount} natMB=${snap.nativeHeapMb}"
        }.onFailure { err ->
            if (err is kotlinx.coroutines.CancellationException) throw err
            lines += "cycle=${idx + 1} ERR=${err.javaClass.simpleName}: ${err.message?.take(60)}"
        }
    }
    val after = RuntimeHealthTracker.capture(context)
    val dFd = after.fdCount - before.fdCount
    val dNat = after.nativeHeapMb - before.nativeHeapMb
    val pass = dFd <= 10 && dNat <= 20 && lines.none { "ERR=" in it }
    val header = "${if (pass) "PASS" else "FAIL"}: Δfd=$dFd Δnat=${dNat}MB (before fd=${before.fdCount} nat=${before.nativeHeapMb}MB -> after fd=${after.fdCount} nat=${after.nativeHeapMb}MB)"
    return (listOf(header) + lines).joinToString("\n")
}

private suspend fun runAdversarialParserFuzz(): String {
    var passed = 0
    var failed = 0
    val cases = mutableListOf<String>()

    suspend fun check(name: String, block: suspend () -> Unit) {
        runCatching { block() }
            .onSuccess { passed++; cases.add("PASS  $name") }
            .onFailure {
                if (it is kotlinx.coroutines.CancellationException) throw it
                failed++; cases.add("FAIL  $name: ${it.javaClass.simpleName}: ${it.message?.take(60)}")
            }
    }

    check("SubtitleCleaner empty/null/huge") {
        val huge = "A".repeat(20_000) + "\n\n\uFFFD\u0000!!!"
        val cues = listOf(
            SubtitleCue(0, 0L, 1000L, "", null),
            SubtitleCue(1, 1000L, 2000L, huge, null),
            SubtitleCue(2, 2000L, 2100L, "|||", null),
        )
        SubtitleCleaner.cleanCues(cues, removeAds = true)
    }
    check("BitmapSubtitleOcr.cleanOcrText adversarial") {
        val cfg = OcrTuningConfig(minLineChars = 2, minAlphaNumRatio = 0.5f, stripNoiseSymbols = true, maxLines = 3)
        BitmapSubtitleOcr.cleanOcrText("", cfg)
        BitmapSubtitleOcr.cleanOcrText("| ~ ¦\n\uD83D\uDE00\n" + "X".repeat(10_000), cfg)
    }
    check("BitmapSubtitleOcr 1x1 tiny bitmap") {
        val tiny = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val ocr = BitmapSubtitleOcr()
        try {
            ocr.recognize(tiny)
        } finally {
            ocr.close()
            if (!tiny.isRecycled) tiny.recycle()
        }
    }
    val header = if (failed == 0) "OK ($passed/${passed + failed} passed)" else "FAIL ($failed failed, $passed passed)"
    return (listOf(header) + cases).joinToString("\n")
}
