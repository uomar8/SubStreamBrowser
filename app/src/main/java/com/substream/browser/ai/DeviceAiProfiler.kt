package com.substream.browser.ai

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

enum class DeviceAiTier(val label: String) {
    LOW("Entry (≤4 GB RAM)"),
    MID("Mid-Range (5–7 GB RAM)"),
    HIGH("Flagship (8+ GB RAM)"),
}

enum class AiPerformanceProfile(val label: String) {
    FAST("Fast"),
    BALANCED("Balanced"),
    MAX_QUALITY("Max Quality"),
}

data class ResolvedAiTuning(
    val profile: AiPerformanceProfile,
    val llmPreferGpu: Boolean,
    val llmMicroBatchSize: Int,
    val llmLookaheadBatchSize: Int,
    val llmContextLines: Int,
    val llmEnableThinking: Boolean,
    val llmThinkingBudget: Int,
    val llmMaxTokens: Int,
    val llmKeepWarmWithWhisper: Boolean,
    val whisperThreads: Int,
    val whisperWindowSec: Int,
    val whisperPreBufferSec: Int,
    val whisperMaxLeadSec: Int,
    val whisperKeepWarm: Boolean,
    val ocrMaxWidthPx: Int,
    val ocrMinIntervalMs: Long,
    val ocrPreprocessMode: OcrPreprocessMode,
    val ocrKeepWarm: Boolean,
) {
    fun toSummaryString(): String =
        "profile=${profile.name} | LLM(gpu=$llmPreferGpu,micro=$llmMicroBatchSize,batch=$llmLookaheadBatchSize,ctx=$llmContextLines,maxTok=$llmMaxTokens,think=$llmEnableThinking,warm=$llmKeepWarmWithWhisper) | " +
            "Whisper(t=$whisperThreads,win=${whisperWindowSec}s,pre=${whisperPreBufferSec}s,lead=${whisperMaxLeadSec}s,warm=$whisperKeepWarm) | " +
            "OCR(w=$ocrMaxWidthPx,gap=${ocrMinIntervalMs}ms,prep=${ocrPreprocessMode.name},warm=$ocrKeepWarm)"
}

data class DeviceAiProfile(
    val totalRamMb: Long,
    val freeRamMb: Long,
    val cpuCores: Int,
    val hasOpenClGpu: Boolean,
    val tier: DeviceAiTier,
    val recommendedLlmId: String,
    val recommendedWhisperId: String,
    val recommendedPreset: AiStrengthPreset,
    val recommendedThreads: Int,
    val bigCores: Int = cpuCores.coerceAtMost(4),
    val isLowRamDevice: Boolean = false,
    val socModel: String = "unknown",
    val gpuCrashSafeMode: Boolean = false,
) {
    val summaryText: String
        get() {
            val ramGb = totalRamMb / 1024.0
            val freeGb = freeRamMb / 1024.0
            val gpu = when {
                gpuCrashSafeMode -> "CPU Safe Mode (GPU marker)"
                hasOpenClGpu -> "GPU OpenCL"
                else -> "CPU only"
            }
            val socPart = if (socModel != "unknown" && socModel.isNotBlank()) " · $socModel" else ""
            return String.format(
                java.util.Locale.US,
                "%.1f GB RAM (%.1f GB free%s) · %d cores (%d big)%s · %s · %s",
                ramGb,
                freeGb,
                if (isLowRamDevice) ", lowRam" else "",
                cpuCores,
                bigCores,
                socPart,
                gpu,
                tier.label,
            )
        }
}

/**
 * AI-NOTE: Pure-Kotlin hardware profiler for Auto AI model selection & per-engine tuning.
 * Kept in leaf package `ai/` with pure [classify] and [resolveTuning] methods for JVM unit tests.
 */
object DeviceAiProfiler {

    private val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val probeStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile
    private var liveThermalStatus: Int = 0
    private val thermalListenerRegistered = java.util.concurrent.atomic.AtomicBoolean(false)

    @Volatile
    var cachedProfile: DeviceAiProfile? = null
        private set

    /** Fires a one-shot background hardware probe on Dispatchers.IO without blocking the Main thread. */
    fun inspectAsync(context: Context) {
        if (cachedProfile != null || !probeStarted.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        registerThermalListenerIfNeeded(appCtx)
        probeScope.launch {
            runCatching { cachedProfile = inspect(appCtx) }
                .onFailure { probeStarted.set(false) }
        }
    }

    private fun registerThermalListenerIfNeeded(appCtx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        if (!thermalListenerRegistered.compareAndSet(false, true)) return
        runCatching {
            val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm == null) {
                thermalListenerRegistered.set(false)
                return
            }
            liveThermalStatus = pm.currentThermalStatus
            pm.addThermalStatusListener { status -> liveThermalStatus = status }
        }.onFailure {
            thermalListenerRegistered.set(false)
        }
    }

    /** Returns adaptive prefetch pacing delay (0 ms under normal/light/moderate temps). */
    fun thermalPaceMs(context: Context): Long {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0L
        registerThermalListenerIfNeeded(context.applicationContext)
        val st = liveThermalStatus
        return when {
            st >= PowerManager.THERMAL_STATUS_CRITICAL -> 1200L
            st >= PowerManager.THERMAL_STATUS_SEVERE -> 400L
            else -> 0L
        }
    }

    fun inspect(context: Context): DeviceAiProfile {
        val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mi)
        val totalRamMb = (mi.totalMem / (1024L * 1024L)).coerceAtLeast(2048L)
        val freeRamMb = (mi.availMem / (1024L * 1024L)).coerceAtLeast(256L)
        val isLowRam = am?.isLowRamDevice ?: false
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        val bigCores = detectBigCores(cores)
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { Build.SOC_MODEL }.getOrDefault("unknown").ifBlank { "unknown" }
        } else "unknown"
        val hasOpenCl = listOf(
            "/vendor/lib64/libOpenCL.so",
            "/system/vendor/lib64/libOpenCL.so",
            "/vendor/lib64/libOpenCL-pixel.so",
            "/system/lib64/libOpenCL.so",
        ).any { runCatching { File(it).exists() }.getOrDefault(false) }
        val gpuCrashSafe = runCatching { LocalBackendHealth(context).hasAnyCpuSafeMode() }.getOrDefault(false)
        return classify(totalRamMb, freeRamMb, cores, hasOpenCl, bigCores, isLowRam, soc, gpuCrashSafe)
            .also { cachedProfile = it }
    }

    private fun detectBigCores(totalCores: Int): Int = runCatching {
        val freqs = (0 until totalCores).mapNotNull { idx ->
            val f = File("/sys/devices/system/cpu/cpu$idx/cpufreq/cpuinfo_max_freq")
            if (f.canRead()) f.readText().trim().toLongOrNull() else null
        }
        if (freqs.size < 2) return@runCatching totalCores.coerceAtMost(4)
        val maxF = freqs.max()
        val threshold = (maxF * 0.72).toLong()
        freqs.count { it >= threshold }.coerceIn(2, totalCores)
    }.getOrDefault(totalCores.coerceAtMost(4))

    internal fun classify(
        totalRamMb: Long,
        freeRamMb: Long,
        cpuCores: Int,
        hasOpenClGpu: Boolean,
        bigCores: Int = cpuCores.coerceAtMost(4),
        isLowRamDevice: Boolean = false,
        socModel: String = "unknown",
        gpuCrashSafeMode: Boolean = false,
    ): DeviceAiProfile {
        val hasStrongCompute = hasOpenClGpu && !gpuCrashSafeMode && cpuCores >= 8 && bigCores >= 4
        val tier = when {
            isLowRamDevice || totalRamMb < 4500L -> DeviceAiTier.LOW
            totalRamMb >= 7500L || (totalRamMb >= 6500L && hasStrongCompute) -> DeviceAiTier.HIGH
            totalRamMb >= 4800L -> DeviceAiTier.MID
            else -> DeviceAiTier.LOW
        }
        val recLlm = when {
            totalRamMb >= 14_000L && hasOpenClGpu && !gpuCrashSafeMode -> "gemma4_e4b_it"
            tier == DeviceAiTier.HIGH && hasOpenClGpu && !gpuCrashSafeMode -> "gemma4_e2b_it"
            else -> "qwen3_0_6b"
        }
        val recWhisper = when {
            tier == DeviceAiTier.HIGH && cpuCores >= 8 -> "whisper_small_q5"
            tier != DeviceAiTier.LOW && cpuCores >= 6 -> "whisper_base_q5"
            else -> "whisper_tiny"
        }
        val recPreset = when (tier) {
            DeviceAiTier.HIGH -> AiStrengthPreset.QUALITY
            DeviceAiTier.MID -> AiStrengthPreset.BALANCED
            DeviceAiTier.LOW -> AiStrengthPreset.FAST
        }
        val recThreads = when {
            cpuCores >= 8 && bigCores >= 5 -> bigCores.coerceIn(2, 6)
            cpuCores >= 6 -> bigCores.coerceIn(2, 4)
            else -> 2
        }
        return DeviceAiProfile(
            totalRamMb = totalRamMb,
            freeRamMb = freeRamMb,
            cpuCores = cpuCores,
            hasOpenClGpu = hasOpenClGpu,
            tier = tier,
            recommendedLlmId = recLlm,
            recommendedWhisperId = recWhisper,
            recommendedPreset = recPreset,
            recommendedThreads = recThreads,
            bigCores = bigCores,
            isLowRamDevice = isLowRamDevice,
            socModel = socModel,
            gpuCrashSafeMode = gpuCrashSafeMode,
        )
    }

    /** Pure per-engine tuning resolver combining hardware tier + user performance profile. */
    fun resolveTuning(
        device: DeviceAiProfile,
        profile: AiPerformanceProfile = AiPerformanceProfile.BALANCED,
    ): ResolvedAiTuning {
        val canGpu = device.hasOpenClGpu && !device.gpuCrashSafeMode
        val flagshipMaxTok = com.substream.browser.player.AdaptiveBudgets.llmContextBudgetTokens(
            availRamMb = device.freeRamMb.coerceAtLeast(device.totalRamMb / 3L),
            canGpu = canGpu,
            lowMemory = device.isLowRamDevice,
        )
        val keepBothWarm = device.freeRamMb >= 2048L
        return when (device.tier) {
            DeviceAiTier.LOW -> when (profile) {
                AiPerformanceProfile.FAST -> ResolvedAiTuning(
                    profile, llmPreferGpu = false, llmMicroBatchSize = 2, llmLookaheadBatchSize = 4, llmContextLines = 0,
                    llmEnableThinking = false, llmThinkingBudget = 128, llmMaxTokens = 1024, llmKeepWarmWithWhisper = false,
                    whisperThreads = 2, whisperWindowSec = 8, whisperPreBufferSec = 15, whisperMaxLeadSec = 90, whisperKeepWarm = false,
                    ocrMaxWidthPx = 800, ocrMinIntervalMs = 250L, ocrPreprocessMode = OcrPreprocessMode.NONE, ocrKeepWarm = false,
                )
                AiPerformanceProfile.BALANCED -> ResolvedAiTuning(
                    profile, llmPreferGpu = false, llmMicroBatchSize = 2, llmLookaheadBatchSize = 4, llmContextLines = 1,
                    llmEnableThinking = false, llmThinkingBudget = 128, llmMaxTokens = 1024, llmKeepWarmWithWhisper = false,
                    whisperThreads = 2, whisperWindowSec = 10, whisperPreBufferSec = 20, whisperMaxLeadSec = 120, whisperKeepWarm = false,
                    ocrMaxWidthPx = 960, ocrMinIntervalMs = 150L, ocrPreprocessMode = OcrPreprocessMode.NONE, ocrKeepWarm = false,
                )
                AiPerformanceProfile.MAX_QUALITY -> ResolvedAiTuning(
                    profile, llmPreferGpu = false, llmMicroBatchSize = 3, llmLookaheadBatchSize = 6, llmContextLines = 2,
                    llmEnableThinking = false, llmThinkingBudget = 192, llmMaxTokens = 1024, llmKeepWarmWithWhisper = false,
                    whisperThreads = 3, whisperWindowSec = 15, whisperPreBufferSec = 30, whisperMaxLeadSec = 180, whisperKeepWarm = false,
                    ocrMaxWidthPx = 1280, ocrMinIntervalMs = 50L, ocrPreprocessMode = OcrPreprocessMode.AUTO, ocrKeepWarm = true,
                )
            }
            DeviceAiTier.MID -> when (profile) {
                AiPerformanceProfile.FAST -> ResolvedAiTuning(
                    profile, llmPreferGpu = false, llmMicroBatchSize = 2, llmLookaheadBatchSize = 4, llmContextLines = 0,
                    llmEnableThinking = false, llmThinkingBudget = 128, llmMaxTokens = 1024, llmKeepWarmWithWhisper = false,
                    whisperThreads = 2, whisperWindowSec = 8, whisperPreBufferSec = 15, whisperMaxLeadSec = 120, whisperKeepWarm = false,
                    ocrMaxWidthPx = 960, ocrMinIntervalMs = 150L, ocrPreprocessMode = OcrPreprocessMode.NONE, ocrKeepWarm = false,
                )
                AiPerformanceProfile.BALANCED -> ResolvedAiTuning(
                    profile, llmPreferGpu = canGpu, llmMicroBatchSize = 3, llmLookaheadBatchSize = 6, llmContextLines = 2,
                    llmEnableThinking = false, llmThinkingBudget = 192, llmMaxTokens = 1024, llmKeepWarmWithWhisper = false,
                    whisperThreads = device.recommendedThreads, whisperWindowSec = 10, whisperPreBufferSec = 25, whisperMaxLeadSec = 240, whisperKeepWarm = true,
                    ocrMaxWidthPx = 1280, ocrMinIntervalMs = 50L, ocrPreprocessMode = OcrPreprocessMode.AUTO, ocrKeepWarm = true,
                )
                AiPerformanceProfile.MAX_QUALITY -> ResolvedAiTuning(
                    profile, llmPreferGpu = canGpu, llmMicroBatchSize = 3, llmLookaheadBatchSize = 6, llmContextLines = 3,
                    llmEnableThinking = true, llmThinkingBudget = 192, llmMaxTokens = 1024, llmKeepWarmWithWhisper = keepBothWarm,
                    whisperThreads = device.recommendedThreads.coerceAtLeast(4), whisperWindowSec = 15, whisperPreBufferSec = 35, whisperMaxLeadSec = 360, whisperKeepWarm = true,
                    ocrMaxWidthPx = 1440, ocrMinIntervalMs = 0L, ocrPreprocessMode = OcrPreprocessMode.AUTO, ocrKeepWarm = true,
                )
            }
            DeviceAiTier.HIGH -> when (profile) {
                AiPerformanceProfile.FAST -> ResolvedAiTuning(
                    profile, llmPreferGpu = canGpu, llmMicroBatchSize = 2, llmLookaheadBatchSize = 6, llmContextLines = 1,
                    llmEnableThinking = false, llmThinkingBudget = 128, llmMaxTokens = 1024, llmKeepWarmWithWhisper = keepBothWarm,
                    whisperThreads = device.recommendedThreads.coerceAtMost(4), whisperWindowSec = 8, whisperPreBufferSec = 15, whisperMaxLeadSec = 180, whisperKeepWarm = true,
                    ocrMaxWidthPx = 960, ocrMinIntervalMs = 100L, ocrPreprocessMode = OcrPreprocessMode.AUTO, ocrKeepWarm = true,
                )
                AiPerformanceProfile.BALANCED -> ResolvedAiTuning(
                    profile, llmPreferGpu = canGpu, llmMicroBatchSize = 3, llmLookaheadBatchSize = 6, llmContextLines = 2,
                    llmEnableThinking = false, llmThinkingBudget = 192, llmMaxTokens = flagshipMaxTok, llmKeepWarmWithWhisper = keepBothWarm,
                    whisperThreads = device.recommendedThreads, whisperWindowSec = 12, whisperPreBufferSec = 30, whisperMaxLeadSec = 360, whisperKeepWarm = true,
                    ocrMaxWidthPx = 1280, ocrMinIntervalMs = 150L, ocrPreprocessMode = OcrPreprocessMode.AUTO, ocrKeepWarm = true,
                )
                AiPerformanceProfile.MAX_QUALITY -> ResolvedAiTuning(
                    profile, llmPreferGpu = canGpu, llmMicroBatchSize = 4, llmLookaheadBatchSize = 8, llmContextLines = 4,
                    llmEnableThinking = true, llmThinkingBudget = 256, llmMaxTokens = flagshipMaxTok, llmKeepWarmWithWhisper = keepBothWarm,
                    whisperThreads = device.bigCores.coerceIn(2, 6), whisperWindowSec = 18, whisperPreBufferSec = 45, whisperMaxLeadSec = 600, whisperKeepWarm = true,
                    ocrMaxWidthPx = 1600, ocrMinIntervalMs = 0L, ocrPreprocessMode = OcrPreprocessMode.ENHANCE_CONTRAST, ocrKeepWarm = true,
                )
            }
        }
    }

    /** Reads live (availRamMb, lowMemory) from ActivityManager. */
    fun readMemoryInfo(context: Context): Pair<Long, Boolean> {
        val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 2048L to false
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return (mi.availMem / (1024L * 1024L)) to mi.lowMemory
    }

    /** Single-sourced OS thermal + RAM reader feeding ThermalGovernor.evaluateCalibrated(). */
    fun readCalibratedThermalPolicy(
        context: Context,
        headroom: Float,
        measuredRtf: Double,
    ): com.substream.browser.player.ThermalPolicy {
        val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val statusCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { pm?.currentThermalStatus ?: 0 }.getOrDefault(0)
        } else 0
        val thresholds = if (Build.VERSION.SDK_INT >= 35) {
            runCatching {
                val map = pm?.thermalHeadroomThresholds
                com.substream.browser.player.ThermalGovernor.ThermalThresholds(
                    light = map?.get(android.os.PowerManager.THERMAL_STATUS_LIGHT) ?: 0.85f,
                    moderate = map?.get(android.os.PowerManager.THERMAL_STATUS_MODERATE) ?: 0.95f,
                    severe = map?.get(android.os.PowerManager.THERMAL_STATUS_SEVERE) ?: 1.00f,
                )
            }.getOrDefault(com.substream.browser.player.ThermalGovernor.ThermalThresholds())
        } else com.substream.browser.player.ThermalGovernor.ThermalThresholds()
        val (availMb, lowMem) = readMemoryInfo(context)
        return com.substream.browser.player.ThermalGovernor.evaluateCalibrated(
            thermalHeadroom = headroom,
            thermalStatusCode = statusCode,
            thresholds = thresholds,
            measuredRtf = measuredRtf,
            availRamMb = availMb,
            lowMemory = lowMem,
        )
    }
}
