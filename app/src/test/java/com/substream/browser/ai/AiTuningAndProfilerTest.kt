package com.substream.browser.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** AI-NOTE: Pure JVM tests for DeviceAiProfiler hardware classification and AiStrengthPreset tuning. */
class AiTuningAndProfilerTest {

    @Test fun profilerClassifiesLowMidHighDevices() {
        val low = DeviceAiProfiler.classify(totalRamMb = 4096, freeRamMb = 1200, cpuCores = 4, hasOpenClGpu = false)
        assertEquals(DeviceAiTier.LOW, low.tier)
        assertEquals("qwen3_0_6b", low.recommendedLlmId)
        assertEquals("whisper_tiny", low.recommendedWhisperId)
        assertEquals(AiStrengthPreset.FAST, low.recommendedPreset)

        val mid = DeviceAiProfiler.classify(totalRamMb = 6144, freeRamMb = 2200, cpuCores = 8, hasOpenClGpu = true)
        assertEquals(DeviceAiTier.MID, mid.tier)
        assertEquals("qwen3_0_6b", mid.recommendedLlmId)
        assertEquals("whisper_base_q5", mid.recommendedWhisperId)
        assertEquals(AiStrengthPreset.BALANCED, mid.recommendedPreset)

        val high = DeviceAiProfiler.classify(totalRamMb = 12288, freeRamMb = 4800, cpuCores = 8, hasOpenClGpu = true)
        assertEquals(DeviceAiTier.HIGH, high.tier)
        assertEquals("gemma4_e2b_it", high.recommendedLlmId)
        assertEquals("whisper_small_q5", high.recommendedWhisperId)
        assertEquals(AiStrengthPreset.QUALITY, high.recommendedPreset)

        val ultra = DeviceAiProfiler.classify(totalRamMb = 16384, freeRamMb = 8000, cpuCores = 8, hasOpenClGpu = true)
        assertEquals(DeviceAiTier.HIGH, ultra.tier)
        assertEquals("gemma4_e4b_it", ultra.recommendedLlmId)
    }

    @Test fun presetsScaleThinkingAndBufferCushion() {
        val fast = AiTuningConfig().withPreset(AiStrengthPreset.FAST)
        val max = AiTuningConfig().withPreset(AiStrengthPreset.MAX_QUALITY)
        assertFalse(fast.enableThinking)
        assertTrue(max.enableThinking)
        assertFalse(max.enableMtpSpeculative)
        assertEquals(0.25f, max.llmTemperature, 0.01f)
        assertTrue(max.thinkingBudgetTokens > fast.thinkingBudgetTokens)
        assertTrue(max.whisperPreBufferSec > fast.whisperPreBufferSec)
        assertTrue(max.whisperMaxLeadSec > fast.whisperMaxLeadSec)
    }

    @Test fun autoPresetMatchesDeviceTier() {
        val low = DeviceAiProfiler.classify(totalRamMb = 4096, freeRamMb = 1200, cpuCores = 4, hasOpenClGpu = false)
        val high = DeviceAiProfiler.classify(totalRamMb = 12288, freeRamMb = 4800, cpuCores = 8, hasOpenClGpu = true)

        val lowCfg = AiTuningConfig.forDeviceAuto(low)
        val lowResolved = DeviceAiProfiler.resolveTuning(low, AiPerformanceProfile.BALANCED)
        assertEquals(AiStrengthPreset.AUTO, lowCfg.preset)
        assertFalse(lowCfg.enableThinking)
        assertFalse(lowCfg.gpuPrewarmReady)
        assertEquals(lowResolved.whisperThreads, lowCfg.whisperThreads)
        assertEquals(lowResolved.whisperPreBufferSec, lowCfg.whisperPreBufferSec)
        assertEquals(lowResolved.whisperWindowSec, lowCfg.whisperWindowSec)
        assertEquals(lowResolved.llmMaxTokens, lowCfg.llmMaxTokens)

        val highCfg = AiTuningConfig.forDeviceAuto(high)
        val highResolved = DeviceAiProfiler.resolveTuning(high, AiPerformanceProfile.BALANCED)
        assertEquals(AiStrengthPreset.AUTO, highCfg.preset)
        assertEquals(LlmBackendPref.AUTO, highCfg.llmBackend)
        assertFalse(highCfg.enableThinking)
        assertFalse(highCfg.enableMtpSpeculative)
        assertFalse(highCfg.gpuPrewarmReady)
        assertEquals(highResolved.llmMaxTokens, highCfg.llmMaxTokens)
        assertEquals(highResolved.whisperThreads, highCfg.whisperThreads)
        assertEquals(highResolved.whisperWindowSec, highCfg.whisperWindowSec)
        assertEquals(highResolved.whisperPreBufferSec, highCfg.whisperPreBufferSec)
        assertEquals(highResolved.whisperMaxLeadSec, highCfg.whisperMaxLeadSec)
    }
}
