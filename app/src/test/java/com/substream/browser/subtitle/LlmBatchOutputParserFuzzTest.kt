package com.substream.browser.subtitle

import org.junit.Assert.assertEquals
import org.junit.Test

class LlmBatchOutputParserFuzzTest {
    @Test fun parse_stripsPreambleAndHandlesPartialOutput() {
        val raw = "Sure! Here is the translation:\n<1>Hello world</1>\n<2>Truncated without close"
        val res = LlmBatchOutputParser.parse(raw, listOf(1, 2, 3))
        assertEquals(mapOf(1 to "Hello world"), res.translated)
        assertEquals(listOf(2, 3), res.failedIds)
    }

    @Test fun parse_rejectsRepetitionLoops() {
        val raw = "<1>wait now wait now wait now wait now wait now </1>\n<2>Fine line</2>"
        val res = LlmBatchOutputParser.parse(raw, listOf(1, 2))
        assertEquals(mapOf(2 to "Fine line"), res.translated)
        assertEquals(listOf(1), res.failedIds)
    }

    @Test fun parse_supportsBracketFallback() {
        val raw = "[1] First cue\n[2] Second cue"
        val res = LlmBatchOutputParser.parse(raw, listOf(1, 2))
        assertEquals(mapOf(1 to "First cue", 2 to "Second cue"), res.translated)
        assertEquals(emptyList<Int>(), res.failedIds)
    }
}
