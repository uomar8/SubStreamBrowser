package com.substream.browser.subtitle

import android.content.Context
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.NoRepeatNgramConfig
import com.google.ai.edge.litertlm.RepetitionPenaltyConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.substream.browser.ai.AiModelManager
import com.substream.browser.ai.LlmBackendPref
import com.substream.browser.ai.LocalBackendHealth
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.TargetLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Context-Aware On-Device LLM Subtitle Translator powered by Google LiteRT-LM.
 *
 * - Consumer only: delegates ALL native Engine ownership to the shared [LlmEngineHolder].
 * - Translates micro-batched cue windows with preceding dialogue context.
 * - Falls back seamlessly to [OfflineMlKitTranslator] if no model is downloaded or alignment fails.
 */
class LocalLlmTranslator(
    context: Context,
    private val modelManager: AiModelManager,
    private val fallbackMlKit: OfflineMlKitTranslator,
    private val engineHolder: LlmEngineHolder,
) {
    private val appContext = context.applicationContext
    private val gpuHealth = LocalBackendHealth(appContext)
    private val llmDispatcher = kotlinx.coroutines.Dispatchers.IO
    private val prewarmScope = CoroutineScope(SupervisorJob() + llmDispatcher)
    @Volatile private var warmedModelKey: String? = null
    @Volatile var activeBackendLabel: String = "Idle"
        private set
    @Volatile var aiFeaturesEnabledProvider: () -> Boolean = { true }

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

    private suspend fun runInferTurnTimed(
        prompt: String,
        sampler: SamplerConfig,
        maxOut: Int,
        thinkCfg: ThinkingConfig,
    ): Pair<String, Long> {
        if (!aiFeaturesEnabledProvider()) error("AI Features are turned off in Settings.")
        val mf = modelManager.getActiveLlmModelFile()
            ?: error("No local LLM downloaded. Open Settings → On-Device AI Models to download Gemma 4 or Qwen.")
        val t = modelManager.tuning.config.value
        val useGpu = t.llmBackend != LlmBackendPref.CPU_ONLY && !gpuHealth.shouldForceCpu(mf.absolutePath)
        val key = LlmEngineKey.forModel(mf, useGpu = useGpu, maxNumTokens = t.llmMaxTokens, enableAudioCpu = true)
        val rep = RepetitionPenaltyConfig(1.05f, 0.20f, 0.20f, 64)
        val ng = NoRepeatNgramConfig(4, 64)
        return engineHolder.withLease("TEXT", key) { lease ->
            com.substream.browser.model.AiTrace.setLlmState(com.substream.browser.model.AiRunState.ACTIVE)
            try {
                val tTurn = System.nanoTime()
                val reply = lease.runTurn(ConversationConfig(samplerConfig = sampler), Contents.of(Content.Text(prompt)), maxOut, thinkCfg, rep, ng)
                val inferMs = (System.nanoTime() - tTurn) / 1_000_000L
                reply to inferMs
            } finally {
                activeBackendLabel = engineHolder.activeBackendLabel
                com.substream.browser.model.AiTrace.recordLlmReady(mf.name, engineHolder.activeBackendLabel)
                com.substream.browser.model.AiTrace.setLlmState(com.substream.browser.model.AiRunState.ON_HOLD)
            }
        }
    }

    private suspend fun runInferTurn(
        prompt: String,
        sampler: SamplerConfig,
        maxOut: Int,
        thinkCfg: ThinkingConfig,
    ): String = runInferTurnTimed(prompt, sampler, maxOut, thinkCfg).first

    /** Pre-warms the active LLM into GPU Ready (ON HOLD) state + runs a 1-token dummy pass so first inference has zero pipeline stutter. */
    suspend fun prewarmIfEnabled() = withContext(llmDispatcher) {
        if (!modelManager.tuning.config.value.gpuPrewarmReady || !isModelAvailable()) return@withContext
        runCatching {
            val mf = modelManager.getActiveLlmModelFile() ?: return@withContext
            if (warmedModelKey == mf.absolutePath) return@withContext
            val t0 = System.nanoTime()
            val t = modelManager.tuning.config.value
            val sampler = SamplerConfig(t.llmTopK, t.llmTopP.toDouble(), t.llmTemperature.toDouble())
            runInferTurn("Hi", sampler, 1, ThinkingConfig(false, 0))
            warmedModelKey = mf.absolutePath
            val warmMs = (System.nanoTime() - t0) / 1_000_000L
            com.substream.browser.model.AiTrace.log("LLM_WARMUP", "1-tok ok warmMs=$warmMs")
            com.substream.browser.model.AiTrace.recordEvent("LM", "LLM_WARMUP", durMs = warmMs, kv = "1-tok ok")
        }.onFailure { e ->
            if (e is CancellationException) throw e
            com.substream.browser.model.AiTrace.log("LLM_WARMUP_ERR", "${e.javaClass.simpleName}: ${e.message?.take(100)}")
        }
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
        val maxOut = com.substream.browser.player.AdaptiveBudgets.llmBatchOutputTokens(
            batchChars = clean.sumOf { it.length },
            lineCount = clean.size,
            thinkingBudget = if (tuning.enableThinking) tuning.thinkingBudgetTokens else 0,
            modelMaxTokens = tuning.llmMaxTokens,
        )
        val paramsStr = "preset=${tuning.preset.label} | backend=${tuning.llmBackend.name} | maxTok=${tuning.llmMaxTokens} | maxOut=$maxOut | " +
            "temp=${tuning.llmTemperature} | topK=${tuning.llmTopK} | topP=${tuning.llmTopP} | think=${tuning.enableThinking} (${tuning.thinkingBudgetTokens}) | " +
            "mtp=${tuning.enableMtpSpeculative} | ctxLines=${prevClean.size} | repPen=1.05 | ngram=4"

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

            val rawMsg = runInferTurn(userPrompt, sampler, maxOut, thinkCfg)
            val parsed = parseNumberedReply(stripThink(rawMsg), clean.size, targetLangCode)
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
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
        append("Preserve all numbers and proper nouns accurately; translate idioms naturally, not literally; keep neutral/masculine singular unless gender is explicit in that line. ")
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
        // Playhead-first micro-batching: emit microSize first, then re-chunk the tail evenly (3, 4, 4...)
        val winSize = tuning.llmWindowSize.coerceIn(2, 10)
        val prioritizedWindows = if (rawPrioritized.isNotEmpty() && rawPrioritized.first().size > microSize) {
            val ordered = rawPrioritized.flatten()
            listOf(ordered.take(microSize)) + ordered.drop(microSize).chunked(winSize)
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
                val thinkCfg = com.google.ai.edge.litertlm.ThinkingConfig(
                    enableThinking = tuning.enableThinking,
                    thinkingTokenBudget = tuning.thinkingBudgetTokens,
                )
                val maxOut = com.substream.browser.player.AdaptiveBudgets.llmBatchOutputTokens(
                    batchChars = windowLines.sumOf { it.length },
                    lineCount = window.size,
                    thinkingBudget = if (tuning.enableThinking) tuning.thinkingBudgetTokens else 0,
                    modelMaxTokens = tuning.llmMaxTokens,
                )
                val (msgStr, elapsedMs) = runInferTurnTimed(userPrompt, sampler, maxOut, thinkCfg)
                val rawReply = stripThink(msgStr)
                if (kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive == false) {
                    com.substream.browser.model.AiTrace.log("LLM_WINDOW_DISCARDED", "stale_cancelled ms=$elapsedMs"); emptyMap()
                } else parseNumberedReply(rawReply, window.size, targetLangCode).also {
                    val ok = it.size == window.size
                    com.substream.browser.model.AiTrace.recordLlmWindow(ok, elapsedMs, tuning.enableThinking)
                    val logMsg = if (ok) "ok ${it.size}/${window.size} ms=$elapsedMs think=${tuning.enableThinking}"
                    else "parsed ${it.size}/${window.size} ms=$elapsedMs len=${rawReply.length} think=${tuning.enableThinking} head=${rawReply.replace('\n', ' ').take(60)}"
                    com.substream.browser.model.AiTrace.log("LLM_WINDOW", logMsg, durMs = elapsedMs)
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

    /** Consumer cleanup only: clears warmup marker; never evicts the shared [LlmEngineHolder]. */
    fun close() {
        warmedModelKey = null
    }
}
