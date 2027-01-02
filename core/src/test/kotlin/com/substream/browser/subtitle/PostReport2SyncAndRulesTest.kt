package com.substream.browser.subtitle

import com.substream.browser.data.DebugReportAnalyzer
import com.substream.browser.data.DebugReportValidator
import com.substream.browser.model.SubtitleCue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PostReport2SyncAndRulesTest {

    @Test fun vadAligner_trimsLeadingSilenceWithin250ms() {
        // 12s @ 32ms/frame = 375 frames: [0..5s] silent (0.02), [5..10s] speech (0.90), [10..12s] silent
        val frames = 375
        val probs = FloatArray(frames) { i ->
            val t = i * 0.032
            if (t in 5.0..10.0) 0.90f else 0.02f
        }
        val res = VadValleyCueAligner.alignWithStats("مرحبا بالعالم", 0.0, 12.0, probs)
        assertTrue("Expected cue[0] near 5.0s, got ${res.cues[0].startSec}", abs(res.cues[0].startSec - 5.0) <= 0.25)
        assertTrue("Expected leadTrimMs >= 4500, got ${res.leadTrimMs}", res.leadTrimMs >= 4500L)
    }

    @Test fun vadAligner_skipsInteriorSilencePause() {
        // 12s: speech [1..3s], silence [3..8s], speech [8..11s]
        val frames = 375
        val probs = FloatArray(frames) { i ->
            val t = i * 0.032
            if (t in 1.0..3.0 || t in 8.0..11.0) 0.92f else 0.01f
        }
        val res = VadValleyCueAligner.alignWithStats("الجملة الأولى | الجملة الثانية", 0.0, 12.0, probs)
        assertEquals(2, res.cues.size)
        assertTrue("Cue 0 must end near 3s, got ${res.cues[0].endSec}", res.cues[0].endSec <= 3.5)
        assertTrue("Cue 1 must start near 8s, got ${res.cues[1].startSec}", res.cues[1].startSec >= 7.5)
    }

    @Test fun vadAligner_handlesSteadyLowBgm() {
        // 12s: steady low BGM (0.28) + speech burst [4..9s] (0.90)
        val frames = 375
        val probs = FloatArray(frames) { i ->
            val t = i * 0.032
            if (t in 4.0..9.0) 0.90f else 0.28f
        }
        val res = VadValleyCueAligner.alignWithStats("نص تجريبي", 0.0, 12.0, probs)
        assertTrue("Expected start near 4.0s under BGM, got ${res.cues[0].startSec}", abs(res.cues[0].startSec - 4.0) <= 0.30)
        assertTrue("Expected end near 9.0s under BGM, got ${res.cues[0].endSec}", abs(res.cues[0].endSec - 9.0) <= 0.30)
    }

    @Test fun dedupTimed_advancesAndClampsStartMs() {
        val r = WhisperCueDeduplicator.trimLeadingOverlapTimed(
            previousText = "hello world good morning",
            previousEndMs = 4_000L,
            nextText = "good morning everyone here",
            nextStartMs = 3_000L,
            nextEndMs = 7_000L,
        )
        assertEquals("everyone here", r.text)
        assertTrue("startMs must be >= previousEndMs (4000), got ${r.startMs}", r.startMs >= 4_000L)
        assertEquals(0.5, r.trimmedRatio, 0.01)
    }

    @Test fun lintTimings_neverPushesNextStartLate() {
        val cues = listOf(
            SubtitleCue(0, 1_000L, 2_500L, "first"),
            SubtitleCue(1, 2_000L, 3_500L, "second"),
        )
        val (fixed, count) = SubtitleCleaner.lintTimings(cues)
        assertEquals(1, count)
        assertTrue("prev.endMs must not exceed next.startMs", fixed[0].endMs <= fixed[1].startMs)
        assertEquals("next.startMs must never be pushed late", 2_000L, fixed[1].startMs)
    }

    @Test fun validator_flagsUiClickAudioSyncAndHistoricalCrash() {
        val report = """
            === SubStream Browser Debug Report (Links Redacted) ===
            Verdict: crash=YES · errs=0 · logcatE=0 · auditErrs=0
            === Last Crash ===
            Version: 2.7.6
            Time: 2027-01-02 13:46:57 (LOW_MEMORY_LMK)
            PSS: 0 MB · RSS: 62 MB
            #EVT t_ms|sid:gen|sub|op|dur|kv
            1000|1:1|UI|CLICK|0|src=mini_play before=READY/pwr=1 after=READY/pwr=1 out=NO_OP
            1100|1:1|UI|CLICK|0|src=mini_close before=READY/pwr=1 after=READY/pwr=1/vid=1 out=FAIL_STILL_OPEN(pwr=1,vid=1)
            1500|1:1|UI|RESURRECT|400|after=mini_close by=PLAYER_LOAD
            2000|1:1|AUDIO|SYNC_WINDOW|0|win=0..12000 pcm=11500 ptsDrift=-500ms speech=4000..10000 leadTrim=0ms firstCue=100 cues=2
            3000|1:1|EX|PLAYER_READY|900|1280x720 dur=60000ms load=900ms
        """.trimIndent()
        val ids = DebugReportValidator.validate(report).findings.map { it.id }.toSet()
        assertTrue("Missing UI_CLICK_NOOP in $ids", "UI_CLICK_NOOP" in ids)
        assertTrue("Missing UI_CLOSE_FAILED in $ids", "UI_CLOSE_FAILED" in ids)
        assertTrue("Missing UI_CLOSE_RESURRECTED in $ids", "UI_CLOSE_RESURRECTED" in ids)
        assertTrue("Missing AUDIO_SYNC_PTS_DRIFT in $ids", "AUDIO_SYNC_PTS_DRIFT" in ids)
        assertTrue("Missing AUDIO_SYNC_UNTRIMMED_SILENCE in $ids", "AUDIO_SYNC_UNTRIMMED_SILENCE" in ids)
        assertTrue("Missing HISTORICAL_CRASH_MISLABELED in $ids", "HISTORICAL_CRASH_MISLABELED" in ids)
        assertTrue("Missing MISSING_PLAYER_READY_MILESTONE in $ids", "MISSING_PLAYER_READY_MILESTONE" in ids)
    }

    @Test fun analyzer_distinguishesHistoricalFromCurrentCrash() {
        val hist = "Verdict: crash=HIST(prev_build) · errs=0\n=== Last Crash ===\nVersion: 2.7.6"
        val curr = "Verdict: crash=YES · errs=0\n=== Last Crash ===\nVersion: 2.7.6"
        assertFalse(DebugReportAnalyzer.parseMetrics(hist).hasCrash)
        assertTrue(DebugReportAnalyzer.parseMetrics(curr).hasCrash)
    }

    @Test fun speechBandVad_rejectsSubBassRumble_keepsSpeechBand() {
        val sr = 16_000
        val totalSamples = sr * 4 // 2s sub-bass 80Hz explosion + 2s 1000Hz voice-band tone
        val pcm = ShortArray(totalSamples) { i ->
            val t = i.toDouble() / sr
            val freq = if (t < 2.0) 80.0 else 1000.0
            (kotlin.math.sin(2.0 * kotlin.math.PI * freq * t) * 14_000.0).toInt().toShort()
        }
        val env = SpeechBandVad.computeEnvelope(pcm, sr)
        val bassAvg = env.take(50).average()
        val speechAvg = env.drop(75).take(40).average()
        assertTrue("Speech band ($speechAvg) must strongly exceed 80Hz rumble ($bassAvg)", speechAvg > bassAvg * 2.0)
    }

    @Test fun thermalGovernor_calibratedForcesTrOnlyAtWarmAndAppliesHysteresis() {
        val thresholds = com.substream.browser.player.ThermalGovernor.ThermalThresholds(light = 0.85f, moderate = 0.95f, severe = 1.00f)
        val cool = com.substream.browser.player.ThermalGovernor.evaluateCalibrated(0.50f, thresholds = thresholds)
        assertTrue(cool.dualLineSrcEnabled)
        val warm = com.substream.browser.player.ThermalGovernor.evaluateCalibrated(0.82f, thresholds = thresholds)
        assertEquals(com.substream.browser.player.ThermalTier.WARM, warm.tier)
        assertTrue("Flagship policy keeps SRC: anchor enabled on WARM", warm.dualLineSrcEnabled)
        val stayWarm = com.substream.browser.player.ThermalGovernor.evaluateCalibrated(0.75f, thresholds = thresholds, previousTier = com.substream.browser.player.ThermalTier.WARM)
        assertEquals("Hysteresis band must hold WARM at 0.75f", com.substream.browser.player.ThermalTier.WARM, stayWarm.tier)
    }
}
