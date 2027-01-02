package com.substream.browser.subtitle

import org.junit.Assert.assertTrue
import org.junit.Test

class WhisperCueSplitterTest {

    @Test
    fun splitsJfk11sLineWithinBudget() {
        val jfk = "And so my fellow Americans, ask not what your country can do for you, ask what you can do for your country."
        val cues = WhisperCueDeduplicator.splitLongSegment(0L, 11_000L, jfk, maxDurationMs = 6_500L, maxChars = 84)
        assertTrue("Expected >= 2 cues, got ${cues.size}", cues.size >= 2)
        for (c in cues) {
            val dur = c.endMs - c.startMs
            assertTrue("Cue duration ${dur}ms > 6500ms: ${c.text}", dur <= 6_500L)
            assertTrue("Cue length ${c.text.length} > 84: ${c.text}", c.text.length <= 84)
            assertTrue("Non-positive duration: $c", dur > 0L)
        }
        assertTrue("First cue must start at 0ms", cues.first().startMs == 0L)
        assertTrue("Last cue must end at 11000ms", cues.last().endMs == 11_000L)
    }

    @Test
    fun leavesShortCueUntouched() {
        val cues = WhisperCueDeduplicator.splitLongSegment(1000L, 4200L, "Hello world.", maxDurationMs = 6_500L, maxChars = 84)
        assertTrue(cues.size == 1 && cues[0].startMs == 1000L && cues[0].endMs == 4200L)
    }
}
