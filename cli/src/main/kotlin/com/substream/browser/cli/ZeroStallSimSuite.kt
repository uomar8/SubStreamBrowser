package com.substream.browser.cli

import com.substream.browser.player.PipelineProfile
import com.substream.browser.player.VadBin
import com.substream.browser.player.ZeroStallPlanner
import com.substream.browser.player.vad.Tier1DspGate
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

data class SimulationReport(
    val initialWaitSec: Double,
    val videoStallCount: Int,
    val subtitleStallCount: Int,
    val totalStallSec: Double,
    val firstStallMediaSec: Double?,
    val minVideoHeadroomSec: Double,
    val minSubtitleHeadroomSec: Double,
    val finalHeatClockSec: Double,
) {
    val totalStalls: Int get() = videoStallCount + subtitleStallCount
    val passedZeroStall: Boolean get() = totalStalls == 0
}

object PlaybackSimulator {

    fun simulate(
        bins: List<VadBin>,
        profile: PipelineProfile,
        initialWaitSec: Double,
        initialHeatSec: Double = 0.0,
        jitterFraction: Double = 0.0,
        playbackSpeed: Double = 1.0,
        seed: Int = 42,
    ): SimulationReport {
        val rng = Random(seed)
        fun jitter(): Double = if (jitterFraction <= 0.0) 1.0 else 1.0 + rng.nextDouble(-jitterFraction, jitterFraction)

        var fVid = 0.0
        var fAsr = 0.0
        var fMt = 0.0
        var heatClock = initialHeatSec.coerceAtLeast(0.0)

        var accumulatedStallSec = 0.0
        var videoStalls = 0
        var subStalls = 0
        var firstStallMediaSec: Double? = null
        var minVidHeadroom = Double.POSITIVE_INFINITY
        var minSubHeadroom = Double.POSITIVE_INFINITY

        val overlap = if (profile.concurrentCpuGpu) profile.contentionFactor else 1.0

        for (bin in bins) {
            val dt = bin.endSec - bin.startSec
            fVid += dt * profile.videoBitrateRatio * jitter()

            val speechSec = dt * bin.speechFraction.coerceIn(0.0, 1.0)
            if (speechSec > 0.05) {
                val thMult = ZeroStallPlanner.thermalMultiplier(heatClock, profile)
                val asrCost = speechSec * profile.whisperRtfColdP90 * overlap * thMult * jitter()
                val estTokens = bin.knownTokens?.toDouble() ?: (speechSec * profile.denseTokensPerSpeechSec)
                val effectiveTokRate = profile.mtDecodeTokPerSecCold / (overlap * thMult)
                val mtCost = (profile.mtPrefillSecPerBatch + (estTokens / effectiveTokRate)) * jitter()

                fAsr += asrCost
                fMt = if (profile.concurrentCpuGpu) max(fMt, fAsr) + mtCost else fMt + asrCost + mtCost
                heatClock += if (profile.concurrentCpuGpu) max(asrCost, mtCost) else (asrCost + mtCost)
            }

            val playheadWallTime = initialWaitSec + accumulatedStallSec + (bin.startSec / playbackSpeed)
            val vidHeadroom = playheadWallTime - fVid
            val subHeadroom = playheadWallTime - fMt
            minVidHeadroom = min(minVidHeadroom, vidHeadroom)
            minSubHeadroom = min(minSubHeadroom, subHeadroom)

            var binStall = 0.0
            if (vidHeadroom < 0.0) {
                videoStalls++
                binStall = max(binStall, -vidHeadroom)
            }
            if (subHeadroom < 0.0) {
                subStalls++
                binStall = max(binStall, -subHeadroom)
            }
            if (binStall > 0.0) {
                if (firstStallMediaSec == null) firstStallMediaSec = bin.startSec
                accumulatedStallSec += binStall
            }
        }

        return SimulationReport(
            initialWaitSec = initialWaitSec,
            videoStallCount = videoStalls,
            subtitleStallCount = subStalls,
            totalStallSec = accumulatedStallSec,
            firstStallMediaSec = firstStallMediaSec,
            minVideoHeadroomSec = if (minVidHeadroom.isFinite()) minVidHeadroom else 0.0,
            minSubtitleHeadroomSec = if (minSubHeadroom.isFinite()) minSubHeadroom else 0.0,
            finalHeatClockSec = heatClock,
        )
    }
}

object ScenarioFactory {

    private fun makeBins(
        durationSec: Int,
        binSizeSec: Int = 10,
        speechAt: (startSec: Int) -> Pair<Double, Int?>,
    ): List<VadBin> {
        val bins = mutableListOf<VadBin>()
        var t = 0
        while (t < durationSec) {
            val end = minOf(t + binSizeSec, durationSec)
            val (speechFrac, tokens) = speechAt(t)
            bins += VadBin(t.toDouble(), end.toDouble(), speechFrac, tokens)
            t = end
        }
        return bins
    }

    fun alternatingAnimeEpisode(): List<VadBin> = makeBins(durationSec = 24 * 60) { t ->
        when {
            t < 90 -> 0.85 to null
            t in 90 until 180 -> 0.0 to 0
            t in 720 until 740 -> 0.0 to 0
            t in 1020 until 1260 -> 0.95 to 46
            t >= 1350 -> 0.0 to 0
            else -> if ((t - 180) % 90 < 60) 0.85 to null else 0.0 to 0
        }
    }

    fun halfMusicHalfSpeech(musicFirst: Boolean): List<VadBin> = makeBins(durationSec = 40 * 60) { t ->
        val isMusic = if (musicFirst) t < 20 * 60 else t >= 20 * 60
        if (isMusic) 0.0 to 0 else 0.95 to null
    }

    fun heavyDialogueMovie(seed: Int = 101): List<VadBin> {
        val rng = Random(seed)
        return makeBins(durationSec = 90 * 60) { t ->
            if ((t % 420) in 400 until 420) 0.0 to 0 else rng.nextDouble(0.78, 0.96) to null
        }
    }

    fun minute40ThermalCliffStream(): List<VadBin> = makeBins(durationSec = 60 * 60) { 0.85 to null }

    fun standardMixedMovie(): List<VadBin> = makeBins(durationSec = 30 * 60) { t ->
        if (t % 120 < 70) 0.75 to null else 0.0 to 0
    }
}

object ZeroStallSimSuite {

    private data class TestCase(
        val name: String,
        val bins: List<VadBin>,
        val profile: PipelineProfile,
        val expectNaiveStall: Boolean = false,
    )

    fun runAll(out: (String) -> Unit = ::println): Int {
        val failures = mutableListOf<String>()

        val midRangeLocalLlm = PipelineProfile(
            videoBitrateRatio = 0.25,
            whisperRtfColdP90 = 0.42,
            mtPrefillSecPerBatch = 0.35,
            mtDecodeTokPerSecCold = 5.5,
            concurrentCpuGpu = true,
            contentionFactor = 1.15,
            thermalMaxSlowdown = 0.40,
            thermalTauSec = 300.0,
        )
        val thermalCliffProfile = PipelineProfile(
            videoBitrateRatio = 0.20,
            whisperRtfColdP90 = 0.40,
            mtPrefillSecPerBatch = 0.35,
            mtDecodeTokPerSecCold = 5.75,
            concurrentCpuGpu = true,
            contentionFactor = 1.15,
            thermalMaxSlowdown = 0.45,
            thermalTauSec = 420.0,
        )
        val slowNetworkFlagship = PipelineProfile(
            videoBitrateRatio = 1.35,
            whisperRtfColdP90 = 0.22,
            mtPrefillSecPerBatch = 0.20,
            mtDecodeTokPerSecCold = 18.0,
            concurrentCpuGpu = true,
            contentionFactor = 1.10,
            thermalMaxSlowdown = 0.30,
            thermalTauSec = 300.0,
        )
        val mlKitFallbackProfile = midRangeLocalLlm.copy(
            mtPrefillSecPerBatch = 0.08,
            mtDecodeTokPerSecCold = 35.0,
        )

        val cases = listOf(
            TestCase("1. Alternating Anime (24m)", ScenarioFactory.alternatingAnimeEpisode(), midRangeLocalLlm),
            TestCase("2A. Order: 20m Music -> 20m Speech", ScenarioFactory.halfMusicHalfSpeech(true), midRangeLocalLlm),
            TestCase("2B. Order: 20m Speech -> 20m Music", ScenarioFactory.halfMusicHalfSpeech(false), midRangeLocalLlm, true),
            TestCase("3. Heavy-Dialogue Movie (90m LLM)", ScenarioFactory.heavyDialogueMovie(), midRangeLocalLlm, true),
            TestCase("4. Minute-40 Thermal Cliff (60m)", ScenarioFactory.minute40ThermalCliffStream(), thermalCliffProfile, true),
            TestCase("5. Slow Network + Fast SoC (30m)", ScenarioFactory.standardMixedMovie(), slowNetworkFlagship),
        )

        val plansByName = mutableMapOf<String, Double>()
        for (tc in cases) {
            val plan = ZeroStallPlanner.computePlan(tc.bins, 0.0, 0.0, tc.profile)
            plansByName[tc.name] = plan.subtitleWaitSec
            val plannedSim = PlaybackSimulator.simulate(tc.bins, tc.profile, plan.combinedWaitSec)
            val naivePlan = ZeroStallPlanner.computePlan(tc.bins, 0.0, 0.0, tc.profile.copy(thermalMaxSlowdown = 0.0))
            val naiveSim = PlaybackSimulator.simulate(tc.bins, tc.profile, naivePlan.combinedWaitSec)
            val ok = plannedSim.passedZeroStall && (!tc.expectNaiveStall || !naiveSim.passedZeroStall)
            if (!ok) failures += "${tc.name}: plannedStalls=${plannedSim.totalStalls} naiveStalls=${naiveSim.totalStalls}"
            val naiveLabel = naiveSim.firstStallMediaSec?.let { "min%.1f(%dx)".format(it / 60.0, naiveSim.totalStalls) } ?: "none"
            out("SIM zero-stall[${tc.name}]: vid=${"%.1f".format(plan.videoWaitSec)}s sub=${"%.1f".format(plan.subtitleWaitSec)}s wait=${"%.1f".format(plan.combinedWaitSec)}s stalls=${plannedSim.totalStalls} naive=$naiveLabel ${if (ok) "PASS" else "FAIL"}")
        }

        // Invariant A: Order sensitivity (subtitle wait only; video still fetches bin 0)
        val musicFirst = plansByName.getValue("2A. Order: 20m Music -> 20m Speech")
        val speechFirst = plansByName.getValue("2B. Order: 20m Speech -> 20m Music")
        if (!(musicFirst == 0.0 && speechFirst > 120.0)) failures += "Order sensitivity: musicFirst=$musicFirst speechFirst=$speechFirst"

        // Invariant B: Pre-warmed SoC
        val thermalBins = ScenarioFactory.minute40ThermalCliffStream()
        val coldPlan = ZeroStallPlanner.computePlan(thermalBins, 0.0, 0.0, thermalCliffProfile, initialHeatSec = 0.0)
        val warmPlan = ZeroStallPlanner.computePlan(thermalBins, 0.0, 0.0, thermalCliffProfile, initialHeatSec = 420.0)
        val warmSim = PlaybackSimulator.simulate(thermalBins, thermalCliffProfile, warmPlan.combinedWaitSec, initialHeatSec = 420.0)
        if (!(warmPlan.combinedWaitSec > coldPlan.combinedWaitSec && warmSim.passedZeroStall)) failures += "Pre-warmed SoC invariant"

        // Invariant C: Slow network dominance
        val slowNetPlan = ZeroStallPlanner.computePlan(ScenarioFactory.standardMixedMovie(), 0.0, 0.0, slowNetworkFlagship)
        if (!(slowNetPlan.videoWaitSec > slowNetPlan.subtitleWaitSec && slowNetPlan.combinedWaitSec == slowNetPlan.videoWaitSec)) failures += "Slow-network dominance"

        // Invariant D: Engine recommendation
        val heavyBins = ScenarioFactory.heavyDialogueMovie()
        val llmPlan = ZeroStallPlanner.computePlan(heavyBins, 0.0, 0.0, midRangeLocalLlm)
        val mlKitPlan = ZeroStallPlanner.computePlan(heavyBins, 0.0, 0.0, mlKitFallbackProfile)
        if (!(mlKitPlan.combinedWaitSec < llmPlan.combinedWaitSec * 0.2)) failures += "Engine recommendation"

        // Invariant E: 0.94x Micro-pacing rescue
        val microSim = PlaybackSimulator.simulate(thermalBins, thermalCliffProfile, initialWaitSec = 15.0, playbackSpeed = 0.94)
        if (!microSim.passedZeroStall) failures += "0.94x micro-pacing rescue: stalls=${microSim.totalStalls}"

        // Invariant F: Mid-video early stall predictor
        val midPlan = ZeroStallPlanner.computePlan(thermalBins, 1200.0, 1230.0, thermalCliffProfile, initialHeatSec = 1000.0)
        if (!(midPlan.subtitleWaitSec > 0.0 && midPlan.guaranteedRunwaySec in 60.0..600.0)) failures += "Mid-video early warning: runway=${midPlan.guaranteedRunwaySec}"

        // Invariant G: Tier1DspGate skips silence & flat drone, keeps modulated speech
        val gate = Tier1DspGate()
        val silence = FloatArray(Tier1DspGate.BLOCK_SAMPLES)
        val drone = FloatArray(Tier1DspGate.BLOCK_SAMPLES) { i -> (sin(i * 0.05) * 0.02).toFloat() }
        val speech = FloatArray(Tier1DspGate.BLOCK_SAMPLES) { i ->
            val env = if ((i / 1200) % 2 == 0) 0.18 else 0.01
            (sin(i * 0.12) * env).toFloat()
        }
        val dspOk = gate.canSkipNeuralVad(silence) && gate.canSkipNeuralVad(drone) && !gate.canSkipNeuralVad(speech)
        if (!dspOk) failures += "Tier1DspGate invariant"

        // Invariant H: Dual-Line parser + VAD-valley cue aligner
        val skipOut = com.substream.browser.subtitle.VadValleyCueAligner.parseDualLineOutput("[SKIP]")
        val dualOut = com.substream.browser.subtitle.VadValleyCueAligner.parseDualLineOutput("SRC: Ask not what your country can do\nTR: لا تسأل ماذا يفعل بلدك | اسأل ماذا تفعل أنت")
        val probs = FloatArray(200) { i -> if (i in 92..108) 0.05f else 0.90f } // Clear valley at ~3.2s
        val aligned = com.substream.browser.subtitle.VadValleyCueAligner.align(dualOut.tr, 0.0, 6.4, probs)
        val alignOk = skipOut.skipped && !dualOut.skipped && dualOut.src.startsWith("Ask not") && aligned.size == 2 && aligned[0].endSec in 2.8..3.6
        if (!alignOk) failures += "VadValleyCueAligner invariant"

        // Invariant I: 3-part clip never squashes trailing cue below effectiveMinCue
        val threeParts = com.substream.browser.subtitle.VadValleyCueAligner.align(
            "الأول | الثاني | الثالث", 0.0, 3.0, FloatArray(100) { 0.85f }, minCueSec = 1.1,
        )
        val threeOk = threeParts.size == 3 && threeParts.all { (it.endSec - it.startSec) >= 0.99 }
        if (!threeOk) failures += "VadValleyCueAligner 3-part invariant"

        // Invariant J: ThermalGovernor tiers + dual-ceiling rule
        val cool = com.substream.browser.player.ThermalGovernor.evaluateCalibrated(0.50f, measuredRtf = 0.25)
        val hot = com.substream.browser.player.ThermalGovernor.evaluateCalibrated(0.92f, measuredRtf = 0.35)
        val crit = com.substream.browser.player.ThermalGovernor.evaluateCalibrated(1.02f, measuredRtf = 0.40)
        val ceiling = com.substream.browser.player.ThermalGovernor.targetSubtitleCeilingSec(10.0, 22.0, cool.lookaheadCeilingSec)
        val thermOk = cool.dualLineSrcEnabled && cool.lookaheadCeilingSec >= cool.sleepResumeFloorSec &&
            hot.dualLineSrcEnabled && !crit.dualLineSrcEnabled && crit.allowOverflowFallback && ceiling == 20.5
        if (!thermOk) failures += "ThermalGovernor invariant"

        // Invariant K: CoveredIntervals merging + canonicalMediaKey strips rotating signed tokens
        val ci = com.substream.browser.player.CoveredIntervals()
        ci.markCovered(0L, 10_000L)
        ci.markCovered(9_500L, 20_000L)
        ci.markCovered(20_001L, 30_000L)
        val k1 = com.substream.browser.player.CoveredIntervals.canonicalMediaKey("https://cdn.example.com/v/1.m3u8?token=aaa&expires=111", 7200_000L)
        val k2 = com.substream.browser.player.CoveredIntervals.canonicalMediaKey("https://cdn.example.com/v/1.m3u8?token=bbb&expires=999", 7200_000L)
        val ciOk = ci.snapshot().size == 1 && ci.contiguousEndFrom(5_000L) == 30_000L && !ci.isCovered(31_000L) && k1 == k2
        if (!ciOk) failures += "CoveredIntervals invariant"

        // Invariant L: 2-point OLS fitLatencyModel + negative-intercept zero-intercept guard
        val exactFit = com.substream.browser.player.PlannerStatistics.fitLatencyModel(listOf(50.0 to 1.4, 250.0 to 5.4))
        val negInterceptFit = com.substream.browser.player.PlannerStatistics.fitLatencyModel(listOf(50.0 to 0.5, 250.0 to 6.5))
        val olsOk = exactFit != null && kotlin.math.abs(exactFit.fixedOverheadSec - 0.4) < 0.01 &&
            kotlin.math.abs(exactFit.unitsPerSec - 50.0) < 0.1 &&
            negInterceptFit != null && negInterceptFit.fixedOverheadSec == 0.0
        if (!olsOk) failures += "fitLatencyModel invariant"

        // Invariant M: Log-normal/p10 network summary + Unavailable on empty input
        val netOkRes = com.substream.browser.player.PlannerStatistics.summarizeNetworkMbps(listOf(4.0, 5.2, 6.0, 8.5, 10.0, 12.0, 15.0))
        val netEmpty = com.substream.browser.player.PlannerStatistics.summarizeNetworkMbps(emptyList())
        val netStatsOk = netOkRes is com.substream.browser.player.NetworkProbeResult.Available &&
            netOkRes.lowBoundMbps > 0.0 && netOkRes.lowBoundMbps <= netOkRes.medianMbps &&
            netEmpty is com.substream.browser.player.NetworkProbeResult.Unavailable
        if (!netStatsOk) failures += "NetworkProbeResult invariant"

        // Invariant N: Strict WavParser skips odd-padded LIST chunk & rejects missing data chunk
        val fakeWav = ByteArray(12 + 24 + 13 + 1 + 8 + 32)
        val wbb = java.nio.ByteBuffer.wrap(fakeWav).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        "RIFF".toByteArray().copyInto(fakeWav, 0); wbb.putInt(4, fakeWav.size - 8)
        "WAVE".toByteArray().copyInto(fakeWav, 8)
        "fmt ".toByteArray().copyInto(fakeWav, 12); wbb.putInt(16, 16)
        wbb.putShort(20, 1); wbb.putShort(22, 1); wbb.putInt(24, 16000); wbb.putInt(28, 32000); wbb.putShort(32, 2); wbb.putShort(34, 16)
        "LIST".toByteArray().copyInto(fakeWav, 36); wbb.putInt(40, 5) // odd chunk -> padded to 6 bytes
        val dataPos = 36 + 8 + 6
        "data".toByteArray().copyInto(fakeWav, dataPos); wbb.putInt(dataPos + 4, 32)
        val wavOk = com.substream.browser.subtitle.WavParser.parseHeader(fakeWav).getOrNull()?.dataSize == 32 &&
            com.substream.browser.subtitle.WavParser.parseHeader(fakeWav.copyOf(dataPos)).isFailure
        if (!wavOk) failures += "WavParser invariant"

        // Invariant O: Student-t margin + verdict + continuous VAD valley preference (0.005 beats 0.29)
        val margin = com.substream.browser.player.PlannerStatistics.safetyMarginSec(doubleArrayOf(0.1, -0.2, 0.3, -0.1, 0.2), 4, 0.5)
        val vExact = com.substream.browser.player.PlannerStatistics.verdict(10.0, 9.2, margin, 0.5)
        val vFail = com.substream.browser.player.PlannerStatistics.verdict(8.0, 9.2, margin, 0.5)
        val vProbs = FloatArray(120) { i ->
            when (i) {
                in 45..52 -> 0.29f  // quiet consonant
                in 62..68 -> 0.005f // true silence valley
                else -> 0.90f
            }
        }
        val vCues = com.substream.browser.subtitle.VadValleyCueAligner.align("جملة أولى | جملة ثانية", 0.0, 3.84, vProbs, minCueSec = 0.8)
        val statsOk = margin > 0.5 && vExact == com.substream.browser.player.BenchmarkVerdict.PASS_EXACT &&
            vFail == com.substream.browser.player.BenchmarkVerdict.FAIL_UNDERPREDICTED &&
            vCues.size == 2 && vCues[0].endSec in 1.9..2.3
        if (!statsOk) failures += "PlannerStatistics/ContinuousVAD invariant"

        out("SIM zero-stall[invariants]: A-O ${if (failures.isEmpty()) "PASS" else "FAIL (${failures.joinToString("; ")})"}")
        out("SIM zero-stall[micro-pace 0.94x]: wait=15.0s stalls=${microSim.totalStalls} minHeadroom=${"%.1f".format(microSim.minSubtitleHeadroomSec)}s")
        out("SIM zero-stall[90m engine]: LLM=${"%.1f".format(llmPlan.combinedWaitSec / 60.0)}m vs MLKit=${"%.1f".format(mlKitPlan.combinedWaitSec)}s")
        return if (failures.isEmpty()) 0 else 1
    }
}
