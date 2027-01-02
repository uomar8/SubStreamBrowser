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
    AUTO("Auto", "Best settings for your device's RAM, CPU & GPU", false, 192, 6, 2, 12, 30, 360),
    FAST("Fast", "Quickest startup, no thinking", false, 128, 6, 0, 10, 15, 180),
    BALANCED("Balanced", "Good speed + 2-line context", false, 192, 6, 2, 12, 30, 300),
    QUALITY("Quality (Think)", "Deep thinking + richer context", true, 256, 4, 3, 15, 40, 420),
    MAX_QUALITY("Max Cinema", "Strongest AI, longer pre-buffer", true, 512, 3, 4, 20, 60, 600),
}

enum class LlmBackendPref(val label: String) {
    AUTO("Auto (GPU → CPU)"),
    NPU("NPU → GPU → CPU"),
    GPU_ONLY("GPU (OpenCL)"),
    CPU_ONLY("CPU (XNNPACK)"),
}

enum class SubtitleAudioMode(val label: String) {
    DIRECT_AUDIO_PRO("Direct Audio Pro"),
    TWO_STAGE_WHISPER("Two-Stage (Whisper + LLM)"),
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
    val whisperWindowSec: Int = 12,
    val whisperPreBufferSec: Int = 30,
    val whisperMaxLeadSec: Int = 300,
    val whisperSilenceRms: Int = 60,
    val llmSystemPrompt: String = "",
    val gpuPrewarmReady: Boolean = false,
    val zeroStallWaitOnce: Boolean = true,
    val videoMinBufferSec: Int = 15,
    val translateMinBufferCues: Int = 4,
    val subtitleAudioMode: SubtitleAudioMode = SubtitleAudioMode.DIRECT_AUDIO_PRO,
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

        /** Computes the optimal Auto tuning config directly from DeviceAiProfiler BALANCED baseline (single source of truth). */
        fun forDeviceAuto(profile: DeviceAiProfile): AiTuningConfig {
            val resolved = DeviceAiProfiler.resolveTuning(profile, AiPerformanceProfile.BALANCED)
            return AiTuningConfig(
                autoSelectModels = true,
                llmBackend = if (resolved.llmPreferGpu) LlmBackendPref.AUTO else LlmBackendPref.CPU_ONLY,
                enableMtpSpeculative = false,
                llmMaxTokens = resolved.llmMaxTokens,
                llmWindowSize = resolved.llmLookaheadBatchSize,
                llmContextLines = resolved.llmContextLines,
                whisperThreads = resolved.whisperThreads,
                whisperWindowSec = resolved.whisperWindowSec,
                whisperPreBufferSec = resolved.whisperPreBufferSec,
                whisperMaxLeadSec = resolved.whisperMaxLeadSec,
                // AI-NOTE: Lazy-load LLM on first translation instead of eager startup prewarm (saves ~2,811 gralloc FDs & ~345MB native RAM on MTK OpenCL).
                gpuPrewarmReady = false,
                preset = AiStrengthPreset.AUTO,
                enableThinking = false,
            )
        }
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

    /** Saves real measured buffering parameters from Episode Stream Test so they survive restarts even in AUTO mode. */
    fun saveCalibratedBuffering(videoMinBufSec: Int?, preBufSec: Int, maxLeadSec: Int) {
        val editor = prefs.edit()
            .putBoolean("calibrated_buffering_v1", true)
            .putInt("whisper_prebuf_sec", preBufSec)
            .putInt("whisper_lead_sec", maxLeadSec)
        if (videoMinBufSec != null) editor.putInt("video_min_buf_sec", videoMinBufSec)
        editor.apply()
        update { cur ->
            cur.copy(
                videoMinBufferSec = videoMinBufSec ?: cur.videoMinBufferSec,
                whisperPreBufferSec = preBufSec,
                whisperMaxLeadSec = maxLeadSec,
            )
        }
    }

    fun resetToAuto(profile: DeviceAiProfile = deviceProfile) {
        prefs.edit().remove("calibrated_buffering_v1").apply()
        update {
            backendHealth.clearCpuSafeMode()
            AiTuningConfig.forDeviceAuto(profile)
        }
    }

    fun resetBufferingDefaults(profile: DeviceAiProfile = deviceProfile) {
        prefs.edit().remove("calibrated_buffering_v1").apply()
        val autoBase = AiTuningConfig.forDeviceAuto(profile)
        update { cur ->
            cur.copy(
                zeroStallWaitOnce = true,
                videoMinBufferSec = 15,
                whisperPreBufferSec = autoBase.whisperPreBufferSec,
                whisperMaxLeadSec = autoBase.whisperMaxLeadSec,
                translateMinBufferCues = 4,
                subtitleAudioMode = SubtitleAudioMode.DIRECT_AUDIO_PRO,
            )
        }
    }

    private fun read(): AiTuningConfig {
        val autoBase = AiTuningConfig.forDeviceAuto(deviceProfile)
        if (!prefs.contains("preset")) return autoBase.sanitized()
        val preset = runCatching { AiStrengthPreset.valueOf(prefs.getString("preset", AiStrengthPreset.AUTO.name) ?: AiStrengthPreset.AUTO.name) }
            .getOrDefault(AiStrengthPreset.AUTO)
        val hasCalibration = prefs.getBoolean("calibrated_buffering_v1", false)
        val effective = if (preset == AiStrengthPreset.AUTO) deviceProfile.recommendedPreset else preset
        val backend = runCatching { LlmBackendPref.valueOf(prefs.getString("backend", LlmBackendPref.AUTO.name) ?: LlmBackendPref.AUTO.name) }
            .getOrDefault(LlmBackendPref.AUTO)
        val audioMode = runCatching {
            SubtitleAudioMode.valueOf(prefs.getString("sub_audio_mode", SubtitleAudioMode.DIRECT_AUDIO_PRO.name) ?: SubtitleAudioMode.DIRECT_AUDIO_PRO.name)
        }.getOrDefault(SubtitleAudioMode.DIRECT_AUDIO_PRO)
        val needsLazyPrewarmMigration = preset == AiStrengthPreset.AUTO && !prefs.getBoolean("migrated_lazy_prewarm_v1", false)
        val prewarm = if (needsLazyPrewarmMigration) {
            prefs.edit().putBoolean("gpu_prewarm", false).putBoolean("migrated_lazy_prewarm_v1", true).apply()
            false
        } else {
            prefs.getBoolean("gpu_prewarm", autoBase.gpuPrewarmReady)
        }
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
            llmMaxTokens = if (preset == AiStrengthPreset.AUTO) autoBase.llmMaxTokens else prefs.getInt("max_tokens", autoBase.llmMaxTokens),
            llmWindowSize = prefs.getInt("llm_window", effective.llmWindowSize),
            llmContextLines = prefs.getInt("llm_ctx", effective.llmContextLines),
            whisperThreads = if (preset == AiStrengthPreset.AUTO) autoBase.whisperThreads else prefs.getInt("whisper_threads", autoBase.whisperThreads),
            whisperWindowSec = if (preset == AiStrengthPreset.AUTO) autoBase.whisperWindowSec else prefs.getInt("whisper_win_sec", effective.whisperWindowSec),
            whisperPreBufferSec = if (preset == AiStrengthPreset.AUTO && !hasCalibration) autoBase.whisperPreBufferSec else prefs.getInt("whisper_prebuf_sec", effective.preBufferSec),
            whisperMaxLeadSec = if (preset == AiStrengthPreset.AUTO && !hasCalibration) autoBase.whisperMaxLeadSec else prefs.getInt("whisper_lead_sec", effective.maxLeadSec),
            whisperSilenceRms = prefs.getInt("whisper_rms", autoBase.whisperSilenceRms),
            llmSystemPrompt = prefs.getString("llm_system_prompt", "") ?: "",
            gpuPrewarmReady = prewarm,
            zeroStallWaitOnce = prefs.getBoolean("zero_stall_wait_once", true),
            videoMinBufferSec = prefs.getInt("video_min_buf_sec", 15),
            translateMinBufferCues = prefs.getInt("translate_min_buf_cues", 4),
            subtitleAudioMode = audioMode,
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
            .putBoolean("zero_stall_wait_once", c.zeroStallWaitOnce)
            .putInt("video_min_buf_sec", c.videoMinBufferSec)
            .putInt("translate_min_buf_cues", c.translateMinBufferCues)
            .putString("sub_audio_mode", c.subtitleAudioMode.name)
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
        whisperPreBufferSec = whisperPreBufferSec.coerceIn(5, 120),
        whisperMaxLeadSec = whisperMaxLeadSec.coerceIn(30, 600),
        whisperSilenceRms = whisperSilenceRms.coerceIn(20, 200),
        llmSystemPrompt = llmSystemPrompt.take(500),
        videoMinBufferSec = videoMinBufferSec.coerceIn(5, 120),
        translateMinBufferCues = translateMinBufferCues.coerceIn(1, 20),
    )
}
