package com.substream.browser.subtitle

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin speech-band (300–3400 Hz) + adaptive noise-floor VAD envelope.
 * Rejects sub-bass explosions, engine rumble, and steady broadband hiss without ONNX Runtime.
 */
object SpeechBandVad {
    private const val DEFAULT_SAMPLE_RATE = 16_000
    private const val FRAME_SIZE = 512 // 32 ms @ 16 kHz
    private const val ABS_FLOOR_DB = -48.0
    private const val SNR_MARGIN_DB = 6.5

    /**
     * Returns normalized speech-probability weights in [0f, 1f] per 32 ms frame.
     */
    fun computeEnvelope(pcm: ShortArray, sampleRate: Int = DEFAULT_SAMPLE_RATE): FloatArray {
        val frames = (pcm.size + FRAME_SIZE - 1) / FRAME_SIZE
        if (frames <= 0) return FloatArray(0)

        // 2nd-order biquad high-pass @ 300 Hz followed by low-pass @ 3400 Hz
        val filtered = DoubleArray(pcm.size)
        val hp = Biquad.highPass(300.0, sampleRate.toDouble())
        val lp = Biquad.lowPass(3400.0, sampleRate.toDouble())
        for (i in pcm.indices) {
            val x = pcm[i].toDouble() / 32768.0
            filtered[i] = lp.process(hp.process(x))
        }

        val frameDb = DoubleArray(frames)
        val zcr = DoubleArray(frames)
        for (f in 0 until frames) {
            val lo = f * FRAME_SIZE
            val hi = minOf(pcm.size, lo + FRAME_SIZE)
            val count = (hi - lo).coerceAtLeast(1)
            var sumSq = 0.0
            var crossings = 0
            var prev = filtered[lo]
            for (i in lo until hi) {
                val s = filtered[i]
                sumSq += s * s
                if ((s >= 0.0) != (prev >= 0.0)) crossings++
                prev = s
            }
            val rms = sqrt(sumSq / count).coerceAtLeast(1e-6)
            frameDb[f] = 20.0 * log10(rms)
            zcr[f] = crossings.toDouble() / count.toDouble()
        }

        val sortedDb = frameDb.sortedArray()
        val noiseFloorDb = sortedDb[(sortedDb.size * 0.15).toInt().coerceIn(0, sortedDb.lastIndex)]
        val thresholdDb = max(ABS_FLOOR_DB, noiseFloorDb + SNR_MARGIN_DB)
        val peakDb = max(thresholdDb + 6.0, sortedDb.last())
        val spanDb = (peakDb - thresholdDb).coerceAtLeast(6.0)

        return FloatArray(frames) { f ->
            val db = frameDb[f]
            if (db <= thresholdDb) {
                0.02f
            } else {
                // Human speech ZCR @ 16 kHz typically stays in [0.01 .. 0.42]
                val zcrFactor = if (zcr[f] in 0.01..0.42) 1.0 else 0.35
                (((db - thresholdDb) / spanDb).coerceIn(0.05, 1.0) * zcrFactor).toFloat()
            }
        }
    }

    private class Biquad(
        private val b0: Double,
        private val b1: Double,
        private val b2: Double,
        private val a1: Double,
        private val a2: Double,
    ) {
        private var z1 = 0.0
        private var z2 = 0.0

        fun process(x: Double): Double {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }

        companion object {
            private const val Q = 0.70710678 // Butterworth Q

            fun highPass(fc: Double, fs: Double): Biquad {
                val w0 = 2.0 * PI * fc / fs
                val c = cos(w0)
                val alpha = sin(w0) / (2.0 * Q)
                val a0 = 1.0 + alpha
                return Biquad(
                    b0 = ((1.0 + c) / 2.0) / a0,
                    b1 = -(1.0 + c) / a0,
                    b2 = ((1.0 + c) / 2.0) / a0,
                    a1 = (-2.0 * c) / a0,
                    a2 = (1.0 - alpha) / a0,
                )
            }

            fun lowPass(fc: Double, fs: Double): Biquad {
                val w0 = 2.0 * PI * fc / fs
                val c = cos(w0)
                val alpha = sin(w0) / (2.0 * Q)
                val a0 = 1.0 + alpha
                return Biquad(
                    b0 = ((1.0 - c) / 2.0) / a0,
                    b1 = (1.0 - c) / a0,
                    b2 = ((1.0 - c) / 2.0) / a0,
                    a1 = (-2.0 * c) / a0,
                    a2 = (1.0 - alpha) / a0,
                )
            }
        }
    }
}
