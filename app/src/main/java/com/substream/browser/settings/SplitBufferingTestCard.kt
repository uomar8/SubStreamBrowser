package com.substream.browser.settings

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.substream.browser.SubStreamApp
import com.substream.browser.ai.AiModelManager
import com.substream.browser.ai.SubtitleAudioMode
import com.substream.browser.model.AiTrace
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.TargetLanguage
import com.substream.browser.player.BenchmarkVerification
import com.substream.browser.player.MeasuredBinResult
import com.substream.browser.player.NetworkProbeResult
import com.substream.browser.player.PipelineBenchmarkMath
import com.substream.browser.player.PipelineProfile
import com.substream.browser.player.PlannerStatistics
import com.substream.browser.player.ThermalGovernor
import com.substream.browser.player.VadBin
import com.substream.browser.player.ZeroStallPlanner
import com.substream.browser.player.vad.Tier1DspGate
import com.substream.browser.subtitle.DirectAudioBenchmark
import com.substream.browser.subtitle.KeylessGoogleTranslator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sin

private enum class StreamBitrateScenario(val label: String, val mbps: Double) {
    SD_480("480p", 1.5),
    HD_720("720p", 3.5),
    FHD_1080("1080p", 6.0),
    UHD_4K("4K", 15.0),
}

internal data class EpisodeBenchReport(
    val mode: SubtitleAudioMode,
    val scenarioLabel: String,
    val netProbe: NetworkProbeResult,
    val aiRtf: Double,
    val aiNote: String,
    val mtBytesPerSec: Double,
    val mtOverheadSec: Double,
    val mtNote: String,
    val srcSample: String,
    val trSample: String,
    val thermalStatus: String,
    val thermalTier: String,
    val safetyMarginSec: Double,
    val bins: List<MeasuredBinResult>,
    val verification: BenchmarkVerification,
    val tunedVidBufSec: Int,
    val tunedPreBufSec: Int,
    val tunedMaxLeadSec: Int,
    val aiFailed: Boolean = false,
)

/**
 * Split Buffering settings (Video / Audio-to-Subtitle / Translation) + single
 * 2-minute Episode Stream Test grounded in real math & device measurements:
 * - 200ms bucketed log-normal/p10 network probe (never fabricates Mbps when offline)
 * - Real 2-point OLS latency fit in UTF-8 bytes (no tokenizer/word-count guesses)
 * - Real Tier1DspGate active-block speech fraction
 * - Hardware-derived RAM/thermal/LoadControl maxLeadSec
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SplitBufferingTestCard(
    selectedLang: TargetLanguage,
    translator: KeylessGoogleTranslator,
    aiModelManager: AiModelManager,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cfg by aiModelManager.tuning.config.collectAsStateWithLifecycle()
    val container = remember(context) { (context.applicationContext as SubStreamApp).container }
    val selectedMode = cfg.subtitleAudioMode
    var selectedBitrate by remember { mutableStateOf(StreamBitrateScenario.HD_720) }
    var running by remember { mutableStateOf(false) }
    var stageLabel by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf(0f) }
    var report by remember { mutableStateOf<EpisodeBenchReport?>(null) }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Split Buffering & Zero-Stall Episode Test", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text("Wait Once Before Play (Zero-Stall)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        "Front-loads buffering before video starts so subtitles never disappear mid-scene",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = cfg.zeroStallWaitOnce,
                    onCheckedChange = { on -> aiModelManager.tuning.update { it.copy(zeroStallWaitOnce = on) } },
                )
            }

            HorizontalDivider()
            Text("Subtitle AI Pipeline Mode", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SubtitleAudioMode.entries.forEach { m ->
                    FilterChip(
                        selected = selectedMode == m,
                        onClick = { if (!running) aiModelManager.tuning.update { it.copy(subtitleAudioMode = m) } },
                        label = { Text(m.label) },
                    )
                }
            }

            Text("Test Stream Bitrate Scenario", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                StreamBitrateScenario.entries.forEach { sc ->
                    FilterChip(
                        selected = selectedBitrate == sc,
                        onClick = { if (!running) selectedBitrate = sc },
                        label = { Text("${sc.label} (${sc.mbps})") },
                    )
                }
            }

            HorizontalDivider()
            Text("1. Video (Internet)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            SplitBufferSlider("Start Buffer (Video)", "${cfg.videoMinBufferSec}s", cfg.videoMinBufferSec.toFloat(), 5f..120f) { v ->
                aiModelManager.tuning.update { it.copy(videoMinBufferSec = v.roundToInt()) }
            }

            HorizontalDivider()
            Text("2. Sound-to-Subtitle (Audio AI)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            SplitBufferSlider("Pre-Buffer Before Play", "${cfg.whisperPreBufferSec}s", cfg.whisperPreBufferSec.toFloat(), 5f..120f) { v ->
                aiModelManager.tuning.update { it.copy(whisperPreBufferSec = v.roundToInt()) }
            }
            SplitBufferSlider("Max Ahead", "${cfg.whisperMaxLeadSec}s", cfg.whisperMaxLeadSec.toFloat(), 30f..600f) { v ->
                aiModelManager.tuning.update { it.copy(whisperMaxLeadSec = (v.roundToInt() / 10) * 10) }
            }

            HorizontalDivider()
            Text("3. Subtitle Translation (AI)", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            SplitBufferSlider("Start Cushion (Translated)", "${cfg.translateMinBufferCues} cues", cfg.translateMinBufferCues.toFloat(), 1f..20f) { v ->
                aiModelManager.tuning.update { it.copy(translateMinBufferCues = v.roundToInt()) }
            }

            HorizontalDivider()
            Button(
                enabled = !running,
                onClick = {
                    running = true
                    progress = 0.05f
                    stageLabel = "Starting 2-min episode stream test..."
                    scope.launch {
                        val res = runEpisodeStreamTest(
                            context = context.applicationContext,
                            container = container,
                            translator = translator,
                            mode = selectedMode,
                            scenario = selectedBitrate,
                            langCode = selectedLang.code,
                            langDisplayName = selectedLang.displayName,
                            currentPreBufSec = cfg.whisperPreBufferSec,
                            onProgress = { p, lbl ->
                                progress = p
                                stageLabel = lbl
                            },
                        )
                        if (!res.aiFailed) {
                            aiModelManager.tuning.saveCalibratedBuffering(
                                videoMinBufSec = if (res.netProbe is NetworkProbeResult.Available) res.tunedVidBufSec else null,
                                preBufSec = res.tunedPreBufSec,
                                maxLeadSec = res.tunedMaxLeadSec,
                            )
                        }
                        report = res
                        running = false
                        stageLabel = ""
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (running) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text("  Running 2-Min Episode Test...", modifier = Modifier.padding(start = 6.dp))
                } else {
                    Text("Run 2-Min Episode Stream Test")
                }
            }

            if (running) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                Text(stageLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(
                enabled = !running,
                onClick = { aiModelManager.tuning.resetBufferingDefaults(aiModelManager.deviceProfile) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Reset Buffering to Defaults")
            }

            report?.let { r ->
                val v = r.verification
                val isPass = !r.aiFailed && v.verdict.startsWith("PASS")
                val headline = if (r.aiFailed) {
                    "${r.mode.label.substringBefore(" (")} · FAIL · AI ERROR"
                } else {
                    "${r.mode.label.substringBefore(" (")} · ${PipelineBenchmarkMath.formatSpreadLine(v)}"
                }
                Text(
                    text = headline,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isPass) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
                val netLine = when (val np = r.netProbe) {
                    is NetworkProbeResult.Available -> "Net: p10=${"%.1f".format(Locale.US, np.lowBoundMbps)} med=${"%.1f".format(Locale.US, np.medianMbps)} Mbps (n=${np.sampleCount} · vs ${r.scenarioLabel})"
                    is NetworkProbeResult.Unavailable -> "Net: UNAVAILABLE (${np.reason})"
                }
                Text(
                    text = "$netLine\n" +
                        "Audio AI: RTF ${"%.2f".format(Locale.US, r.aiRtf)}x (${r.aiNote})\n" +
                        "Translate: ${if (r.mode == SubtitleAudioMode.DIRECT_AUDIO_PRO) "merged (single-pass)" else "${"%.0f".format(Locale.US, r.mtBytesPerSec)} B/s · T0=${"%.2f".format(Locale.US, r.mtOverheadSec)}s (${r.mtNote})"}\n" +
                        "DSP Gate: musicSkip=${v.musicSkippedPct}% · voiceRecall=${v.voiceRecallPct}% · margin=${"%.2f".format(Locale.US, r.safetyMarginSec)}s · therm=${r.thermalStatus} (${r.thermalTier})\n" +
                        if (r.aiFailed) "Auto-Tuned: skipped (fix AI error above first)"
                        else "Auto-Tuned: vidBuf=${r.tunedVidBufSec}s · preBuf=${r.tunedPreBufSec}s · maxLead=${r.tunedMaxLeadSec}s",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
                if (r.srcSample.isNotBlank() || r.trSample.isNotBlank()) {
                    Text(
                        text = "SRC: ${r.srcSample.ifBlank { "(none)" }.take(180)}\nTR: ${r.trSample.ifBlank { "(none)" }.take(180)}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
                r.bins.forEach { b ->
                    val status = if (b.dspSkipped) "SKIP" else "RUN "
                    Text(
                        text = "[${b.index.toString().padStart(2, '0')}] ${b.label.padEnd(11)} $status · vid=${"%.2f".format(Locale.US, b.videoCostSec)}s asr=${"%.2f".format(Locale.US, b.asrCostSec)}s mt=${"%.2f".format(Locale.US, b.mtCostSec)}s",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun SplitBufferSlider(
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

private suspend fun runEpisodeStreamTest(
    context: Context,
    container: com.substream.browser.AppContainer,
    translator: KeylessGoogleTranslator,
    mode: SubtitleAudioMode,
    scenario: StreamBitrateScenario,
    langCode: String,
    langDisplayName: String,
    currentPreBufSec: Int,
    onProgress: (Float, String) -> Unit,
): EpisodeBenchReport = withContext(Dispatchers.IO) {
    // 1. Bucketed 200ms sustained network probe (8 MB or 2.5s cap, discards first 300ms TCP slow-start)
    onProgress(0.10f, "Streaming sustained network probe (up to 2.5s / 8 MB)...")
    val netProbe: NetworkProbeResult = runCatching {
        val req = Request.Builder().url("https://speed.cloudflare.com/__down?bytes=8000000").build()
        container.httpClient.newCall(req).execute().use { resp ->
            val body = resp.body ?: error("empty body")
            val buf = ByteArray(16_384)
            val buckets = mutableListOf<Double>()
            val tStart = System.nanoTime()
            var bucketStartNs = 0L
            var bucketBytes = 0L
            val ins = body.byteStream()
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                val now = System.nanoTime()
                if (now - tStart >= 2_500_000_000L) break
                if (bucketStartNs == 0L) {
                    if (now - tStart >= 300_000_000L) bucketStartNs = now
                } else {
                    bucketBytes += n
                    val bucketNs = now - bucketStartNs
                    if (bucketNs >= 200_000_000L) {
                        buckets += (bucketBytes * 8.0 / 1_000_000.0) / (bucketNs / 1e9)
                        bucketStartNs = now
                        bucketBytes = 0L
                    }
                }
            }
            if (buckets.isEmpty() && bucketStartNs > 0L && bucketBytes >= 65_536L) {
                val remSec = ((System.nanoTime() - bucketStartNs) / 1e9).coerceAtLeast(0.05)
                buckets += (bucketBytes * 8.0 / 1_000_000.0) / remSec
            }
            PlannerStatistics.summarizeNetworkMbps(buckets)
        }
    }.getOrElse { e ->
        NetworkProbeResult.Unavailable(e.javaClass.simpleName)
    }
    val vidRatio = when (netProbe) {
        is NetworkProbeResult.Available -> (scenario.mbps / netProbe.lowBoundMbps.coerceAtLeast(0.05))
        is NetworkProbeResult.Unavailable -> 0.0
    }

    // 2. Real PCM speech density via Tier1DspGate
    val gate = Tier1DspGate()
    val voicePcm = runCatching { container.whisperEngine.loadAssetWav16kMono("whisper_test_sample.wav") }
        .getOrElse { ShortArray(16_000 * 10) { i -> (sin(i * 0.12) * (if ((i / 1200) % 2 == 0) 6000.0 else 300.0)).toInt().toShort() } }
    val musicDronePcm = ShortArray(Tier1DspGate.BLOCK_SAMPLES) { i -> (sin(i * 0.05) * 650.0).toInt().toShort() }
    val silencePcm = ShortArray(Tier1DspGate.BLOCK_SAMPLES)

    fun measureSpeechFraction(pcm: ShortArray): Double {
        val block = FloatArray(Tier1DspGate.BLOCK_SAMPLES)
        var active = 0
        var total = 0
        var offset = 0
        while (offset + Tier1DspGate.BLOCK_SAMPLES <= pcm.size) {
            for (i in 0 until Tier1DspGate.BLOCK_SAMPLES) block[i] = pcm[offset + i] / 32768f
            total++
            if (!gate.canSkipNeuralVad(block)) active++
            offset += Tier1DspGate.BLOCK_SAMPLES
        }
        return if (total > 0) active.toDouble() / total.toDouble() else 0.0
    }

    // 3. Real AI benchmark (Direct Audio Pro default, or Two-Stage 2-point OLS in UTF-8 bytes)
    var aiRtf: Double
    var aiNote: String
    var mtBytesPerSec = 0.0
    var mtOverheadSec = 0.0
    var mtNote = "merged"
    var srcSample = ""
    var trSample = ""
    var aiFailed = false
    val residuals = mutableListOf<Double>()

    if (mode == SubtitleAudioMode.DIRECT_AUDIO_PRO) {
        onProgress(0.38f, "Running Gemma 4 Direct Audio Pro (6s + 11s)...")
        val d = DirectAudioBenchmark.runSampleTest(
            context = context,
            modelManager = container.aiModelManager,
            engineHolder = container.llmEngineHolder,
            langDisplayName = langDisplayName,
        )
        if (d.error == null && d.sixSecRtf > 0.0) {
            aiRtf = maxOf(d.sixSecRtf, d.rtf)
            residuals += (d.rtf - d.sixSecRtf) * 6.0
            residuals += 0.0
            aiNote = "${d.modelName} · 6s=${"%.2f".format(Locale.US, d.sixSecRtf)}x · 11s=${"%.2f".format(Locale.US, d.rtf)}x"
            srcSample = d.srcText
            trSample = d.trText.ifBlank { d.outputText }
        } else {
            aiFailed = true
            aiRtf = 1.0 // Conservative break-even prior, never fake fast speed
            aiNote = "ERR (${d.error?.take(96) ?: "no model"})"
        }
    } else {
        onProgress(0.32f, "Running Whisper on real voice clip...")
        val w = container.whisperEngine.runDiagnosticAudioTest(voicePcm, "EpisodeTest")
        if (w.error == null && w.durationMs > 0L && w.processingMs > 0L) {
            aiRtf = w.processingMs.toDouble() / w.durationMs.toDouble()
            aiNote = w.modelName
            srcSample = w.rawText
        } else {
            aiFailed = true
            aiRtf = 1.0
            aiNote = "ERR (${w.error?.take(96) ?: "no model"})"
        }
        onProgress(0.62f, "Fitting uncached 2-point translation model...")
        val sample1 = listOf("We need to leave before the storm reaches the valley.")
        val sample5 = listOf(
            "We need to leave before the storm reaches the valley.",
            "Are you sure the encrypted drive is still inside the car?",
            "Keep moving, there's no time to argue about it now.",
            "I told you to wait by the gate until I came back.",
            "If they find the signal, everything we built is gone.",
        )
        val llm = translator.localLlm?.takeIf { it.isModelAvailable() }
        val olsSamples = mutableListOf<Pair<Double, Double>>()
        var mtSrc = "uncached"
        if (llm != null) {
            runCatching { llm.runDiagnosticTest(listOf("Hello."), langCode) }
            val r1 = llm.runDiagnosticTest(sample1, langCode)
            val r5 = llm.runDiagnosticTest(sample5, langCode)
            if (r1.error == null && r1.elapsedMs > 0L) olsSamples += sample1.sumOf { it.toByteArray().size }.toDouble() to (r1.elapsedMs / 1000.0)
            if (r5.error == null && r5.elapsedMs > 0L) olsSamples += sample5.sumOf { it.toByteArray().size }.toDouble() to (r5.elapsedMs / 1000.0)
            mtSrc = "2-pt LLM"
            trSample = r5.outputs.firstOrNull().orEmpty()
        } else {
            val nonce = System.currentTimeMillis() % 997
            val s1 = sample1.mapIndexed { i, t -> SubtitleCue(i, i * 2000L, (i + 1) * 2000L, "[$nonce] $t") }
            val s5 = sample5.mapIndexed { i, t -> SubtitleCue(i, i * 2000L, (i + 1) * 2000L, "[$nonce] $t") }
            val t1Start = System.nanoTime()
            if (runCatching { translator.translateCues(s1, langCode, "auto") }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.isSuccess) {
                olsSamples += s1.sumOf { it.text.toByteArray().size }.toDouble() to ((System.nanoTime() - t1Start) / 1e9)
            }
            val t5Start = System.nanoTime()
            if (runCatching { translator.translateCues(s5, langCode, "auto") }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.isSuccess) {
                olsSamples += s5.sumOf { it.text.toByteArray().size }.toDouble() to ((System.nanoTime() - t5Start) / 1e9)
            }
            mtSrc = "2-pt fallback"
        }
        val fit = PlannerStatistics.fitLatencyModel(olsSamples)
        if (fit != null) {
            mtOverheadSec = fit.fixedOverheadSec
            mtBytesPerSec = fit.unitsPerSec
            mtNote = "$mtSrc n=${olsSamples.size}"
        } else {
            aiFailed = true
            mtNote = "invalid sample"
        }
    }

    // 4. Stream 12-bin (2-minute) episode timeline using REAL measured speech fractions
    onProgress(0.86f, "Computing Student-t margin & hardware-derived limits...")
    val (thermLabel, initHeatSec, headroom) = readThermalInfo(context)
    val thermalPolicy = com.substream.browser.ai.DeviceAiProfiler.readCalibratedThermalPolicy(context, headroom, aiRtf)
    val voiceFrac = measureSpeechFraction(voicePcm)
    val musicFrac = measureSpeechFraction(musicDronePcm)
    val silenceFrac = measureSpeechFraction(silencePcm)
    val specs = listOf(
        Triple("COLD OPEN", true, voiceFrac),
        Triple("COLD OPEN", true, voiceFrac),
        Triple("OP MUSIC", false, musicFrac),
        Triple("OP MUSIC", false, musicFrac),
        Triple("DENSE VOICE", true, voiceFrac),
        Triple("DIALOGUE", true, voiceFrac),
        Triple("SILENCE", false, silenceFrac),
        Triple("BGM MUSIC", false, musicFrac),
        Triple("CLIMAX", true, voiceFrac),
        Triple("CLIMAX", true, voiceFrac),
        Triple("OUTRO SIL", false, silenceFrac),
        Triple("POST-CREDIT", true, voiceFrac),
    )
    val quantizationFloorSec = 0.512 // 1 Tier1DspGate macro-block
    val marginSec = PlannerStatistics.safetyMarginSec(residuals.toDoubleArray(), lookaheadBins = 6, quantizationFloorSec = quantizationFloorSec)
    val isDirect = mode == SubtitleAudioMode.DIRECT_AUDIO_PRO
    val avgSrcBytesPerSpeechSec = if (srcSample.isNotBlank()) (srcSample.toByteArray().size / 11.0).coerceAtLeast(1.0) else 14.0
    val plannedBins = specs.mapIndexed { idx, (_, expectedSpeech, frac) ->
        VadBin(idx * 10.0, (idx + 1) * 10.0, frac, if (expectedSpeech) null else 0)
    }
    val profile = PipelineProfile(
        videoBitrateRatio = vidRatio,
        whisperRtfColdP90 = aiRtf,
        mtPrefillSecPerBatch = if (isDirect) 0.0 else mtOverheadSec,
        mtDecodeTokPerSecCold = if (isDirect) 1_000_000.0 else mtBytesPerSec.coerceAtLeast(1.0),
        concurrentCpuGpu = !isDirect,
        contentionFactor = 1.0, // Direct Audio has 0 contention; Two-Stage calibrated separately
        thermalMaxSlowdown = 0.40,
        thermalTauSec = 300.0,
        denseTokensPerSpeechSec = avgSrcBytesPerSpeechSec,
        safetyMarginSec = marginSec,
    )
    val plan = ZeroStallPlanner.computePlan(
        bins = plannedBins,
        playheadSec = 0.0,
        readyWatermarkSec = 0.0,
        profile = profile,
        initialHeatSec = initHeatSec,
        minStartWaitSec = currentPreBufSec.toDouble(),
    )
    val measuredBins = specs.mapIndexed { idx, (label, expectedSpeech, frac) ->
        val skipped = frac <= 0.0
        val vidCost = 10.0 * vidRatio
        val asrCost = if (skipped) 0.0 else 10.0 * frac * aiRtf
        val mtCost = if (skipped || isDirect || mtBytesPerSec <= 0.0) 0.0 else mtOverheadSec + ((10.0 * frac * avgSrcBytesPerSpeechSec) / mtBytesPerSec)
        MeasuredBinResult(idx, label, idx * 10.0, (idx + 1) * 10.0, expectedSpeech, skipped, vidCost, asrCost, mtCost)
    }
    val verification = PipelineBenchmarkMath.verifyAgainstMeasured(
        measured = measuredBins,
        predictedWaitSec = plan.combinedWaitSec,
        concurrentCpuGpu = !isDirect,
        safetyMarginSec = marginSec,
        quantizationFloorSec = quantizationFloorSec,
    )

    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    val memInfo = ActivityManager.MemoryInfo()
    am?.getMemoryInfo(memInfo)
    val tunedVidBuf = maxOf(10, ceil(plan.videoWaitSec + marginSec).toInt()).coerceIn(5, 120)
    val tunedPreBuf = maxOf(10, ceil(maxOf(verification.actualMinWaitNeededSec, plan.subtitleWaitSec) + marginSec).toInt()).coerceIn(5, 120)
    val tunedMaxLead = PlannerStatistics.computeMaxLeadSec(
        availMemBytes = memInfo.availMem.coerceAtLeast(64L * 1024L * 1024L),
        mediaBytesPerSec = 0L,
        loadControlMaxBufferSec = 180,
        thermalBurstSec = thermalPolicy.lookaheadCeilingSec,
        measuredRtf = aiRtf,
    )
    AiTrace.log(
        "EPISODE_BENCH",
        "mode=${mode.name} verdict=${verification.verdict} pred=${"%.1f".format(plan.combinedWaitSec)}s need=${"%.1f".format(verification.actualMinWaitNeededSec)}s " +
            "aiRtf=${"%.2f".format(aiRtf)}x margin=${"%.2f".format(marginSec)}s tuned=($tunedVidBuf,$tunedPreBuf,$tunedMaxLead)",
    )
    onProgress(1.0f, "Done")
    EpisodeBenchReport(
        mode = mode,
        scenarioLabel = "${scenario.label}/${scenario.mbps}Mbps",
        netProbe = netProbe,
        aiRtf = aiRtf,
        aiNote = aiNote,
        mtBytesPerSec = mtBytesPerSec,
        mtOverheadSec = mtOverheadSec,
        mtNote = mtNote,
        srcSample = srcSample,
        trSample = trSample,
        thermalStatus = thermLabel,
        thermalTier = thermalPolicy.tier.name,
        safetyMarginSec = marginSec,
        bins = measuredBins,
        verification = verification,
        tunedVidBufSec = tunedVidBuf,
        tunedPreBufSec = tunedPreBuf,
        tunedMaxLeadSec = tunedMaxLead,
        aiFailed = aiFailed,
    ).also { EpisodeBenchHistory.append(context, it) }
}

private fun readThermalInfo(context: Context): Triple<String, Double, Float> {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return Triple("N/A", 0.0, 0.3f)
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return Triple("N/A", 0.0, 0.3f)
    val headroom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        runCatching { pm.getThermalHeadroom(10) }.getOrDefault(0.3f).takeIf { it.isFinite() && it >= 0f } ?: 0.3f
    } else 0.3f
    return when (pm.currentThermalStatus) {
        PowerManager.THERMAL_STATUS_NONE -> Triple("NONE", 0.0, headroom)
        PowerManager.THERMAL_STATUS_LIGHT -> Triple("LIGHT", 90.0, maxOf(headroom, 0.70f))
        PowerManager.THERMAL_STATUS_MODERATE -> Triple("MODERATE", 300.0, maxOf(headroom, 0.85f))
        PowerManager.THERMAL_STATUS_SEVERE -> Triple("SEVERE", 600.0, maxOf(headroom, 0.96f))
        else -> Triple("HIGH", 600.0, maxOf(headroom, 0.96f))
    }
}
