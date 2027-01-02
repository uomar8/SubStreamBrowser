package com.substream.browser

import com.substream.browser.model.SubtitleCue
import com.substream.browser.subtitle.SubtitleCleaner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** AI-NOTE: Pure-JVM tests (no Android deps). Run: `./gradlew testDebugUnitTest`. Add a test with every subtitle bug fix. */
class SubtitleCleanerTest {
    private fun cue(i: Int, s: Long, e: Long, t: String = "hi") = SubtitleCue(i, s, e, t)

    @Test fun splitSpeaker_bracketTag() {
        val (prefix, body) = SubtitleCleaner.splitSpeakerPrefix("[John]: Hello there")
        assertTrue(prefix.startsWith("[John]"))
        assertEquals("Hello there", body)
    }

    @Test fun splitSpeaker_noTag_returnsOriginal() {
        assertEquals("" to "Just text", SubtitleCleaner.splitSpeakerPrefix("Just text"))
    }

    @Test fun lintTimings_fixesOverlap() {
        val (fixed, n) = SubtitleCleaner.lintTimings(listOf(cue(0, 0, 3000), cue(1, 2000, 5000)))
        assertTrue(n >= 1)
        assertTrue(fixed[0].endMs <= fixed[1].startMs)
    }

    @Test fun lintTimings_extendsFlashCue() {
        val (fixed, n) = SubtitleCleaner.lintTimings(listOf(cue(0, 1000, 1100), cue(1, 10_000, 12_000)))
        assertTrue(n >= 1)
        assertTrue(fixed[0].endMs - fixed[0].startMs >= 700)
    }

    @Test fun lintTimings_cleanInputUntouched() {
        val (_, n) = SubtitleCleaner.lintTimings(listOf(cue(0, 0, 2000), cue(1, 3000, 5000)))
        assertEquals(0, n)
    }

    @Test fun convertFps_scalesTimestamps() {
        val out = SubtitleCleaner.convertFps(listOf(cue(0, 25_000, 27_000)), 25.0, 23.976)
        assertTrue(out[0].startMs > 25_000)
    }

    @Test fun lintTimings_preservesMinDurationOnTightOverlap() {
        val (fixed, n) = SubtitleCleaner.lintTimings(listOf(cue(0, 1000, 1500), cue(1, 1010, 2000)))
        assertTrue(n >= 1)
        assertTrue(fixed[0].endMs - fixed[0].startMs >= 250L)
    }

    @Test fun lintTimings_singleShortCueExtended() {
        val (fixed, n) = SubtitleCleaner.lintTimings(listOf(cue(0, 5000, 5100)))
        assertEquals(1, n)
        assertEquals(6200L, fixed[0].endMs)
    }

    @Test fun convertFps_invalidFpsIsNoop() {
        val input = listOf(cue(0, 1000, 2000))
        assertEquals(input, SubtitleCleaner.convertFps(input, 0.0, 25.0))
    }
}
