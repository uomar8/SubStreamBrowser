package com.substream.browser.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveBudgetsTest {

    private val gb = 1024L * 1024L * 1024L
    private val mb = 1024L * 1024L

    @Test
    fun diskCapsScaleWithFreeSpaceAndClamp() {
        assertEquals(256, AdaptiveBudgets.mediaCacheAutoLimitMb(2L * gb))
        assertEquals(1638, AdaptiveBudgets.mediaCacheAutoLimitMb(32L * gb))
        assertEquals(4096, AdaptiveBudgets.mediaCacheAutoLimitMb(256L * gb))

        assertEquals(512L * mb, AdaptiveBudgets.torrentCacheCapBytes(2L * gb))
        assertEquals(6L * gb, AdaptiveBudgets.torrentCacheCapBytes(256L * gb))
        assertTrue(AdaptiveBudgets.torrentCacheCapBytes(32L * gb) in (3L * gb)..(4L * gb))

        assertEquals(16L * mb, AdaptiveBudgets.translationCacheCapBytes(2L * gb))
        assertEquals(128L * mb, AdaptiveBudgets.translationCacheCapBytes(256L * gb))
    }

    @Test
    fun tokenBudgetsScaleWithDurationAndChars() {
        val single6 = AdaptiveBudgets.audioMaxOutputTokens(6.0, dualLine = false, modelMaxTokens = 2048)
        val dual6 = AdaptiveBudgets.audioMaxOutputTokens(6.0, dualLine = true, modelMaxTokens = 2048)
        val dual18 = AdaptiveBudgets.audioMaxOutputTokens(18.0, dualLine = true, modelMaxTokens = 2048)
        assertTrue(dual6 > single6)
        assertTrue(dual18 > dual6)
        assertEquals(128, AdaptiveBudgets.audioMaxOutputTokens(18.0, dualLine = true, modelMaxTokens = 256))

        val shortBatch = AdaptiveBudgets.llmBatchOutputTokens(batchChars = 40, lineCount = 2, thinkingBudget = 0, modelMaxTokens = 2048)
        val longBatch = AdaptiveBudgets.llmBatchOutputTokens(batchChars = 600, lineCount = 6, thinkingBudget = 0, modelMaxTokens = 2048)
        assertTrue(longBatch > shortBatch)
    }

    @Test
    fun contextAndIdleScaleWithMemory() {
        assertEquals(1024, AdaptiveBudgets.llmContextBudgetTokens(availRamMb = 4000L, canGpu = true, lowMemory = true))
        assertEquals(1024, AdaptiveBudgets.llmContextBudgetTokens(availRamMb = 2048L, canGpu = true, lowMemory = false))
        assertEquals(2048, AdaptiveBudgets.llmContextBudgetTokens(availRamMb = 4096L, canGpu = true, lowMemory = false))
        assertEquals(4096, AdaptiveBudgets.llmContextBudgetTokens(availRamMb = 8192L, canGpu = true, lowMemory = false))

        assertEquals(15_000L, AdaptiveBudgets.idleEvictTimeoutMs(60_000L, availRamMb = 4000L, lowMemory = true))
        assertEquals(30_000L, AdaptiveBudgets.idleEvictTimeoutMs(60_000L, availRamMb = 1200L, lowMemory = false))
        assertEquals(60_000L, AdaptiveBudgets.idleEvictTimeoutMs(60_000L, availRamMb = 2500L, lowMemory = false))
        assertEquals(90_000L, AdaptiveBudgets.idleEvictTimeoutMs(60_000L, availRamMb = 6000L, lowMemory = false))
    }

    @Test
    fun subtitleWidthAndQueueDepthAdapt() {
        val phone = AdaptiveBudgets.subtitleMaxCharsPerLine(viewportWidthDp = 360f, fontSizeSp = 18f)
        val tablet = AdaptiveBudgets.subtitleMaxCharsPerLine(viewportWidthDp = 840f, fontSizeSp = 18f)
        assertTrue(tablet > phone)
        assertTrue(phone in 28..72 && tablet in 28..72)

        assertEquals(1, ThermalGovernor.maxPendingQueueDepth(availRamMb = 4000L, lowMemory = true, measuredRtf = 0.2))
        assertEquals(1, ThermalGovernor.maxPendingQueueDepth(availRamMb = 400L, lowMemory = false, measuredRtf = 0.2))
        assertEquals(2, ThermalGovernor.maxPendingQueueDepth(availRamMb = 8000L, lowMemory = false, measuredRtf = 0.90))
        assertEquals(3, ThermalGovernor.maxPendingQueueDepth(availRamMb = 8000L, lowMemory = false, measuredRtf = 0.65))
        assertEquals(6, ThermalGovernor.maxPendingQueueDepth(availRamMb = 8000L, lowMemory = false, measuredRtf = 0.25))
    }
}
