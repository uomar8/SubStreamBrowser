package com.substream.browser.player

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Sealed network throughput measurement — never fabricate a fake Mbps when offline. */
sealed interface NetworkProbeResult {
    data class Available(
        val lowBoundMbps: Double,
        val medianMbps: Double,
        val sampleCount: Int,
    ) : NetworkProbeResult

    data class Unavailable(val reason: String) : NetworkProbeResult
}

data class LinearLatencyModel(
    val fixedOverheadSec: Double, // T_0 (>= 0)
    val secPerUnit: Double,       // 1 / throughput (> 0)
) {
    val unitsPerSec: Double get() = if (secPerUnit > 0.0) 1.0 / secPerUnit else 0.0
    fun predictSec(units: Double): Double = fixedOverheadSec + secPerUnit * units
}

enum class BenchmarkVerdict {
    PASS_EXACT,
    PASS_CONSERVATIVE,
    FAIL_UNDERPREDICTED,
}

/**
 * Statistically principled helpers replacing hardcoded magic constants across
 * network probing, latency fitting, safety margins, and RAM/thermal max-lead math.
 */
object PlannerStatistics {
    private const val MAD_TO_SIGMA = 1.4826 // 1 / Phi^-1(0.75)

    // Exact one-sided 95% Student-t quantiles for df = 1..10
    private val t95Table = doubleArrayOf(
        6.3138, 2.9200, 2.3534, 2.1318, 2.0150,
        1.9432, 1.8946, 1.8595, 1.8331, 1.8125,
    )

    private fun t95(df: Int): Double {
        if (df <= 10) return t95Table[(df - 1).coerceAtLeast(0)]
        val z = 1.64485
        return z * (1.0 + (z * z + 1.0) / (4.0 * df))
    }

    private fun medianSorted(sorted: DoubleArray): Double {
        val m = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[m] else 0.5 * (sorted[m - 1] + sorted[m])
    }

    private fun percentileSorted(sorted: DoubleArray, p: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = (p.coerceIn(0.0, 1.0) * sorted.lastIndex).toInt()
        return sorted[idx]
    }

    /**
     * Log-normal lower bound (`exp(mu_ln - 1.2816 * sigma_ln)`) blended conservatively with
     * empirical p10 for right-skewed network throughput buckets.
     */
    fun summarizeNetworkMbps(bucketSamplesMbps: List<Double>): NetworkProbeResult {
        val valid = bucketSamplesMbps.filter { it.isFinite() && it > 0.0 }.sorted().toDoubleArray()
        if (valid.isEmpty()) return NetworkProbeResult.Unavailable("no valid samples")
        val med = medianSorted(valid)
        if (valid.size == 1) {
            return NetworkProbeResult.Available(lowBoundMbps = valid[0], medianMbps = med, sampleCount = 1)
        }
        val logs = DoubleArray(valid.size) { ln(valid[it]) }
        val mu = logs.average()
        val variance = logs.sumOf { (it - mu) * (it - mu) } / (logs.size - 1)
        val sigma = sqrt(variance)
        val logNormLow = exp(mu - 1.2816 * sigma)
        val p10 = percentileSorted(valid, 0.10)
        return NetworkProbeResult.Available(
            lowBoundMbps = min(logNormLow, p10).coerceAtLeast(0.01),
            medianMbps = med,
            sampleCount = valid.size,
        )
    }

    /**
     * Fits T(x) = T_0 + x / R from >= 2 (units, elapsedSec) measurements.
     * Falls back cleanly to zero-intercept OLS if noise inverts slope or intercept < 0.
     */
    fun fitLatencyModel(samples: List<Pair<Double, Double>>): LinearLatencyModel? {
        val valid = samples.filter { (x, y) -> x > 0.0 && y > 1e-3 && x.isFinite() && y.isFinite() }
        if (valid.isEmpty()) return null
        if (valid.size == 1) {
            val (x, y) = valid[0]
            return LinearLatencyModel(fixedOverheadSec = 0.0, secPerUnit = y / x)
        }
        val mx = valid.map { it.first }.average()
        val my = valid.map { it.second }.average()
        var varX = 0.0
        var covXY = 0.0
        for ((x, y) in valid) {
            val dx = x - mx
            varX += dx * dx
            covXY += dx * (y - my)
        }
        fun zeroIntercept(): LinearLatencyModel {
            val num = valid.sumOf { (x, y) -> x * y }
            val den = valid.sumOf { (x, _) -> x * x }
            return LinearLatencyModel(fixedOverheadSec = 0.0, secPerUnit = (num / den).coerceAtLeast(1e-6))
        }
        if (varX <= 1e-9 || covXY <= 0.0) return zeroIntercept()
        val slope = covXY / varX
        val intercept = my - slope * mx
        return if (intercept < 0.0) zeroIntercept() else LinearLatencyModel(intercept, slope)
    }

    /**
     * Computes lookahead safety margin from measured per-bin residuals (actual - predicted)
     * using one-sided 95% Student-t + scaled MAD, floored by the physical quantization step.
     */
    fun safetyMarginSec(
        binResidualsSec: DoubleArray,
        lookaheadBins: Int,
        quantizationFloorSec: Double,
    ): Double {
        val n = binResidualsSec.size
        if (n < 2 || lookaheadBins <= 0) return quantizationFloorSec
        val sorted = binResidualsSec.sortedArray()
        val med = medianSorted(sorted)
        val absDevs = DoubleArray(n) { abs(sorted[it] - med) }.apply { sort() }
        val sigmaMad = MAD_TO_SIGMA * medianSorted(absDevs)
        val mean = binResidualsSec.average()
        val sampleVar = binResidualsSec.sumOf { (it - mean) * (it - mean) } / (n - 1)
        val sigmaSample = sqrt(sampleVar)
        val sigma = if (sigmaMad > 0.0) min(sigmaSample, 2.0 * sigmaMad).coerceAtLeast(sigmaMad) else sigmaSample
        val k = lookaheadBins.toDouble()
        val margin = t95(n - 1) * sigma * sqrt(k + (k * k) / n)
        return max(quantizationFloorSec, margin)
    }

    /** Evaluates predicted vs. actual wait relative to the planner's calibrated uncertainty band. */
    fun verdict(
        predictedWaitSec: Double,
        actualWaitSec: Double,
        safetyMarginSec: Double,
        quantizationFloorSec: Double,
    ): BenchmarkVerdict {
        val signedError = predictedWaitSec - actualWaitSec
        val tolerance = max(quantizationFloorSec, safetyMarginSec)
        return when {
            signedError < -quantizationFloorSec -> BenchmarkVerdict.FAIL_UNDERPREDICTED
            signedError <= tolerance -> BenchmarkVerdict.PASS_EXACT
            else -> BenchmarkVerdict.PASS_CONSERVATIVE
        }
    }

    /**
     * Derives max lookahead buffer (seconds) from real hardware constraints instead of
     * static tier tables: RAM budget, Media3 LoadControl cap, and thermal burst runway.
     */
    fun computeMaxLeadSec(
        availMemBytes: Long,
        pcmBytesPerSec: Long = 32_000L, // 16 kHz mono PCM16 spec constant
        mediaBytesPerSec: Long = 0L,
        loadControlMaxBufferSec: Int = 180,
        thermalBurstSec: Double = 60.0,
        measuredRtf: Double = 0.30,
        minLeadSec: Int = 30,
    ): Int {
        // Reserve a bounded 10% share of currently available RAM for PCM/cue buffers
        val budgetBytes = (availMemBytes * 0.10).coerceAtLeast(0.0)
        val rate = (pcmBytesPerSec + mediaBytesPerSec).coerceAtLeast(1L).toDouble()
        val ramCapSec = (budgetBytes / rate).toInt()
        val thermalCapSec = if (measuredRtf > 0.0 && measuredRtf < 1.0) {
            (thermalBurstSec * ((1.0 / measuredRtf) - 1.0)).toInt()
        } else minLeadSec
        return min(loadControlMaxBufferSec, min(ramCapSec, max(minLeadSec, thermalCapSec))).coerceIn(minLeadSec, 600)
    }
}
