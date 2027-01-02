package com.substream.browser.player

import kotlin.math.roundToInt

/**
 * Computes adaptive ahead-buffer, back-buffer (Kodi 75/25 split), and disk-cache budgets
 * using asymmetric EWMA bandwidth smoothing, stream bitrate, playback speed, demuxed A/V
 * state, and local AI translation/Whisper latency.
 */
object AdaptiveBufferController {

    data class Inputs(
        val downloadSpeedBps: Long,
        val streamBitrateBps: Long,
        val playbackSpeed: Float,
        val llmAvgMs: Long,
        val whisperSpeedRatio: Float, // processingMs / audioDurationMs (< 1.0 = faster than realtime)
        val isTranslating: Boolean,
        val isWhisperActive: Boolean,
        val hasCompanionAudio: Boolean = false,
        val maxBufferCapSec: Int = 600,
    )

    data class Recommendation(
        val targetBufferSec: Int,
        val frontBufferSec: Int,
        val backBufferSec: Int,
        val resumeThresholdSec: Int,
        val recommendedCacheMb: Int,
        val reason: String,
    )

    /** Asymmetric EWMA: reacts faster to slowdowns (alpha=0.40) than speedups (alpha=0.20). */
    fun smoothBandwidthBps(prevBps: Long, sampleBps: Long): Long {
        if (sampleBps <= 0L) return prevBps
        if (prevBps <= 0L) return sampleBps
        val alpha = if (sampleBps < prevBps) 0.40 else 0.20
        return (alpha * sampleBps + (1.0 - alpha) * prevBps).toLong().coerceAtLeast(1L)
    }

    fun compute(inputs: Inputs): Recommendation {
        val speed = inputs.playbackSpeed.coerceIn(0.5f, 4.0f)
        val bitrate = inputs.streamBitrateBps.coerceAtLeast(500_000L)
        val dl = inputs.downloadSpeedBps

        // 1. Network headroom ratio (download speed vs playback consumption)
        val effectiveConsumption = (bitrate * speed).toLong().coerceAtLeast(1L)
        val ratio = if (dl > 0L) dl.toFloat() / effectiveConsumption.toFloat() else 1.5f

        var bufferSec = when {
            ratio < 1.1f -> 300 // Very slow internet: build a 5-min safety buffer
            ratio < 1.8f -> 210 // Moderate/fluctuating internet: 3.5-min buffer
            ratio < 3.5f -> 120 // Good internet: 2-min buffer
            else -> 75          // Fast internet: 75s is plenty
        }

        // 2. Scale up if playback speed is > 1.0x
        if (speed > 1.05f) {
            bufferSec = (bufferSec * (1f + (speed - 1f) * 0.6f)).roundToInt()
        }

        // 3. Scale up if AI translation or Whisper is running slower
        val aiSlow = (inputs.isTranslating && inputs.llmAvgMs > 1200L) ||
            (inputs.isWhisperActive && inputs.whisperSpeedRatio > 0.75f)
        if (aiSlow) {
            bufferSec += 60
        }

        // 4. Kodi READ_MULTI_STREAM pattern: balance dual-stream memory when audio is separate
        if (inputs.hasCompanionAudio) {
            bufferSec = (bufferSec * 0.8f).roundToInt()
        }

        val clampedTotal = bufferSec.coerceIn(45, inputs.maxBufferCapSec.coerceIn(45, 600))
        // Kodi 75% Front / 25% Back-Buffer Split (never exceed clampedTotal)
        val backSec = (clampedTotal * 0.25f).roundToInt().coerceIn(15, minOf(150, clampedTotal / 3))
        val frontSec = (clampedTotal - backSec).coerceAtLeast(30)

        val resumeSec = when {
            ratio < 1.2f -> 15
            aiSlow -> 10
            ratio < 2.0f -> 8
            else -> 5
        }

        val cacheMb = when {
            dl in 1L..2_000_000L -> 2048 // Slow connection: keep 2 GB on disk so seeks never re-fetch
            else -> 1024
        }

        val reason = buildString {
            append(if (ratio < 1.5f) "Slow net" else "Fast net")
            if (speed > 1.05f) append(" · ${speed}x")
            if (aiSlow) append(" · AI cushion")
        }
        return Recommendation(
            targetBufferSec = clampedTotal,
            frontBufferSec = frontSec,
            backBufferSec = backSec,
            resumeThresholdSec = resumeSec,
            recommendedCacheMb = cacheMb,
            reason = reason,
        )
    }
}
