package com.substream.browser.subtitle

import org.junit.Assert.assertEquals
import org.junit.Test

class WhisperCueDeduplicatorTest {
    @Test fun trimLeadingOverlap_removesRepeatedTailHeadPhrase() {
        assertEquals("before dark", WhisperCueDeduplicator.trimLeadingOverlap("We need to go now.", "go now before dark"))
        assertEquals("New sentence", WhisperCueDeduplicator.trimLeadingOverlap("Completely different", "New sentence"))
        assertEquals("", WhisperCueDeduplicator.trimLeadingOverlap("Exact match", "exact match!"))
    }
}
