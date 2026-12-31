package com.substream.browser.subtitle

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.substream.browser.ai.AiModelManager
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.TargetLanguage
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/**
 * Context-Aware On-Device LLM Subtitle Translator powered by Google LiteRT-LM.
 *
 * - Runs 100% offline on GPU (OpenCL) with automatic fallback to CPU (XNNPACK).
 * - Translates 6-cue windows with preceding dialogue context so idioms, tone,
 *   and Arabic gender/pronouns stay coherent across scenes.
 * - Falls back seamlessly to [OfflineMlKitTranslator] if no model is downloaded
 *   or if a block cannot be aligned cleanly.
 */
class LocalLlmTranslator(
    context: Context,
    private val modelManager: AiModelManager,
    private val fallbackMlKit: OfflineMlKitTranslator,
) {
    private val appContext = context.applicationContext
    private val cacheDir = File(appContext.filesDir, "litert_lm_cache").apply { mkdirs() }
    private val gpuHealth = com.substream.browser.ai.LocalBackendHealth(appContext)
    private val llmDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SubStream-LLM").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val engineMutex = Mutex()
    // AI-NOTE: Serializes GPU Conversation sessions so VTT + Whisper never allocate 2 KV caches concurrently.
    private val inferMutex = Mutex()
    private val prewarmScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + llmDispatcher)
    private val mtpFailedModels = mutableSetOf<String>()
    private var engine: Engine? = null
    private var loadedModelKey: String? = null
    private var warmedModelKey: String? = null
    @Volatile var activeBackendLabel: String = "Idle"
        private set

    companion object {
        // AI-NOTE: Matches "[1] Text", "1) Text", "1. Text", "1: Text", "1- Text" (fixed in v1.4.1; earlier regex required punctuation after ']').
        private val NUMBERED_LINE_RE = Regex("""^\s*\[?(\d{1,2})(?:\]|[).:\-])\s*(.+)$""")
        private val THINK_BLOCK_RE = Regex("(?s)<think>.*?</think>")
        private val CJK_OR_CYRILLIC_RE = Regex("""[\u4E00-\u9FFF\u3400-\u4DBF\u0400-\u04FF]""")
        private val ARABIC_CHAR_RE = Regex("""[\u0600-\u06FF]""")

        internal fun stripThinkTags(reply: String): String =
            reply.replace(THINK_BLOCK_RE, "").replace("<think>", "").replace("</think>", "").trim()

        internal fun isRepetitiveGarbage(text: String): Boolean {
            if (text.length > 260) return true
            val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.size < 4) return false
            var run = 1
            for (i in 1 until words.size) {
                if (words[i].equals(words[i - 1], ignoreCase = true)) {
                    run++
                    if (run >= 4) return true
                } else {
                    run = 1
                }
            }
            return false
        }

        internal fun hasInvalidScriptForTarget(text: String, targetLangCode: String): Boolean {
            if (targetLangCode.equals("ar", ignoreCase = true)) {
                if (CJK_OR_CYRILLIC_RE.containsMatchIn(text)) return true
                val letters = text.count { it.isLetter() }
                if (letters > 3 && !ARABIC_CHAR_RE.containsMatchIn(text)) return true
            }
            return false
        }

        internal fun parseNumberedLines(
            reply: String,
            expectedCount: Int,
            targetLangCode: String = "",
        ): Map<Int, String> {
            val out = mutableMapOf<Int, String>()
            val cleanLines = stripThinkTags(reply).lines().map { it.trim() }.filter { it.isNotEmpty() }
            for (line in cleanLines) {
                val m = NUMBERED_LINE_RE.matchEntire(line)
                if (m != null) {
                    val num = m.groupValues[1].toIntOrNull()
                    val text = m.groupValues[2].trim()
                    if (num != null && num in 1..expectedCount && text.isNotEmpty() &&
                        !isRepetitiveGarbage(text) && !hasInvalidScriptForTarget(text, targetLangCode)
                    ) {
                        out[num] = text
                    }
                }
            }
            if (out.size < expectedCount) {
                val xmlParsed = LlmBatchOutputParser.parse(stripThinkTags(reply), (1..expectedCount).toList())
                xmlParsed.translated.forEach { (num, text) ->
                    if (num !in out && !isRepetitiveGarbage(text) && !hasInvalidScriptForTarget(text, targetLangCode)) out[num] = text
                }
            }
            // Fallback: if LLM omitted numbers but returned exact line count, map 1..N
            if (out.isEmpty() && cleanLines.size == expectedCount) {
                cleanLines.forEachIndexed { idx, line ->
                    if (!isRepetitiveGarbage(line) && !hasInvalidScriptForTarget(line, targetLangCode)) {
                        out[idx + 1] = line
                    }
                }
            }
            return out
        }
    }

    fun isModelAvailable(): Boolean = modelManager.states.value.any {
        it.spec.kind == com.substream.browser.ai.AiModelKind.LLM && it.isDownloaded
    }

    /** Fire-and-forget pre-warm on an app-scoped coroutine so Compose recompositions never cancel GPU init/warmup. */
    fun triggerPrewarm() {
        prewarmScope.launch { prewarmIfEnabled() }
    }

    /** Pre-warms the active LLM into GPU Ready (ON HOLD) state + runs a 1-token dummy pass so first inference has zero pipeline stutter. */
    suspend fun prewarmIfEnabled() = withContext(llmDispatcher) {
        if (!modelManager.tuning.config.value.gpuPrewarmReady || !isModelAvailable()) return@withContext
        runCatching {
            inferMutex.withLock {
                val eng = ensureEngine()
                val key = loadedModelKey
                if (key != null && warmedModelKey != key) {
                    val t0 = System.nanoTime()
                    val tuning = modelManager.tuning.config.value
                    val sampler = com.google.ai.edge.litertlm.SamplerConfig(
                        topK = tuning.llmTopK,
                        topP = tuning.llmTopP.toDouble(),
                        temperature = tuning.llmTemperature.toDouble(),
                    )
                    com.substream.browser.model.AiTrace.setLlmState(com.substream.browser.model.AiRunState.LOADING)
                    try {
                        eng.createConversation(ConversationConfig(samplerConfig = sampler)).use { conv ->
                            conv.sendMessage(
                                text = "Hi",
                                repetitionPenaltyConfig = com.google.ai.edge.litertlm.RepetitionPenaltyConfig(1.15f, 0.20f, 0.20f, 64),
                                noRepeatNgramConfig = com.google.ai.edge.litertlm.NoRepeatNgramConfig(4, 64),
                                maxOutputToken = 1,
                                thinkingConfig = com.google.ai.edge.litertlm.ThinkingConfig(
                                    enableThinking = false,
                                    thinkingTokenBudget = 0,
                                ),
                            )
                        }
                        warmedModelKey = key
                        val warmMs = (System.nanoTime() - t0) / 1_000_000L
                        com.substream.browser.model.AiTrace.log("LLM_WARMUP", "1-tok ok warmMs=$warmMs")
                    } finally {
                        com.substream.browser.model.AiTrace.setLlmState(com.substream.browser.model.AiRunState.ON_HOLD)
                    }
                }
            }
        }.onFailure { e ->
            if (e is kotlinx.coroutines.CancellationException) throw e
            com.substream.browser.model.AiTrace.log("LLM_WARMUP_ERR", "${e.javaClass.simpleName}: ${e.message?.take(100)}")
        }
    }

    @OptIn(com.google.ai.edge.litertlm.ExperimentalApi::class)
    private suspend fun ensureEngine(): Engine = engineMutex.withLock {
        val modelFile = modelManager.getActiveLlmModelFile()
            ?: error("No local LLM downloaded. Open Settings → On-Device AI Models to download Gemma 4 or Qwen.")
        val tuning = modelManager.tuning.config.value
        val allowMtp = tuning.enableMtpSpeculative && modelFile.absolutePath !in mtpFailedModels
        val modelKey = "${modelFile.absolutePath}|${tuning.llmBackend.name}|${tuning.llmMaxTokens}|$allowMtp"
        val existing = engine
        if (existing != null && existing.isInitialized() && loadedModelKey == modelKey) {
            return existing
        }
        closeEngineLocked()

        com.substream.browser.model.AiTrace.setLlmState(com.substream.browser.model.AiRunState.LOADING)
        com.substream.browser.model.AiTrace.log(
            "LLM_INIT",
            "model=${modelFile.name} size=${modelFile.length() / 1048576}MB backend=${tuning.llmBackend.name} maxTok=${tuning.llmMaxTokens} mtp=$allowMtp",
        )
        fun tryInit(tag: String, backend: Backend, useMtp: Boolean): Result<Engine> = runCatching {
            val isGpu = backend is Backend.GPU
            if (isGpu) gpuHealth.markGpuInitStarted(modelFile.absolutePath)
            val candidate = Engine(
                EngineConfig(
                    modelPath = modelFile.absolutePath,
                    backend = backend,
                    maxNumTokens = tuning.llmMaxTokens,
                    cacheDir = cacheDir.absolutePath,
                    speculativeDecodingConfig = if (useMtp) {
                        com.google.ai.edge.litertlm.SpeculativeDecodingConfig(
                            mode = com.google.ai.edge.litertlm.SpeculativeDecodingMode.ADAPTIVE,
                        )
                    } else null,
                ),
            )
            try {
                candidate.initialize()
                if (isGpu) gpuHealth.markGpuInitSucceeded(modelFile.absolutePath)
                candidate
            } catch (t: Throwable) {
                if (isGpu) gpuHealth.markGpuInitFailed()
                if (candidate.isInitialized()) runCatching { candidate.close() }
                throw t
            }
        }.onFailure { e ->
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (useMtp) mtpFailedModels += modelFile.absolutePath
            val msg = e.message?.replace('\n', ' ')?.take(120).orEmpty()
            com.substream.browser.model.AiTrace.log("LLM_INIT", "$tag failed (${e.javaClass.simpleName}: $msg)")
        }

        fun tryGpuChain(): Pair<Engine, String>? {
            if (gpuHealth.shouldForceCpu(modelFile.absolutePath)) {
                com.substream.browser.model.AiTrace.log("LLM_INIT", "GPU skipped (previous native crash marker -> CPU safe mode)")
                return null
            }
            if (allowMtp) {
                tryInit("GPU+MTP", Backend.GPU(), useMtp = true).getOrNull()?.let {
                    return it to "GPU (OpenCL + MTP)"
                }
            }
            tryInit("GPU", Backend.GPU(), useMtp = false).getOrNull()?.let {
                return it to "GPU (OpenCL)"
            }
            return null
        }

        val initStartNs = System.nanoTime()
        val (initialized, label) = when (tuning.llmBackend) {
            com.substream.browser.ai.LlmBackendPref.CPU_ONLY ->
                tryInit("CPU", Backend.CPU(), useMtp = false).getOrThrow() to "CPU (XNNPACK)"
            com.substream.browser.ai.LlmBackendPref.GPU_ONLY ->
                tryGpuChain() ?: error("GPU initialization failed for ${modelFile.name}")
            com.substream.browser.ai.LlmBackendPref.NPU -> {
                tryInit("NPU", Backend.NPU(appContext.applicationInfo.nativeLibraryDir), useMtp = false)
                    .getOrNull()?.let { it to "NPU" }
                    ?: tryGpuChain()
                    ?: (tryInit("CPU", Backend.CPU(), useMtp = false).getOrThrow() to "CPU (XNNPACK)")
            }
            com.substream.browser.ai.LlmBackendPref.AUTO -> {
                tryGpuChain()
                    ?: (tryInit("CPU", Backend.CPU(), useMtp = false).getOrThrow() to "CPU (XNNPACK)")
            }
        }
        val initMs = (System.nanoTime() - initStartNs) / 1_000_000L
        com.substream.browser.model.AiTrace.log("LLM_INIT", "ready backend=$label initMs=$initMs")
        com.substream.browser.model.AiTrace.recordLlmReady(modelFile.name, label)
        activeBackendLabel = label
        engine = initialized
        engineEpoch++
        loadedModelKey = modelKey
        initialized
    }

    /** Result of a live diagnostic benchmark run from Settings -> On-Device AI Models or Debug Lab. */
    data class LlmTestResult(
        val backend: String,
        val deviceKind: String,
        val modelName: String,
        val elapsedMs: Long,
        val alignedCount: Int,
        val totalCount: Int,
        val outputs: List<String>,
        val error: String? = null,
        val promptSent: String = "",
        val paramsSummary: String = "",
        val rawOutput: String = "",
    )

    /** Runs a live translation test on the active Local LLM with full input/prompt/params/raw-output trace. */
    suspend fun runDiagnosticTest(
        sampleLines: List<String>,
        targetLangCode: String,
        contextLines: List<String> = emptyList(),
    ): LlmTestResult = withContext(llmDispatcher) {
        val clean = sampleLines.map { it.trim() }.filter { it.isNotEmpty() }.take(8)
        if (clean.isEmpty()) {
            return@withContext LlmTestResult("—", "—", "—", 0L, 0, 0, emptyList(), "Enter at least one sample line.")
        }
        val tuning = modelManager.tuning.config.value
        val langName = TargetLanguage.supported.firstOrNull { it.code == targetLangCode }?.displayName ?: targetLangCode
        val prevClean = contextLines.map { it.trim() }.filter { it.isNotEmpty() }.take(tuning.llmContextLines.coerceIn(0, 5))
        val userPrompt = buildPrompt(clean, prevClean, langName, "", tuning.llmSystemPrompt, targetLangCode)
        val maxOut = (clean.size * 55 + (if (tuning.enableThinking) tuning.thinkingBudgetTokens else 0) + 64)
            .coerceAtMost((tuning.llmMaxTokens - 128).coerceAtLeast(160))
        val paramsStr = "preset=${tuning.preset.label} | backend=${tuning.llmBackend.name} | maxTok=${tuning.llmMaxTokens} | maxOut=$maxOut | " +
            "temp=${tuning.llmTemperature} | topK=${tuning.llmTopK} | topP=${tuning.llmTopP} | think=${tuning.enableThinking} (${tuning.thinkingBudgetTokens}) | " +
            "mtp=${tuning.enableMtpSpeculative} | ctxLines=${prevClean.size} | repPen=1.15 | ngram=4"

        val startNs = System.nanoTime()
        runCatching {
            val modelName = modelManager.getActiveLlmModelFile()?.name ?: "—"
            val sampler = com.google.ai.edge.litertlm.SamplerConfig(
                topK = tuning.llmTopK,
                topP = tuning.llmTopP.toDouble(),
                temperature = tuning.llmTemperature.toDouble(),
            )
            val thinkCfg = com.google.ai.edge.litertlm.ThinkingConfig(
                enableThinking = tuning.enableThinking,
                thinkingTokenBudget = tuning.thinkingBudgetTokens,
            )

            var rawMsg = ""
            val parsed = inferMutex.withLock {
                val eng = ensureEngine()
                com.substream.browser.model.AiTrace.setLlmState(com.substream.browser.model.AiRunState.ACTIVE)
                try {
                    eng.createConversation(ConversationConfig(samplerConfig = sampler)).use { conv ->
                        val msg = conv.sendMessage(
                            text = userPrompt,
                            repetitionPenaltyConfig = com.google.ai.edge.litertlm.RepetitionPenaltyConfig(1.15f, 0.20f, 0.20f, 64),
                            noRepeatNgramConfig = com.google.ai.edge.litertlm.NoRepeatNgramConfig(4, 64),
                            maxOutputToken = maxOut,
                            thinkingConfig = thinkCfg,
                        )
                        rawMsg = msg.toString()
                        parseNumberedReply(stripThink(rawMsg), clean.size, targetLangCode)
                    }
                } finally {
                    com.substream.browser.model.AiTrace.setLlmState(com.substream.browser.model.AiRunState.ON_HOLD)
                }
            }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            com.substream.browser.model.AiTrace.recordLlmWindow(parsed.size == clean.size, elapsedMs, tuning.enableThinking)
            val outLines = clean.indices.map { i -> parsed[i + 1] ?: "(unaligned)" }
            LlmTestResult(
                backend = activeBackendLabel,
                deviceKind = com.substream.browser.model.AiTrace.detectDeviceKind(activeBackendLabel),
                modelName = modelName,
                elapsedMs = elapsedMs,
                alignedCount = parsed.size,
                totalCount = clean.size,
                outputs = outLines,
                promptSent = userPrompt,
                paramsSummary = paramsStr,
                rawOutput = rawMsg,
            )
        }.getOrElse { e ->
            if (e is kotlinx.coroutines.CancellationException) throw e
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            LlmTestResult(
                backend = activeBackendLabel,
                deviceKind = com.substream.browser.model.AiTrace.detectDeviceKind(activeBackendLabel),
                modelName = modelManager.getActiveLlmModelFile()?.name ?: "None",
                elapsedMs = elapsedMs,
                alignedCount = 0,
                totalCount = clean.size,
                outputs = emptyList(),
                error = "${e.javaClass.simpleName}: ${e.message?.take(140)}",
                promptSent = userPrompt,
                paramsSummary = paramsStr,
            )
        }
    }

    private fun buildPrompt(
        lines: List<String>,
        prevLines: List<String>,
        langName: String,
        glossaryNote: String,
        customSystemPrompt: String,
        targetLangCode: String = "",
    ): String = buildString {
        val sys = customSystemPrompt.trim().replace("{lang}", langName)
        if (sys.isNotEmpty()) appendLine(sys)
        append("Translate ONLY the numbered lines under [LINES] into $langName. ")
        append("Keep the exact [1], [2], ... numbers and output ONLY the translations.\n")
        if (targetLangCode.equals("ar", ignoreCase = true)) {
            append("ترجم السطور المرقمة تحت [LINES] فقط إلى اللغة العربية الفصحى بدون ترجمة سياق المشهد السابق وبدون أي كلمات صينية أو إنجليزية.\n")
            append("Example:\n[1] Good morning.\n-> [1] صباح الخير.\n")
        }
        if (glossaryNote.isNotEmpty()) append(glossaryNote)
        if (prevLines.isNotEmpty()) {
            append("Read-only previous scene context (DO NOT translate): ")
            appendLine(prevLines.joinToString(" | "))
        }
        appendLine("[LINES]")
        lines.forEachIndexed { k, line ->
            append("[${k + 1}] ").appendLine(line.replace('\n', ' '))
        }
    }

    suspend fun translateCues(
        cues: List<SubtitleCue>,
        targetLangCode: String,
        sourceLangCode: String = "en",
        priorityTimeMs: Long = 0L,
        glossary: Map<String, String> = emptyMap(),
        onProgress: suspend (done: Int, total: Int, updated: List<SubtitleCue>) -> Unit = { _, _, _ -> },
    ): List<SubtitleCue> = withContext(llmDispatcher) {
        if (cues.isEmpty()) return@withContext emptyList()
        val tuning = modelManager.tuning.config.value
        val langName = TargetLanguage.supported.firstOrNull { it.code == targetLangCode }?.displayName ?: targetLangCode

        val working = cues.toMutableList()
        val resolvedProfile = when (tuning.preset) {
            com.substream.browser.ai.AiStrengthPreset.FAST -> com.substream.browser.ai.AiPerformanceProfile.FAST
            com.substream.browser.ai.AiStrengthPreset.MAX_QUALITY, com.substream.browser.ai.AiStrengthPreset.QUALITY -> com.substream.browser.ai.AiPerformanceProfile.MAX_QUALITY
            else -> com.substream.browser.ai.AiPerformanceProfile.BALANCED
        }
        val microSize = com.substream.browser.ai.DeviceAiProfiler.cachedProfile?.let { hw ->
            com.substream.browser.ai.DeviceAiProfiler.resolveTuning(hw, resolvedProfile).llmMicroBatchSize
        } ?: (tuning.llmWindowSize / 2).coerceIn(2, 3)
        val windows = working.indices.chunked(tuning.llmWindowSize.coerceIn(2, 10))
        val rawPrioritized = windows.sortedBy { w ->
            val startMs = working[w.first()].startMs
            val delta = startMs - priorityTimeMs
            if (delta >= -5000L) delta else Long.MAX_VALUE / 2 + startMs
        }
        // Playhead-first micro-batching: translate the first 2-4 immediate cues first for instant Time-to-First-Subtitle.
        val prioritizedWindows = if (rawPrioritized.isNotEmpty() && rawPrioritized.first().size > microSize) {
            val first = rawPrioritized.first()
            listOf(first.take(microSize), first.drop(microSize)) + rawPrioritized.drop(1)
        } else rawPrioritized

        val glossaryNote = if (glossary.isNotEmpty()) {
            "Use these terms: " + glossary.entries.take(12).joinToString(", ") { "${it.key}=${it.value}" } + ".\n"
        } else ""

        val sampler = com.google.ai.edge.litertlm.SamplerConfig(
            topK = tuning.llmTopK,
            topP = tuning.llmTopP.toDouble(),
            temperature = tuning.llmTemperature.toDouble(),
        )

        var done = 0
        for (window in prioritizedWindows) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (done > 0) {
                val paceMs = com.substream.browser.ai.DeviceAiProfiler.thermalPaceMs(appContext)
                if (paceMs > 0L) {
                    kotlinx.coroutines.delay(paceMs)
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                }
            }
            val prevCount = tuning.llmContextLines.coerceIn(0, 5)
            val prevStart = (window.first() - prevCount).coerceAtLeast(0)
            val prevLines = if (prevCount > 0) (prevStart until window.first()).map { working[it].text.replace('\n', ' ') } else emptyList()
            val windowLines = window.map { working[it].text }
            val userPrompt = buildPrompt(windowLines, prevLines, langName, glossaryNote, tuning.llmSystemPrompt, targetLangCode)

            val windowStartNs = System.nanoTime()
            val parsedMap = runCatching {
                inferMutex.withLock {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    val eng = ensureEngine()
                    com.substream.browser.model.AiTrace.setLlmState(com.substream.browser.model.AiRunState.ACTIVE)
                    try {
                        eng.createConversation(ConversationConfig(samplerConfig = sampler)).use { conv ->
                            // AI-NOTE: Honors user's Deep Thinking toggle + token budget + SamplerConfig from Settings -> AI Tuning.
                            val thinkCfg = com.google.ai.edge.litertlm.ThinkingConfig(
                                enableThinking = tuning.enableThinking,
                                thinkingTokenBudget = tuning.thinkingBudgetTokens,
                            )
                            val maxOut = (window.size * 55 + (if (tuning.enableThinking) tuning.thinkingBudgetTokens else 0) + 64)
                                .coerceAtMost((tuning.llmMaxTokens - 128).coerceAtLeast(160))
                            val msg = conv.sendMessage(
                                text = userPrompt,
                                repetitionPenaltyConfig = com.google.ai.edge.litertlm.RepetitionPenaltyConfig(
                                    repetitionPenalty = 1.15f,
                                    presencePenalty = 0.20f,
                                    frequencyPenalty = 0.20f,
                                    windowSize = 64,
                                ),
                                noRepeatNgramConfig = com.google.ai.edge.litertlm.NoRepeatNgramConfig(
                                    noRepeatNgramSize = 4,
                                    windowSize = 64,
                                ),
                                maxOutputToken = maxOut,
                                thinkingConfig = thinkCfg,
                            )
                            val elapsedMs = (System.nanoTime() - windowStartNs) / 1_000_000L
                            val rawReply = stripThink(msg.toString())
                            parseNumberedReply(rawReply, window.size, targetLangCode).also {
                                val ok = it.size == window.size
                                com.substream.browser.model.AiTrace.recordLlmWindow(ok, elapsedMs, tuning.enableThinking)
                                if (!ok) {
                                    com.substream.browser.model.AiTrace.log(
                                        "LLM_WINDOW",
                                        "parsed ${it.size}/${window.size} ms=${elapsedMs} len=${rawReply.length} think=${tuning.enableThinking} head=${rawReply.replace('\n', ' ').take(60)}",
                                    )
                                } else {
                                    com.substream.browser.model.AiTrace.log("LLM_WINDOW", "ok ${it.size}/${window.size} ms=${elapsedMs} think=${tuning.enableThinking}")
                                }
                            }
                        }
                    } finally {
                        if (com.substream.browser.model.AiTrace.snapshot.value.llmState == com.substream.browser.model.AiRunState.ACTIVE) {
                            com.substream.browser.model.AiTrace.setLlmState(com.substream.browser.model.AiRunState.ON_HOLD)
                        }
                    }
                }
            }.getOrElse { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                val elapsedMs = (System.nanoTime() - windowStartNs) / 1_000_000L
                val errStr = "${e.javaClass.simpleName}: ${e.message?.take(120)}"
                com.substream.browser.model.AiTrace.recordLlmWindow(false, elapsedMs, tuning.enableThinking, errStr)
                com.substream.browser.model.AiTrace.log("LLM_WINDOW_ERR", "$errStr - ML Kit fallback")
                emptyMap()
            }

            window.forEachIndexed { k, cueIdx ->
                val llmLine = parsedMap[k + 1]?.takeIf { it.isNotBlank() }
                val finalLine = llmLine ?: runCatching {
                    fallbackMlKit.translateSingleLine(
                        text = working[cueIdx].text,
                        targetLangCode = targetLangCode,
                        sourceLangCode = sourceLangCode,
                    )
                }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                    .getOrDefault(working[cueIdx].text)
                working[cueIdx] = working[cueIdx].copy(translatedText = SubtitleCleaner.balanceLines(finalLine))
            }

            done += window.size
            onProgress(done.coerceAtMost(working.size), working.size, working.toList())
        }
        working.toList()
    }

    // AI-NOTE: Qwen3 emits <think> blocks; "/no_think" disables them, stripThink removes any leftovers.
    internal fun stripThink(reply: String): String = stripThinkTags(reply)

    internal fun parseNumberedReply(reply: String, expectedCount: Int, targetLangCode: String = ""): Map<Int, String> =
        parseNumberedLines(reply, expectedCount, targetLangCode)

    private fun closeEngineLocked() {
        val e = engine
        engine = null
        loadedModelKey = null
        warmedModelKey = null
        activeBackendLabel = "Idle"
        if (e != null && e.isInitialized()) {
            runCatching { e.close() }
        }
    }

    /** Epoch bumped whenever a new engine is loaded; a stale queued close() must not destroy a newer engine. */
    @Volatile private var engineEpoch = 0

    fun close() {
        val epoch = engineEpoch
        prewarmScope.launch {
            inferMutex.withLock {
                engineMutex.withLock {
                    if (engineEpoch == epoch) closeEngineLocked()
                }
            }
        }
    }
}
