package com.substream.browser.ai

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AiStrengthPreset(
    val label: String,
    val subtitle: String,
    val enableThinking: Boolean,
    val thinkingBudget: Int,
    val llmWindowSize: Int,
    val llmContextLines: Int,
    val whisperWindowSec: Int,
    val preBufferSec: Int,
    val maxLeadSec: Int,
) {
    AUTO("Auto", "Best settings for your device's RAM, CPU & GPU", false, 192, 6, 2, 10, 15, 90),
    FAST("Fast", "Quickest startup, no thinking", false, 128, 6, 0, 10, 10, 60),
    BALANCED("Balanced", "Good speed + 2-line context", false, 192, 6, 2, 10, 15, 90),
    QUALITY("Quality (Think)", "Deep thinking + richer context", true, 256, 4, 3, 15, 25, 120),
    MAX_QUALITY("Max Cinema", "Strongest AI, longer pre-buffer", true, 512, 3, 4, 20, 35, 180),
}

enum class LlmBackendPref(val label: String) {
    AUTO("Auto (GPU → CPU)"),
    NPU("NPU → GPU → CPU"),
    GPU_ONLY("GPU (OpenCL)"),
    CPU_ONLY("CPU (XNNPACK)"),
}

data class AiTuningConfig(
    val preset: AiStrengthPreset = AiStrengthPreset.AUTO,
    val autoSelectModels: Boolean = true,
    val llmBackend: LlmBackendPref = LlmBackendPref.AUTO,
    val enableMtpSpeculative: Boolean = false,
    val enableThinking: Boolean = false,
    val thinkingBudgetTokens: Int = 256,
    val llmTemperature: Float = 0.25f,
    val llmTopK: Int = 40,
    val llmTopP: Float = 0.90f,
    val llmMaxTokens: Int = 1024,
    val llmWindowSize: Int = 6,
    val llmContextLines: Int = 2,
    val whisperThreads: Int = 4,
    val whisperWindowSec: Int = 10,
    val whisperPreBufferSec: Int = 15,
    val whisperMaxLeadSec: Int = 90,
    val whisperSilenceRms: Int = 60,
    val llmSystemPrompt: String = "",
    val gpuPrewarmReady: Boolean = true,
) {
    fun withPreset(p: AiStrengthPreset): AiTuningConfig = copy(
        preset = p,
        enableThinking = p.enableThinking,
        thinkingBudgetTokens = p.thinkingBudget,
        llmWindowSize = p.llmWindowSize,
        llmContextLines = p.llmContextLines,
        whisperWindowSec = p.whisperWindowSec,
        whisperPreBufferSec = p.preBufferSec,
        whisperMaxLeadSec = p.maxLeadSec,
    )

    companion object {
        const val DEFAULT_SYSTEM_PROMPT =
            "Translate naturally for movie subtitles in {lang}. Keep idioms natural, concise, and faithful to tone."

        val PROMPT_PRESETS: List<Pair<String, String>> = listOf(
            "Default" to "",
            "Natural Arabic" to "Translate into natural, fluent modern Arabic movie subtitles. Avoid literal word-for-word phrasing.",
            "Anime / Casual" to "Translate into expressive, casual {lang} dialogue suitable for anime and comedy.",
            "Formal / Doc" to "Translate into clear, accurate, formal {lang} suitable for documentaries and news.",
        )

        /** Computes the optimal Auto tuning config for the detected device hardware tier (fast, real-time, low-RAM). */
        fun forDeviceAuto(profile: DeviceAiProfile): AiTuningConfig = AiTuningConfig(
            autoSelectModels = true,
            llmBackend = LlmBackendPref.AUTO,
            enableMtpSpeculative = false,
            llmMaxTokens = 1024,
            whisperThreads = profile.recommendedThreads,
            gpuPrewarmReady = profile.tier == DeviceAiTier.HIGH && profile.hasOpenClGpu,
        ).withPreset(profile.recommendedPreset).copy(
            preset = AiStrengthPreset.AUTO,
            // AI-NOTE: Keep Auto real-time (~2-3s/batch) with think=false; users can pick Quality (Think) / Max Cinema for deep thinking.
            enableThinking = false,
        )
    }
}

/**
 * AI-NOTE: Pure-Kotlin SharedPreferences store for AI strength presets & fine-grained LLM/Whisper
 * parameters. Lives in leaf package `ai/` so all AI engines can read it without boundary violations.
 */
class AiTuningPrefs(
    context: Context,
    private val deviceProfile: DeviceAiProfile,
) {
    private val prefs = context.applicationContext.getSharedPreferences("substream_ai_tuning", Context.MODE_PRIVATE)
    private val backendHealth = LocalBackendHealth(context)
    private val _config = MutableStateFlow(read())
    val config: StateFlow<AiTuningConfig> = _config.asStateFlow()

    fun update(transform: (AiTuningConfig) -> AiTuningConfig) {
        val next = transform(_config.value).sanitized()
        if (next != _config.value) {
            _config.value = next
            write(next)
            com.substream.browser.model.AiTrace.log(
                "SETTINGS_AI",
                "preset=${next.preset.name} autoModel=${next.autoSelectModels} backend=${next.llmBackend.name} " +
                    "prewarm=${next.gpuPrewarmReady} mtp=${next.enableMtpSpeculative} think=${next.enableThinking} wT=${next.whisperThreads}",
            )
        }
    }

    fun applyPreset(preset: AiStrengthPreset) = update { current ->
        if (preset == AiStrengthPreset.AUTO) {
            backendHealth.clearCpuSafeMode()
            AiTuningConfig.forDeviceAuto(deviceProfile).copy(
                autoSelectModels = current.autoSelectModels,
                llmSystemPrompt = current.llmSystemPrompt,
            )
        } else {
            current.withPreset(preset)
        }
    }

    fun applyPerformanceProfile(profile: AiPerformanceProfile) = update { current ->
        val r = DeviceAiProfiler.resolveTuning(deviceProfile, profile)
        current.copy(
            preset = when (profile) {
                AiPerformanceProfile.FAST -> AiStrengthPreset.FAST
                AiPerformanceProfile.BALANCED -> AiStrengthPreset.BALANCED
                AiPerformanceProfile.MAX_QUALITY -> AiStrengthPreset.MAX_QUALITY
            },
            llmBackend = if (r.llmPreferGpu) LlmBackendPref.AUTO else LlmBackendPref.CPU_ONLY,
            enableThinking = r.llmEnableThinking,
            thinkingBudgetTokens = r.llmThinkingBudget,
            llmMaxTokens = r.llmMaxTokens,
            llmWindowSize = r.llmLookaheadBatchSize,
            llmContextLines = r.llmContextLines,
            whisperThreads = r.whisperThreads,
            whisperWindowSec = r.whisperWindowSec,
            whisperPreBufferSec = r.whisperPreBufferSec,
            whisperMaxLeadSec = r.whisperMaxLeadSec,
            gpuPrewarmReady = r.llmKeepWarmWithWhisper,
        )
    }

    fun resetToAuto(profile: DeviceAiProfile = deviceProfile) = update {
        backendHealth.clearCpuSafeMode()
        AiTuningConfig.forDeviceAuto(profile)
    }

    private fun read(): AiTuningConfig {
        val autoBase = AiTuningConfig.forDeviceAuto(deviceProfile)
        if (!prefs.contains("preset")) return autoBase.sanitized()
        val preset = runCatching { AiStrengthPreset.valueOf(prefs.getString("preset", AiStrengthPreset.AUTO.name) ?: AiStrengthPreset.AUTO.name) }
            .getOrDefault(AiStrengthPreset.AUTO)
        val effective = if (preset == AiStrengthPreset.AUTO) deviceProfile.recommendedPreset else preset
        val backend = runCatching { LlmBackendPref.valueOf(prefs.getString("backend", LlmBackendPref.AUTO.name) ?: LlmBackendPref.AUTO.name) }
            .getOrDefault(LlmBackendPref.AUTO)
        return AiTuningConfig(
            preset = preset,
            autoSelectModels = prefs.getBoolean("auto_models", autoBase.autoSelectModels),
            llmBackend = backend,
            enableMtpSpeculative = prefs.getBoolean("mtp", autoBase.enableMtpSpeculative),
            enableThinking = prefs.getBoolean("thinking", if (preset == AiStrengthPreset.AUTO) autoBase.enableThinking else effective.enableThinking),
            thinkingBudgetTokens = prefs.getInt("think_budget", effective.thinkingBudget),
            llmTemperature = prefs.getFloat("temp", autoBase.llmTemperature),
            llmTopK = prefs.getInt("topk", autoBase.llmTopK),
            llmTopP = prefs.getFloat("topp", autoBase.llmTopP),
            llmMaxTokens = prefs.getInt("max_tokens", autoBase.llmMaxTokens),
            llmWindowSize = prefs.getInt("llm_window", effective.llmWindowSize),
            llmContextLines = prefs.getInt("llm_ctx", effective.llmContextLines),
            whisperThreads = prefs.getInt("whisper_threads", autoBase.whisperThreads),
            whisperWindowSec = prefs.getInt("whisper_win_sec", effective.whisperWindowSec),
            whisperPreBufferSec = prefs.getInt("whisper_prebuf_sec", effective.preBufferSec),
            whisperMaxLeadSec = prefs.getInt("whisper_lead_sec", effective.maxLeadSec),
            whisperSilenceRms = prefs.getInt("whisper_rms", autoBase.whisperSilenceRms),
            llmSystemPrompt = prefs.getString("llm_system_prompt", "") ?: "",
            gpuPrewarmReady = prefs.getBoolean("gpu_prewarm", autoBase.gpuPrewarmReady),
        ).sanitized()
    }

    private fun write(c: AiTuningConfig) {
        prefs.edit()
            .putString("preset", c.preset.name)
            .putBoolean("auto_models", c.autoSelectModels)
            .putString("backend", c.llmBackend.name)
            .putBoolean("mtp", c.enableMtpSpeculative)
            .putBoolean("thinking", c.enableThinking)
            .putInt("think_budget", c.thinkingBudgetTokens)
            .putFloat("temp", c.llmTemperature)
            .putInt("topk", c.llmTopK)
            .putFloat("topp", c.llmTopP)
            .putInt("max_tokens", c.llmMaxTokens)
            .putInt("llm_window", c.llmWindowSize)
            .putInt("llm_ctx", c.llmContextLines)
            .putInt("whisper_threads", c.whisperThreads)
            .putInt("whisper_win_sec", c.whisperWindowSec)
            .putInt("whisper_prebuf_sec", c.whisperPreBufferSec)
            .putInt("whisper_lead_sec", c.whisperMaxLeadSec)
            .putInt("whisper_rms", c.whisperSilenceRms)
            .putString("llm_system_prompt", c.llmSystemPrompt)
            .putBoolean("gpu_prewarm", c.gpuPrewarmReady)
            .apply()
    }

    private fun AiTuningConfig.sanitized(): AiTuningConfig = copy(
        thinkingBudgetTokens = thinkingBudgetTokens.coerceIn(64, 1024),
        llmTemperature = llmTemperature.coerceIn(0f, 1.2f),
        llmTopK = llmTopK.coerceIn(1, 100),
        llmTopP = llmTopP.coerceIn(0.5f, 1.0f),
        llmMaxTokens = llmMaxTokens.coerceIn(1024, 4096),
        llmWindowSize = llmWindowSize.coerceIn(2, 10),
        llmContextLines = llmContextLines.coerceIn(0, 5),
        whisperThreads = whisperThreads.coerceIn(2, 8),
        whisperWindowSec = whisperWindowSec.coerceIn(5, 25),
        whisperPreBufferSec = whisperPreBufferSec.coerceIn(5, 60),
        whisperMaxLeadSec = whisperMaxLeadSec.coerceIn(30, 240),
        whisperSilenceRms = whisperSilenceRms.coerceIn(20, 200),
        llmSystemPrompt = llmSystemPrompt.take(500),
    )
}
