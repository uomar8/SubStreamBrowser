package com.substream.browser.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmBatchOutputParserHostileTest {

    @Test
    fun stripsThinkBlocksAndPreamble_preservingStrictCueAlignment() {
        val raw = """
            Here is the translation:
            <think>
            Let me check <0>WRONG DRAFT</0> and <2>ANOTHER DRAFT</2>
            </think>
            <0>مرحبا</0>
            <2>وداعا</2>
        """.trimIndent()

        val res = LlmBatchOutputParser.parse(raw, expectedIds = listOf(0, 1, 2))
        assertEquals("مرحبا", res.translated[0])
        assertEquals("وداعا", res.translated[2])
        assertTrue("Missing cue 1 must never shift cue 2 into slot 1", 1 !in res.translated)
        assertEquals(listOf(1), res.failedIds)
    }

    @Test
    fun rejectsUnclosedThinkBlockAndRepetitionLoops() {
        val truncated = "<0>Good line</0><think><1>unfinished reasoning"
        val r1 = LlmBatchOutputParser.parse(truncated, expectedIds = listOf(0, 1))
        assertEquals("Good line", r1.translated[0])
        assertEquals(listOf(1), r1.failedIds)

        val looping = "<0>" + "repeating ".repeat(6) + "</0><1>Clean</1>"
        val r2 = LlmBatchOutputParser.parse(looping, expectedIds = listOf(0, 1))
        assertTrue(0 !in r2.translated)
        assertEquals("Clean", r2.translated[1])
        assertEquals(listOf(0), r2.failedIds)
    }

    @Test
    fun supportsBracketFallbackWithoutOverwritingPrimaryTags() {
        val raw = "<0>Primary</0>\n[0] Duplicate\n[1] Fallback line"
        val res = LlmBatchOutputParser.parse(raw, expectedIds = listOf(0, 1))
        assertEquals("Primary", res.translated[0])
        assertEquals("Fallback line", res.translated[1])
        assertTrue(res.failedIds.isEmpty())
    }
}
