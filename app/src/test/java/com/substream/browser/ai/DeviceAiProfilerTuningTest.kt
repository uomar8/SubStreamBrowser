package com.substream.browser.ai

import com.substream.browser.player.AdaptiveBufferController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceAiProfilerTuningTest {

    @Test
    fun `resolveTuning scales strictly across tiers and profiles`() {
        val low = DeviceAiProfiler.classify(totalRamMb = 3800L, freeRamMb = 1200L, cpuCores = 4, hasOpenClGpu = true, bigCores = 2)
        val mid = DeviceAiProfiler.classify(totalRamMb = 6144L, freeRamMb = 2500L, cpuCores = 8, hasOpenClGpu = true, bigCores = 4)
        val high = DeviceAiProfiler.classify(totalRamMb = 12_288L, freeRamMb = 5000L, cpuCores = 8, hasOpenClGpu = true, bigCores = 4)

        assertEquals(DeviceAiTier.LOW, low.tier)
        assertEquals(DeviceAiTier.MID, mid.tier)
        assertEquals(DeviceAiTier.HIGH, high.tier)

        val lowBal = DeviceAiProfiler.resolveTuning(low, AiPerformanceProfile.BALANCED)
        assertFalse(lowBal.llmPreferGpu)
        assertFalse(lowBal.llmKeepWarmWithWhisper)
        assertFalse(lowBal.whisperKeepWarm)

        val highFast = DeviceAiProfiler.resolveTuning(high, AiPerformanceProfile.FAST)
        val highBal = DeviceAiProfiler.resolveTuning(high, AiPerformanceProfile.BALANCED)
        val highMax = DeviceAiProfiler.resolveTuning(high, AiPerformanceProfile.MAX_QUALITY)

        assertTrue(highFast.llmMicroBatchSize <= highBal.llmMicroBatchSize)
        assertTrue(highBal.llmMicroBatchSize <= highMax.llmMicroBatchSize)
        assertTrue(highFast.whisperWindowSec < highBal.whisperWindowSec)
        assertTrue(highBal.whisperWindowSec < highMax.whisperWindowSec)
        assertTrue(highFast.ocrMaxWidthPx < highBal.ocrMaxWidthPx)
        assertTrue(highBal.ocrMaxWidthPx < highMax.ocrMaxWidthPx)
        assertTrue(highBal.llmKeepWarmWithWhisper)
        assertFalse(highBal.llmEnableThinking)
        assertTrue(highMax.llmEnableThinking)

        val midBal = DeviceAiProfiler.resolveTuning(mid, AiPerformanceProfile.BALANCED)
        assertTrue(midBal.llmPreferGpu)
        assertEquals(4, midBal.whisperThreads)
    }

    @Test
    fun `gpuCrashSafeMode forces CPU even on flagship hardware`() {
        val flagshipCrash = DeviceAiProfiler.classify(
            totalRamMb = 12_288L,
            freeRamMb = 5000L,
            cpuCores = 8,
            hasOpenClGpu = true,
            bigCores = 4,
            gpuCrashSafeMode = true,
        )
        val tuned = DeviceAiProfiler.resolveTuning(flagshipCrash, AiPerformanceProfile.MAX_QUALITY)
        assertFalse(tuned.llmPreferGpu)
        assertEquals("qwen3_0_6b", flagshipCrash.recommendedLlmId)
    }

    @Test
    fun `isLowRamDevice always forces LOW tier`() {
        val p = DeviceAiProfiler.classify(
            totalRamMb = 8192L,
            freeRamMb = 3000L,
            cpuCores = 8,
            hasOpenClGpu = true,
            isLowRamDevice = true,
        )
        assertEquals(DeviceAiTier.LOW, p.tier)
    }

    @Test
    fun `AdaptiveBufferController respects RAM-tier maxBufferCapSec`() {
        val inputs = AdaptiveBufferController.Inputs(
            downloadSpeedBps = 500_000L,
            streamBitrateBps = 2_500_000L,
            playbackSpeed = 1.0f,
            llmAvgMs = 2000L,
            whisperSpeedRatio = 0.8f,
            isTranslating = true,
            isWhisperActive = true,
            maxBufferCapSec = 180,
        )
        val rec = AdaptiveBufferController.compute(inputs)
        assertTrue("Expected targetBufferSec <= 180, got ${rec.targetBufferSec}", rec.targetBufferSec <= 180)
    }

    @Test
    fun `composite tier promotes SM8550 8GB tablet to HIGH without promoting weak 7GB CPU-only phone`() {
        val sm8550Tablet = DeviceAiProfiler.classify(
            totalRamMb = 7475L,
            freeRamMb = 2200L,
            cpuCores = 8,
            hasOpenClGpu = true,
            bigCores = 5,
            socModel = "SM8550",
        )
        assertEquals(DeviceAiTier.HIGH, sm8550Tablet.tier)
        assertEquals(5, sm8550Tablet.recommendedThreads)
        assertTrue(DeviceAiProfiler.resolveTuning(sm8550Tablet, AiPerformanceProfile.BALANCED).llmKeepWarmWithWhisper)

        val weak7Gb = DeviceAiProfiler.classify(
            totalRamMb = 7100L,
            freeRamMb = 1800L,
            cpuCores = 8,
            hasOpenClGpu = false,
            bigCores = 2,
        )
        assertEquals(DeviceAiTier.MID, weak7Gb.tier)
    }
}
