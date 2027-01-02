package com.substream.browser.player

import kotlin.math.ceil

/**
 * Pure-Kotlin adaptive calculators replacing hardcoded constants for disk caches,
 * AI token budgets, queue depths, idle eviction timeouts, and subtitle line widths.
 */
object AdaptiveBudgets {

    private const val MB = 1024L * 1024L
    private const val GB = 1024L * MB

    /** 5% of free disk space for Media3 SimpleCache, clamped to [256 MB, 4096 MB]. */
    fun mediaCacheAutoLimitMb(freeDiskBytes: Long): Int {
        if (freeDiskBytes <= 0L) return 256
        val pctMb = (freeDiskBytes * 5L) / (100L * MB)
        return pctMb.coerceIn(256L, 4096L).toInt()
    }

    /** 10% of free disk space for torrent streams, clamped to [512 MB, 6 GB]. */
    fun torrentCacheCapBytes(freeDiskBytes: Long): Long {
        if (freeDiskBytes <= 0L) return 512L * MB
        return ((freeDiskBytes * 10L) / 100L).coerceIn(512L * MB, 6L * GB)
    }

    /** 0.2% of free disk space for translation cache, clamped to [16 MB, 128 MB]. */
    fun translationCacheCapBytes(freeDiskBytes: Long): Long {
        if (freeDiskBytes <= 0L) return 16L * MB
        return ((freeDiskBytes * 2L) / 1000L).coerceIn(16L * MB, 128L * MB)
    }

    /** Scales audio-to-subtitle max output tokens from window duration and single/dual-line mode. */
    fun audioMaxOutputTokens(
        windowDurationSec: Double,
        dualLine: Boolean,
        modelMaxTokens: Int,
    ): Int {
        val effDur = windowDurationSec.coerceAtLeast(1.0)
        val tokensPerSec = if (dualLine) 22.0 else 12.0
        val estimate = ceil(effDur * tokensPerSec).toInt() + 48
        val ceiling = (modelMaxTokens - 128).coerceAtLeast(96)
        return estimate.coerceIn(96, ceiling)
    }

    /** Scales batch text-translation output tokens from actual input characters and line count. */
    fun llmBatchOutputTokens(
        batchChars: Int,
        lineCount: Int,
        thinkingBudget: Int,
        modelMaxTokens: Int,
    ): Int {
        val safeChars = batchChars.coerceAtLeast(0)
        val safeLines = lineCount.coerceAtLeast(1)
        val safeThink = thinkingBudget.coerceAtLeast(0)
        val estimate = ceil(safeChars * 0.65).toInt() + safeLines * 8 + safeThink + 48
        val ceiling = (modelMaxTokens - 128).coerceAtLeast(160)
        return estimate.coerceIn(160, ceiling)
    }

    /**
     * Smoothly scales LLM context token budget from live available RAM instead of a
     * binary 10 GB total-RAM step function.
     */
    fun llmContextBudgetTokens(
        availRamMb: Long,
        canGpu: Boolean,
        lowMemory: Boolean,
    ): Int {
        if (lowMemory || availRamMb < 1024L) return 1024
        if (!canGpu) {
            return if (availRamMb >= 4096L) 2048 else 1024
        }
        return when {
            availRamMb >= 6144L -> 4096
            availRamMb >= 3072L -> 2048
            else -> 1024
        }
    }

    /**
     * Scales native engine idle-release timeout by live memory headroom:
     * lowMemory sheds fast (0.25x), tight RAM sheds early (0.5x), abundant RAM stays warm (1.5x).
     */
    fun idleEvictTimeoutMs(
        baseMs: Long,
        availRamMb: Long,
        lowMemory: Boolean,
    ): Long {
        if (baseMs <= 0L) return 0L
        val mult = when {
            lowMemory -> 0.25
            availRamMb < 1536L -> 0.5
            availRamMb > 4096L -> 1.5
            else -> 1.0
        }
        return (baseMs * mult).toLong().coerceAtLeast(3_000L)
    }

    /** Derives comfortable subtitle line length from screen width (dp) and font size (sp). */
    fun subtitleMaxCharsPerLine(
        viewportWidthDp: Float,
        fontSizeSp: Float,
    ): Int {
        val w = viewportWidthDp.takeIf { it.isFinite() && it > 0f } ?: 390f
        val f = fontSizeSp.takeIf { it.isFinite() && it > 0f } ?: 18f
        val avgGlyphWidthDp = f * 0.52f
        val usableWidthDp = w * 0.88f
        return (usableWidthDp / avgGlyphWidthDp).toInt().coerceIn(28, 72)
    }
}
