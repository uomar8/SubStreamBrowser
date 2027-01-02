package com.substream.browser.player.vad

import kotlin.math.sqrt

/**
 * Zero-allocation DSP fast-gate operating on 16-frame macro-blocks (512 ms @ 16 kHz).
 * Biased strictly toward high dialogue recall: only skips unmistakable dead silence or
 * completely flat low-level ambient drones (never loud music + speech mixes).
 */
class Tier1DspGate(
    private val silenceRmsThreshold: Float = 0.006f,     // ~ -44.4 dBFS
    private val droneMaxMeanRms: Float = 0.045f,         // ~ -27 dBFS
    private val droneMaxModulationCv: Float = 0.08f,     // flat envelope (no syllable rhythm)
    private val droneMaxZcrStd: Float = 0.015f,          // constant pitch/timbre
) {
    private val frameRms = FloatArray(FRAMES_PER_BLOCK)
    private val frameZcr = FloatArray(FRAMES_PER_BLOCK)

    /**
     * Returns true if this 512 ms block can safely skip neural VAD (confirmed non-speech).
     * [block] must hold at least [BLOCK_SAMPLES] (8192) normalized [-1.0, 1.0] samples.
     */
    fun canSkipNeuralVad(block: FloatArray): Boolean {
        if (block.size < BLOCK_SAMPLES) return false
        var maxRms = 0f
        var sumRms = 0f
        var sumZcr = 0f

        for (f in 0 until FRAMES_PER_BLOCK) {
            val offset = f * FRAME_SAMPLES
            var energy = 0f
            var crossings = 0
            var prev = block[offset]

            for (i in 0 until FRAME_SAMPLES) {
                val s = block[offset + i]
                energy += s * s
                if ((s >= 0f && prev < 0f) || (s < 0f && prev >= 0f)) {
                    crossings++
                }
                prev = s
            }

            val rms = sqrt(energy / FRAME_SAMPLES)
            val zcr = crossings.toFloat() / FRAME_SAMPLES
            frameRms[f] = rms
            frameZcr[f] = zcr

            if (rms > maxRms) maxRms = rms
            sumRms += rms
            sumZcr += zcr
        }

        // Fast path 1: Dead silence
        if (maxRms < silenceRmsThreshold) return true

        // Fast path 2: Quiet, completely unmodulated ambient drone
        val meanRms = sumRms / FRAMES_PER_BLOCK
        if (meanRms < droneMaxMeanRms) {
            val meanZcr = sumZcr / FRAMES_PER_BLOCK
            var rmsVar = 0f
            var zcrVar = 0f
            for (f in 0 until FRAMES_PER_BLOCK) {
                val dr = frameRms[f] - meanRms
                val dz = frameZcr[f] - meanZcr
                rmsVar += dr * dr
                zcrVar += dz * dz
            }
            val rmsCv = sqrt(rmsVar / FRAMES_PER_BLOCK) / (meanRms + 1e-6f)
            val zcrStd = sqrt(zcrVar / FRAMES_PER_BLOCK)
            if (rmsCv < droneMaxModulationCv && zcrStd < droneMaxZcrStd) {
                return true
            }
        }

        return false
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_SAMPLES = 512                    // 32 ms (Silero v5 native hop)
        const val FRAMES_PER_BLOCK = 16                  // 512 ms macro-block
        const val BLOCK_SAMPLES = FRAME_SAMPLES * FRAMES_PER_BLOCK
    }
}
