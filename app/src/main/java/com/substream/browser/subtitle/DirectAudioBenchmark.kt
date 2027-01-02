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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class DirectAudioTestResult(
    val modelName: String,
    val backendLabel: String,
    val audioDurMs: Long,
    val initMs: Long,
    val warmupMs: Long,
    val inferMs: Long,
    val rtf: Double,
    val sixSecInferMs: Long = 0L,
    val sixSecRtf: Double = 0.0,
    val srcText: String = "",
    val trText: String = "",
    val skipped: Boolean = false,
    val outputText: String,
    val error: String? = null,
)

/**
 * Benchmarks Gemma 4 E2B Direct Audio Pro (single-pass Dual-Line SRC:/TR:/[SKIP])
 * through the shared [LlmEngineHolder] so Settings tests NEVER spawn a second OpenCL context.
 */
object DirectAudioBenchmark {

    @OptIn(ExperimentalApi::class)
    suspend fun runSampleTest(
        context: Context,
        modelManager: AiModelManager,
        engineHolder: LlmEngineHolder,
        langDisplayName: String,
        assetName: String = "whisper_test_sample.wav",
    ): DirectAudioTestResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val modelFile = modelManager.getActiveLlmModelFile()
            ?: return@withContext DirectAudioTestResult(
                modelName = "None", backendLabel = "None", audioDurMs = 0L,
                initMs = 0L, warmupMs = 0L, inferMs = 0L, rtf = 0.0, outputText = "",
                error = "No Local LLM (.litertlm) downloaded.",
            )

        val wavBytes = runCatching { appCtx.assets.open(assetName).use { it.readBytes() } }
            .getOrElse { e ->
                return@withContext DirectAudioTestResult(
                    modelFile.name, "None", 0L, 0L, 0L, 0L, 0.0, outputText = "",
                    error = "Missing asset $assetName: ${e.message}",
                )
            }
        val parsedWav = WavParser.parseHeader(wavBytes).getOrElse { e ->
            return@withContext DirectAudioTestResult(
                modelFile.name, "None", 0L, 0L, 0L, 0L, 0.0, outputText = "",
                error = "Invalid WAV $assetName: ${e.message}",
            )
        }
        val audioDurMs = parsedWav.durationMs.coerceAtLeast(1_000L)
        val sixDurMs = minOf(audioDurMs, 6_000L).coerceAtLeast(1_000L)

        // Write clean canonical 44-byte WAVs (no FFmpeg LIST/INFO metadata chunk)
        val wavFile = File(appCtx.cacheDir, "gemma_direct_audio_test.wav")
        wavFile.writeBytes(WavParser.buildCanonicalWav(wavBytes, parsedWav, maxMs = audioDurMs))
        val sixSecWavFile = File(appCtx.cacheDir, "gemma_direct_audio_6s.wav")
        sixSecWavFile.writeBytes(WavParser.buildCanonicalWav(wavBytes, parsedWav, maxMs = sixDurMs))

        val tuning = modelManager.tuning.config.value
        val gpuHealth = LocalBackendHealth(appCtx)
        val useGpu = tuning.llmBackend != LlmBackendPref.CPU_ONLY && !gpuHealth.shouldForceCpu(modelFile.absolutePath)
        val key = LlmEngineKey.forModel(modelFile, useGpu = useGpu, maxNumTokens = tuning.llmMaxTokens, enableAudioCpu = true)

        var backendLabel = "Idle"
        var initMs = 0L
        var warmupMs = 0L
        var inferMs = 0L
        var sixSecInferMs = 0L
        var stage = "init"

        try {
            val tInit = System.nanoTime()
            AiTrace.setLlmState(AiRunState.LOADING)
            val prompt = "Listen to the audio.\n" +
                "If it is only music, singing, or noise with no spoken dialogue, output ONLY: [SKIP]\n" +
                "Otherwise output exactly two lines:\n" +
                "SRC: <exact spoken words in original language, with proper punctuation (. , ? !)>\n" +
                "TR: <natural, concise $langDisplayName subtitle; insert | at natural pause or speaker breaks>"
            val tuning = modelManager.tuning.config.value
            val sampler = SamplerConfig(
                topK = tuning.llmTopK,
                topP = tuning.llmTopP.toDouble(),
                temperature = tuning.llmTemperature.toDouble().coerceAtMost(0.4),
            )
            val maxOut6 = com.substream.browser.player.AdaptiveBudgets.audioMaxOutputTokens(sixDurMs / 1000.0, true, tuning.llmMaxTokens)
            val maxOutFull = com.substream.browser.player.AdaptiveBudgets.audioMaxOutputTokens(audioDurMs / 1000.0, true, tuning.llmMaxTokens)
            val thinkOff = ThinkingConfig(enableThinking = false, thinkingTokenBudget = 0)
            val convCfg = ConversationConfig(samplerConfig = sampler)
            val fullContents = Contents.of(Content.AudioFile(wavFile.absolutePath), Content.Text(prompt))
            val sixSecContents = Contents.of(Content.AudioFile(sixSecWavFile.absolutePath), Content.Text(prompt))

            val outText = engineHolder.withLease("BENCHMARK", key, idleTimeoutMs = 5_000L) { lease ->
                initMs = (System.nanoTime() - tInit) / 1_000_000L
                backendLabel = engineHolder.activeBackendLabel
                AiTrace.recordLlmReady(modelFile.name, backendLabel)
                AiTrace.setLlmState(AiRunState.ACTIVE)
                try {
                    // 1. Unmeasured warmup (compiles OpenCL audio/decode graphs before timing)
                    stage = "warmup6s"
                    val tWarm = System.nanoTime()
                    lease.runTurn(convCfg, sixSecContents, maxOutputToken = maxOut6, thinkingConfig = thinkOff)
                    warmupMs = (System.nanoTime() - tWarm) / 1_000_000L

                    // 2. Timed 6s VAD-window Dual-Line pass
                    stage = "infer6s"
                    val tSix = System.nanoTime()
                    lease.runTurn(convCfg, sixSecContents, maxOutputToken = maxOut6, thinkingConfig = thinkOff)
                    sixSecInferMs = (System.nanoTime() - tSix) / 1_000_000L

                    // 3. Timed full 11s Dual-Line pass
                    stage = "infer11s"
                    val tInfer = System.nanoTime()
                    val reply = lease.runTurn(convCfg, fullContents, maxOutputToken = maxOutFull, thinkingConfig = thinkOff).trim()
                    inferMs = (System.nanoTime() - tInfer) / 1_000_000L
                    reply
                } finally {
                    AiTrace.setLlmState(AiRunState.ON_HOLD)
                }
            }

            val rtf = inferMs.toDouble() / audioDurMs.toDouble()
            val sixRtf = sixSecInferMs.toDouble() / sixDurMs.toDouble()
            val parsed = VadValleyCueAligner.parseDualLineOutput(outText)
            AiTrace.recordLlmWindow(ok = true, elapsedMs = inferMs, thinkOn = false)
            AiTrace.log(
                "DIRECT_AUDIO_BENCH",
                "model=${modelFile.name} backend=$backendLabel init=${initMs}ms warm=${warmupMs}ms " +
                    "infer11=${inferMs}ms(${"%.2f".format(rtf)}x) infer6=${sixSecInferMs}ms(${"%.2f".format(sixRtf)}x) skip=${parsed.skipped}",
            )
            DirectAudioTestResult(
                modelName = modelFile.name,
                backendLabel = backendLabel,
                audioDurMs = audioDurMs,
                initMs = initMs,
                warmupMs = warmupMs,
                inferMs = inferMs,
                rtf = rtf,
                sixSecInferMs = sixSecInferMs,
                sixSecRtf = sixRtf,
                srcText = parsed.src,
                trText = parsed.tr,
                skipped = parsed.skipped,
                outputText = outText,
            )
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            AiTrace.recordLlmWindow(ok = false, elapsedMs = 0L, thinkOn = false, err = "${t.javaClass.simpleName}@$stage")
            DirectAudioTestResult(
                modelName = modelFile.name,
                backendLabel = backendLabel,
                audioDurMs = audioDurMs,
                initMs = initMs,
                warmupMs = warmupMs,
                inferMs = inferMs,
                rtf = 0.0,
                outputText = "",
                error = "Failed at $stage: ${t.javaClass.simpleName}: ${t.message?.take(140)}",
            )
        }
    }
}
