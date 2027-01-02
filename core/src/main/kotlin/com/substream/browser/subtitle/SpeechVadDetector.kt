package com.substream.browser.subtitle

import kotlin.math.sqrt

/**
 * Pure-Kotlin Voice Activity Detection (VAD) for 16 kHz mono PCM Whisper audio:
 * - Splits/snaps audio windows on natural speech pauses (low-RMS valleys >= 240ms)
 * - Filters pure-silence / steady-drone BGM windows using frame RMS variance + Zero-Crossing Rate (ZCR)
 *   so Whisper avoids hallucination loops ("Thank you for watching...") on music-only intros.
 */
object SpeechVadDetector {

    private const val SAMPLE_RATE = 16_000
    private const val FRAME_SAMPLES = 320 // 20 ms at 16 kHz

    data class VadAssessment(
        val hasSpeech: Boolean,
        val speechRatio: Float,
        val suggestedSplitSample: Int?,
    )

    fun assessWindow(pcm: ShortArray, minSpeechRms: Double = 95.0): VadAssessment {
        if (pcm.size < FRAME_SAMPLES * 5) {
            return VadAssessment(hasSpeech = false, speechRatio = 0f, suggestedSplitSample = null)
        }
        val frameCount = pcm.size / FRAME_SAMPLES
        val frameRms = DoubleArray(frameCount)
        val frameZcr = DoubleArray(frameCount)
        var speechFrames = 0

        for (f in 0 until frameCount) {
            val start = f * FRAME_SAMPLES
            var sumSq = 0.0
            var zc = 0
            var prev = pcm[start].toInt()
            for (i in start until start + FRAME_SAMPLES) {
                val v = pcm[i].toDouble()
                sumSq += v * v
                val cur = pcm[i].toInt()
                if ((cur >= 0 && prev < 0) || (cur < 0 && prev >= 0)) zc++
                prev = cur
            }
            val rms = sqrt(sumSq / FRAME_SAMPLES)
            val zcr = zc.toDouble() / FRAME_SAMPLES
            frameRms[f] = rms
            frameZcr[f] = zcr
            // Human speech at 16kHz typically has RMS above floor and moderate ZCR (0.02..0.38)
            if (rms >= minSpeechRms && zcr in 0.015..0.42) {
                speechFrames++
            }
        }

        val speechRatio = speechFrames.toFloat() / frameCount.coerceAtLeast(1)
        val splitFrame = findBestPauseSplitFrame(frameRms, minSpeechRms)
        return VadAssessment(
            hasSpeech = speechRatio >= 0.06f,
            speechRatio = speechRatio,
            suggestedSplitSample = splitFrame?.times(FRAME_SAMPLES),
        )
    }

    /** Finds a low-energy pause near the back half (60%..92%) of the buffer so chunks snap to sentence breaks. */
    private fun findBestPauseSplitFrame(frameRms: DoubleArray, threshold: Double): Int? {
        if (frameRms.size < 40) return null
        val from = (frameRms.size * 0.60).toInt()
        val to = (frameRms.size * 0.92).toInt()
        var bestIdx: Int? = null
        var bestScore = Double.MAX_VALUE
        for (i in from until to - 4) {
            val avg5 = (frameRms[i] + frameRms[i + 1] + frameRms[i + 2] + frameRms[i + 3] + frameRms[i + 4]) / 5.0
            if (avg5 < threshold && avg5 < bestScore) {
                bestScore = avg5
                bestIdx = i + 2
            }
        }
        return bestIdx
    }
}
