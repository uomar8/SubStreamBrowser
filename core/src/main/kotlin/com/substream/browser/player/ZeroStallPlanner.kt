package com.substream.browser.player

import kotlin.math.exp
import kotlin.math.max

/**
 * Discrete timeline bin representing [startSec, endSec) of media with its pre-scanned
 * speech fraction in [0.0, 1.0]. Bins with `speechFraction == 0.0` (and `knownTokens == 0`)
 * are verified silence/music and advance the Verified Timeline Watermark (`T_ready`)
 * at zero Whisper/LLM cost.
 */
data class VadBin(
    val startSec: Double,
    val endSec: Double,
    val speechFraction: Double,
    val knownTokens: Int? = null,
)

/**
 * Measured throughput profile for the 3-stage tandem pipeline:
 * Network Video (parallel) + Whisper CPU -> Translation (GPU/CPU/Fallback).
 */
data class PipelineProfile(
    val videoBitrateRatio: Double,
    val whisperRtfColdP90: Double,
    val mtPrefillSecPerBatch: Double,
    val mtDecodeTokPerSecCold: Double,
    val concurrentCpuGpu: Boolean = true,
    val contentionFactor: Double = 1.15,
    val thermalMaxSlowdown: Double = 0.40,
    val thermalTauSec: Double = 300.0,
    val denseTokensPerSpeechSec: Double = 4.2,
    val safetyMarginSec: Double = 1.5,
)

data class BufferPlan(
    val videoWaitSec: Double,
    val subtitleWaitSec: Double,
    val combinedWaitSec: Double,
    val peakDeficitAtMediaSec: Double,
    val guaranteedRunwaySec: Double,
)

/**
 * Tandem Max-Prefix Deficit planner for zero-stall playback.
 * Outputs exact wall-clock wait times accounting for:
 * - Parallel video download vs. tandem Whisper -> Translation
 * - Speech ordering (music-first vs. speech-first)
 * - Mobile SoC thermal throttling decay over cumulative active compute time
 * - Verified-empty silence/music skips
 */
object ZeroStallPlanner {

    fun thermalMultiplier(activeComputeSec: Double, p: PipelineProfile): Double =
        1.0 + p.thermalMaxSlowdown * (1.0 - exp(-activeComputeSec.coerceAtLeast(0.0) / p.thermalTauSec.coerceAtLeast(1.0)))

    fun computePlan(
        bins: List<VadBin>,
        playheadSec: Double,
        readyWatermarkSec: Double,
        profile: PipelineProfile,
        initialHeatSec: Double = 0.0,
        minStartWaitSec: Double = 0.0,
    ): BufferPlan {
        var fVid = 0.0
        var fAsr = 0.0
        var fMt = 0.0
        var heatClock = initialHeatSec.coerceAtLeast(0.0)

        var maxVidDeficit = 0.0
        var maxSubDeficit = 0.0
        var peakDeficitMediaSec = playheadSec
        var firstStallMediaSec: Double? = null

        val overlap = if (profile.concurrentCpuGpu) profile.contentionFactor.coerceAtLeast(1.0) else 1.0

        for (bin in bins) {
            if (bin.endSec <= readyWatermarkSec) continue

            val dt = (bin.endSec - bin.startSec).coerceAtLeast(0.0)
            val timeUntilPlayheadReachesBin = bin.startSec - playheadSec

            // 1. Video download stage (wall-clock from now)
            fVid += dt * profile.videoBitrateRatio.coerceAtLeast(0.0)
            val vidDeficit = fVid - timeUntilPlayheadReachesBin
            if (vidDeficit > maxVidDeficit) maxVidDeficit = vidDeficit

            // 2. Whisper + Translation stages (zero cost on verified silence/music)
            val speechSec = dt * bin.speechFraction.coerceIn(0.0, 1.0)
            if (speechSec > 0.05) {
                val thMult = thermalMultiplier(heatClock, profile)
                val asrCost = speechSec * profile.whisperRtfColdP90.coerceAtLeast(0.0) * overlap * thMult

                val estTokens = (bin.knownTokens?.toDouble() ?: (speechSec * profile.denseTokensPerSpeechSec)).coerceAtLeast(0.0)
                val effectiveTokRate = (profile.mtDecodeTokPerSecCold / (overlap * thMult)).coerceAtLeast(0.01)
                val mtCost = profile.mtPrefillSecPerBatch.coerceAtLeast(0.0) + (estTokens / effectiveTokRate)

                fAsr += asrCost
                fMt = if (profile.concurrentCpuGpu) {
                    max(fMt, fAsr) + mtCost
                } else {
                    fMt + asrCost + mtCost
                }
                heatClock += if (profile.concurrentCpuGpu) max(asrCost, mtCost) else (asrCost + mtCost)

                val subDeficit = fMt - timeUntilPlayheadReachesBin
                if (subDeficit > maxSubDeficit) {
                    maxSubDeficit = subDeficit
                    peakDeficitMediaSec = bin.startSec
                }
                if (firstStallMediaSec == null && (subDeficit + profile.safetyMarginSec) > 0.0) {
                    firstStallMediaSec = bin.startSec
                }
            }
        }

        val vidWait = if (maxVidDeficit > 0.0) maxVidDeficit + profile.safetyMarginSec else 0.0
        val subWait = if (maxSubDeficit > 0.0) maxSubDeficit + profile.safetyMarginSec else 0.0
        val combined = max(minStartWaitSec, max(vidWait, subWait))
        val endOfVideo = bins.lastOrNull()?.endSec ?: playheadSec
        val runway = (firstStallMediaSec ?: endOfVideo) - playheadSec

        return BufferPlan(
            videoWaitSec = vidWait,
            subtitleWaitSec = subWait,
            combinedWaitSec = combined,
            peakDeficitAtMediaSec = peakDeficitMediaSec,
            guaranteedRunwaySec = max(0.0, runway),
        )
    }

    /**
     * Fills an unscanned tail `[scannedUntilSec, totalDurationSec]` with conservative
     * bins so partially scanned HLS/DASH streams still get a safe zero-stall plan.
     */
    fun padUnscannedTail(
        scannedBins: List<VadBin>,
        totalDurationSec: Double,
        binDurationSec: Double = 10.0,
        tailSpeechDensity: Double = 0.75,
    ): List<VadBin> {
        val lastEnd = scannedBins.lastOrNull()?.endSec ?: 0.0
        if (lastEnd >= totalDurationSec) return scannedBins
        val out = scannedBins.toMutableList()
        var t = lastEnd
        while (t < totalDurationSec) {
            val end = minOf(t + binDurationSec, totalDurationSec)
            out += VadBin(t, end, tailSpeechDensity.coerceIn(0.0, 1.0), null)
            t = end
        }
        return out
    }
}
