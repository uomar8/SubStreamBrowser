package com.substream.browser.subtitle

import android.content.Context
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.substream.browser.ai.AiModelManager
import com.substream.browser.ai.LlmBackendPref
import com.substream.browser.ai.LocalBackendHealth
import com.substream.browser.model.AiRunState
import com.substream.browser.model.AiTrace
import com.substream.browser.model.SubtitleCue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

private data class DirectAudioWindow(
    val pcm: ShortArray,
    val startMs: Long,
    val durationMs: Long,
    val gen: Long,
)

/**
 * Live single-pass Gemma 4 E2B Direct Audio Pro consumer:
 * - Shares the single [LlmEngineHolder] OpenCL Engine (never creates or evicts an Engine).
 * - Uses punctuated SRC:/TR:/[SKIP] prompt (automatically drops SRC: when HOT/CRITICAL).
 * - Splits TR: with [VadValleyCueAligner] on `|` markers into crisp timed cues.
 */
@OptIn(ExperimentalApi::class)
class DirectAudioProEngine(
    context: Context,
    private val modelManager: AiModelManager,
    private val engineHolder: LlmEngineHolder,
    private val dualLineSrcEnabledProvider: () -> Boolean = { true },
    private val aiFeaturesEnabledProvider: () -> Boolean = { true },
    private val shouldSkipWindow: ((ShortArray) -> Boolean)? = null,
) {
    private val appContext = context.applicationContext
    private val gpuHealth = LocalBackendHealth(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<DirectAudioWindow>(capacity = 8)
    private val sessionGen = AtomicLong(0L)
    val pendingCount = AtomicInteger(0)

    @Volatile private var running = false
    @Volatile private var targetLangDisplay = "Arabic"
    @Volatile private var lastTranslatedCue = ""
    @Volatile private var lastSourceCue = ""
    private val recentTrOutputs = ArrayDeque<String>()
    @Volatile private var onCuesProduced: ((List<SubtitleCue>) -> Unit)? = null
    @Volatile private var onStatusChanged: ((String) -> Unit)? = null
    @Volatile private var onWindowCompleted: ((Long, Long, Long) -> Unit)? = null
    private val consumerStarted = AtomicBoolean(false)

    fun isModelAvailable(): Boolean = modelManager.getActiveLlmModelFile() != null

    private fun resolveKey(file: File): LlmEngineKey {
        val tuning = modelManager.tuning.config.value
        val useGpu = tuning.llmBackend != LlmBackendPref.CPU_ONLY && !gpuHealth.shouldForceCpu(file.absolutePath)
        return LlmEngineKey.forModel(file, useGpu = useGpu, maxNumTokens = tuning.llmMaxTokens, enableAudioCpu = true)
    }

    fun start(
        langDisplayName: String,
        onCues: (List<SubtitleCue>) -> Unit,
        onStatus: (String) -> Unit,
        onWindowDone: (windowEndMs: Long, processingMs: Long, durationMs: Long) -> Unit,
    ) {
        if (!aiFeaturesEnabledProvider()) {
            onStatus("AI Features are turned off in Settings.")
            return
        }
        val myGen = sessionGen.incrementAndGet()
        running = true
        targetLangDisplay = langDisplayName
        lastTranslatedCue = ""
        lastSourceCue = ""
        synchronized(recentTrOutputs) { recentTrOutputs.clear() }
        onCuesProduced = onCues
        onStatusChanged = onStatus
        onWindowCompleted = onWindowDone
        ensureConsumerStarted()
        scope.launch {
            runCatching {
                val file = modelManager.getActiveLlmModelFile() ?: return@launch
                AiTrace.setLlmState(AiRunState.LOADING)
                engineHolder.withLease("AUDIO_PRO", resolveKey(file)) { }
                if (sessionGen.get() == myGen) {
                    AiTrace.recordLlmReady(file.name, engineHolder.activeBackendLabel)
                    AiTrace.setLlmState(AiRunState.ON_HOLD)
                    onStatus("Direct Audio Pro ready (${file.name})")
                }
            }.onFailure { e ->
                if (e is CancellationException) throw e
                if (sessionGen.get() == myGen) {
                    running = false
                    onStatus("Direct Audio Pro load failed: ${e.message}")
                }
            }
        }
    }

    fun enqueueAudioWindow(pcm16kMono: ShortArray, windowStartMs: Long, windowDurationMs: Long) {
        if (!running) return
        ensureConsumerStarted()
        val gen = sessionGen.get()
        pendingCount.incrementAndGet()
        if (!queue.trySend(DirectAudioWindow(pcm16kMono, windowStartMs, windowDurationMs, gen)).isSuccess) {
            pendingCount.updateAndGet { (it - 1).coerceAtLeast(0) }
        }
    }

    fun clearPending() {
        sessionGen.incrementAndGet()
        lastTranslatedCue = ""
        lastSourceCue = ""
        synchronized(recentTrOutputs) { recentTrOutputs.clear() }
        while (queue.tryReceive().isSuccess) {
            pendingCount.updateAndGet { (it - 1).coerceAtLeast(0) }
        }
    }

    /** Cancels consumer work only; never evicts the shared [LlmEngineHolder]. */
    fun stop() {
        running = false
        clearPending()
        onCuesProduced = null
        onStatusChanged = null
        onWindowCompleted = null
    }

    private fun ensureConsumerStarted() {
        if (!consumerStarted.compareAndSet(false, true)) return
        scope.launch {
            for (win in queue) {
                try {
                    if (!running || win.gen != sessionGen.get()) continue
                    if (shouldSkipWindow?.invoke(win.pcm) == true) {
                        AiTrace.audioAiDspSkips.incrementAndGet()
                        AiTrace.recordEvent("AUDIO", "DSP_SKIP", kv = "start=${win.startMs}ms,dur=${win.durationMs}ms")
                        if (win.gen == sessionGen.get()) {
                            onWindowCompleted?.invoke(win.startMs + win.durationMs, -1L, win.durationMs)
                        }
                        continue
                    }
                    val file = modelManager.getActiveLlmModelFile() ?: continue
                    val wavFile = File(appContext.cacheDir, "direct_audio_live_chunk.wav")
                    writeCanonical16kMonoWav(wavFile, win.pcm)
                    val dualLine = dualLineSrcEnabledProvider()
                    val langStyle = if (targetLangDisplay.contains("Arabic", ignoreCase = true) || targetLangDisplay.contains("العربية")) {
                        "natural Modern Standard Arabic (فصحى مبسطة) with no slang or dialects"
                    } else {
                        "natural, concise $targetLangDisplay"
                    }
                    val prompt = if (dualLine) {
                        val exampleTr = if (targetLangDisplay.contains("Arabic", ignoreCase = true) || targetLangDisplay.contains("العربية")) {
                            "هيا يا فريق! | لا وقت لدينا نضيعه."
                        } else {
                            "<translated first clause> | <translated second clause>"
                        }
                        "You are a professional movie subtitle translator.\n" +
                            "Transcribe and translate ALL spoken dialogue, even if quiet or over background music.\n" +
                            "Output ONLY [SKIP] if there is zero spoken dialogue (pure silence, noise, or instrumental music only).\n" +
                            "Otherwise output exactly two lines:\n" +
                            "SRC: <verbatim spoken words in the audio's ORIGINAL spoken language; NEVER translate SRC>\n" +
                            "TR: <concise $langStyle subtitle translation of SRC; keep names natural; use | only at natural pause or speaker breaks>\n" +
                            "Example:\nSRC: Come on, team! We have no time to lose.\nTR: $exampleTr"
                    } else {
                        "Transcribe and translate ALL spoken dialogue in this audio clip into $langStyle as a concise movie subtitle, even over background music. " +
                            "Keep names natural and insert | at natural pause breaks. Output ONLY [SKIP] if there is zero speech."
                    }
                    val t0 = System.nanoTime()
                    val tuning = modelManager.tuning.config.value
                    val sampler = SamplerConfig(
                        topK = tuning.llmTopK,
                        topP = tuning.llmTopP.toDouble(),
                        temperature = tuning.llmTemperature.toDouble().coerceAtMost(0.4),
                    )
                    val thinkOff = ThinkingConfig(enableThinking = false, thinkingTokenBudget = 0)
                    val maxOut = com.substream.browser.player.AdaptiveBudgets.audioMaxOutputTokens(
                        windowDurationSec = (win.pcm.size / 16_000.0).coerceAtLeast(1.0),
                        dualLine = dualLine,
                        modelMaxTokens = tuning.llmMaxTokens,
                    )
                    val contents = Contents.of(Content.AudioFile(wavFile.absolutePath), Content.Text(prompt))
                    val rawReply = engineHolder.withLease("AUDIO_PRO", resolveKey(file)) { lease ->
                        if (!running || win.gen != sessionGen.get()) return@withLease null
                        AiTrace.setLlmState(AiRunState.ACTIVE)
                        try {
                            lease.runTurn(ConversationConfig(samplerConfig = sampler), contents, maxOutputToken = maxOut, thinkingConfig = thinkOff).trim()
                        } finally {
                            AiTrace.setLlmState(AiRunState.ON_HOLD)
                        }
                    } ?: continue
                    val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                    AiTrace.recordLlmWindow(ok = true, elapsedMs = elapsedMs, thinkOn = false)
                    val parsed = VadValleyCueAligner.parseDualLineOutput(rawReply)
                    if (!parsed.skipped && parsed.tr.isNotBlank() && win.gen == sessionGen.get()) {
                        val recentSnapshot = synchronized(recentTrOutputs) { recentTrOutputs.toList() }
                        if (VadValleyCueAligner.isRepetitiveHallucination(parsed.tr, recentSnapshot)) {
                            AiTrace.recordEvent("AUDIO", "HALLUCINATION_DROP", kv = "start=${win.startMs}ms,reason=repeat")
                            lastTranslatedCue = ""
                            lastSourceCue = ""
                            if (win.gen == sessionGen.get()) onWindowCompleted?.invoke(win.startMs + win.durationMs, elapsedMs, win.durationMs)
                            continue
                        }
                        val durSec = (win.pcm.size / 16_000.0).coerceAtLeast(0.5)
                        val startSec = win.startMs / 1000.0
                        val vadProbs = computeEnergyVadEnvelope(win.pcm)
                        val dm = appContext.resources.displayMetrics
                        val widthDp = dm.widthPixels / dm.density.coerceAtLeast(1f)
                        val maxChars = com.substream.browser.player.AdaptiveBudgets.subtitleMaxCharsPerLine(widthDp, 18f)
                        val aligned = VadValleyCueAligner.alignWithStats(parsed.tr, startSec, startSec + durSec, vadProbs, maxCharsPerCue = maxChars)
                        val cues = aligned.cues.mapIndexed { idx, tc ->
                            SubtitleCue(
                                index = idx,
                                startMs = (tc.startSec * 1000.0).toLong(),
                                endMs = (tc.endSec * 1000.0).toLong(),
                                text = parsed.src.ifBlank { tc.text },
                                translatedText = tc.text,
                            ).also { AiTrace.recordAiSubtitleQa(it.startMs, it.endMs, if (idx == 0) parsed.src else "", tc.text) }
                        }
                        val pcmMs = (win.pcm.size * 1000L) / 16_000L
                        val driftMs = pcmMs - win.durationMs
                        val firstCueMs = cues.firstOrNull()?.startMs ?: win.startMs
                        val spStartMs = (aligned.speechStartSec * 1000.0).toLong()
                        val spEndMs = (aligned.speechEndSec * 1000.0).toLong()
                        AiTrace.audioAiSpans.incrementAndGet()
                        AiTrace.recordAudioSyncWindow(driftMs, aligned.leadTrimMs)
                        AiTrace.recordEvent(
                            "AUDIO",
                            "SYNC_WINDOW",
                            kv = "win=${win.startMs}..${win.startMs + win.durationMs} pcm=${pcmMs} ptsDrift=${if (driftMs >= 0) "+" else ""}${driftMs}ms speech=${spStartMs}..${spEndMs} leadTrim=${aligned.leadTrimMs}ms firstCue=${firstCueMs} cues=${cues.size}",
                        )
                        val cleanTr = parsed.tr.replace("|", " ").trim().take(120)
                        lastTranslatedCue = cleanTr
                        if (parsed.src.isNotBlank() && parsed.src != parsed.tr) lastSourceCue = parsed.src.take(120)
                        synchronized(recentTrOutputs) {
                            if (recentTrOutputs.size >= 3) recentTrOutputs.removeFirst()
                            recentTrOutputs.addLast(cleanTr)
                        }
                        onCuesProduced?.invoke(cues)
                    } else if (win.gen == sessionGen.get()) {
                        AiTrace.audioAiModelSkips.incrementAndGet()
                        AiTrace.recordEvent("AUDIO", "MODEL_SKIP", kv = "start=${win.startMs}ms,dur=${win.durationMs}ms,ms=$elapsedMs")
                    }
                    if (win.gen == sessionGen.get()) {
                        onWindowCompleted?.invoke(win.startMs + win.durationMs, elapsedMs, win.durationMs)
                    }
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    AiTrace.recordLlmWindow(ok = false, elapsedMs = 0L, thinkOn = false, err = t.javaClass.simpleName)
                    if (win.gen == sessionGen.get()) {
                        onWindowCompleted?.invoke(win.startMs + win.durationMs, 0L, win.durationMs)
                    }
                } finally {
                    pendingCount.updateAndGet { (it - 1).coerceAtLeast(0) }
                }
            }
        }
    }

    private fun writeCanonical16kMonoWav(file: File, pcm: ShortArray) {
        val dataBytes = pcm.size * 2
        val out = ByteArray(44 + dataBytes)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        out[0] = 'R'.code.toByte(); out[1] = 'I'.code.toByte(); out[2] = 'F'.code.toByte(); out[3] = 'F'.code.toByte()
        bb.putInt(4, 36 + dataBytes)
        out[8] = 'W'.code.toByte(); out[9] = 'A'.code.toByte(); out[10] = 'V'.code.toByte(); out[11] = 'E'.code.toByte()
        out[12] = 'f'.code.toByte(); out[13] = 'm'.code.toByte(); out[14] = 't'.code.toByte(); out[15] = ' '.code.toByte()
        bb.putInt(16, 16); bb.putShort(20, 1); bb.putShort(22, 1)
        bb.putInt(24, 16_000); bb.putInt(28, 32_000); bb.putShort(32, 2); bb.putShort(34, 16)
        out[36] = 'd'.code.toByte(); out[37] = 'a'.code.toByte(); out[38] = 't'.code.toByte(); out[39] = 'a'.code.toByte()
        bb.putInt(40, dataBytes)
        for (i in pcm.indices) bb.putShort(44 + i * 2, pcm[i])
        file.writeBytes(out)
    }

    private fun computeEnergyVadEnvelope(pcm: ShortArray): FloatArray =
        com.substream.browser.subtitle.SpeechBandVad.computeEnvelope(pcm)
}
