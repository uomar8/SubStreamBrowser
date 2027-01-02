package com.substream.browser.player

import kotlin.math.max
import kotlin.math.min

/**
 * Measured execution outcome of one 10s bin during the real streaming
 * Video + Voice + Music benchmark in Settings Test Mode.
 */
data class MeasuredBinResult(
    val index: Int,
    val label: String,              // "VOICE", "DENSE VOICE", "MUSIC", "SILENCE"
    val startSec: Double,
    val endSec: Double,
    val expectedSpeech: Boolean,
    val dspSkipped: Boolean,
    val videoCostSec: Double,
    val asrCostSec: Double,
    val mtCostSec: Double,
)

data class BenchmarkVerification(
    val predictedWaitSec: Double,
    val actualMinWaitNeededSec: Double,
    val spreadErrorSec: Double,      // actualMinWaitNeededSec - predictedWaitSec (<= 0 means zero-stall safe)
    val stallsAtPredictedWait: Int,
    val minHeadroomSec: Double,
    val musicSkippedPct: Int,
    val voiceRecallPct: Int,
    val verdict: String,             // "PASS · EXACT", "PASS · SAFE", "FAIL · UNDERESTIMATED"
)

/**
 * Pure-Kotlin verifier that compares ZeroStallPlanner's prediction against
 * real measured per-bin timings from a streaming Video + Voice + Music test.
 */
object PipelineBenchmarkMath {

    /**
     * Replays measured per-bin timings against [ZeroStallPlanner]'s predicted wait
     * so Settings Test Mode can objectively tell the user whether the math and spread
     * are right or wrong on their real device.
     */
    fun verifyAgainstMeasured(
        measured: List<MeasuredBinResult>,
        predictedWaitSec: Double,
        concurrentCpuGpu: Boolean = true,
        safetyMarginSec: Double = 1.5,
        quantizationFloorSec: Double = 0.5,
    ): BenchmarkVerification {
        if (measured.isEmpty()) {
            return BenchmarkVerification(0.0, 0.0, 0.0, 0, 0.0, 0, 100, "PASS · EXACT")
        }
        var fVid = 0.0
        var fAsr = 0.0
        var fMt = 0.0
        var maxNeeded = 0.0
        var stalled = 0
        var accStall = 0.0
        var minHeadroom = Double.POSITIVE_INFINITY

        for (b in measured) {
            fVid += b.videoCostSec
            fAsr += b.asrCostSec
            fMt = if (concurrentCpuGpu) max(fMt, fAsr) + b.mtCostSec else fMt + b.asrCostSec + b.mtCostSec

            val worstFinish = max(fVid, fMt)
            val neededForBin = worstFinish - b.startSec
            if (neededForBin > maxNeeded) maxNeeded = neededForBin

            val playWall = predictedWaitSec + accStall + b.startSec
            val headroom = playWall - worstFinish
            minHeadroom = min(minHeadroom, headroom)
            if (headroom < 0.0) {
                stalled++
                accStall += -headroom
            }
        }

        val spreadError = maxNeeded - predictedWaitSec
        val musicBins = measured.filter { !it.expectedSpeech }
        val voiceBins = measured.filter { it.expectedSpeech }
        val musicSkippedPct = if (musicBins.isEmpty()) 100 else (musicBins.count { it.dspSkipped } * 100) / musicBins.size
        val voiceRecallPct = if (voiceBins.isEmpty()) 100 else (voiceBins.count { !it.dspSkipped } * 100) / voiceBins.size

        val verdict = when {
            stalled > 0 -> "FAIL · UNDERESTIMATED"
            else -> when (PlannerStatistics.verdict(predictedWaitSec, max(0.0, maxNeeded), safetyMarginSec, quantizationFloorSec)) {
                BenchmarkVerdict.FAIL_UNDERPREDICTED -> "FAIL · UNDERESTIMATED"
                BenchmarkVerdict.PASS_EXACT -> "PASS · EXACT"
                BenchmarkVerdict.PASS_CONSERVATIVE -> "PASS · SAFE"
            }
        }

        return BenchmarkVerification(
            predictedWaitSec = predictedWaitSec,
            actualMinWaitNeededSec = max(0.0, maxNeeded),
            spreadErrorSec = spreadError,
            stallsAtPredictedWait = stalled,
            minHeadroomSec = if (minHeadroom.isFinite()) minHeadroom else 0.0,
            musicSkippedPct = musicSkippedPct,
            voiceRecallPct = voiceRecallPct,
            verdict = verdict,
        )
    }

    /** Formats a compact 1-line summary of measured vs predicted spread. */
    fun formatSpreadLine(v: BenchmarkVerification): String {
        val pred = "%.1fs".format(java.util.Locale.US, v.predictedWaitSec)
        val actual = "%.1fs".format(java.util.Locale.US, v.actualMinWaitNeededSec)
        val errSign = if (v.spreadErrorSec >= 0.0) "+" else ""
        val err = "$errSign${"%.1f".format(java.util.Locale.US, v.spreadErrorSec)}s"
        return "${v.verdict} · pred=$pred vs need=$actual (spread=$err) · stalls=${v.stallsAtPredictedWait}"
    }
}
