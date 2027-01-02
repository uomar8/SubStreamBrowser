package com.substream.browser.subtitle

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectAudioAntiLoopTest {

    @Test
    fun detectsExactConsecutiveHallucinationLoopFromReport6() {
        val prev = listOf("تعبت من إنك بتعملي ده!")
        assertTrue(VadValleyCueAligner.isRepetitiveHallucination("تعبت من إنك بتعملي ده!", prev))
    }

    @Test
    fun detectsInternalPipeSegmentLoop() {
        assertTrue(VadValleyCueAligner.isRepetitiveHallucination("بيعمل ده | بيعمل ده", emptyList()))
    }

    @Test
    fun allowsDistinctNormalDialogue() {
        val prev = listOf("مرحباً يا سيد حلزون")
        assertFalse(VadValleyCueAligner.isRepetitiveHallucination("أخيراً حان وقت الشواء!", prev))
    }

    @Test
    fun stripsInlineSrcAndTrLabelsFromReport7() {
        val raw = "SRC: Come on team! | TR: هيا يا فريق | TR: لا نضيع الوقت"
        val parsed = VadValleyCueAligner.parseDualLineOutput(raw)
        assertFalse(parsed.skipped)
        assertFalse("SRC leaked into tr: ${parsed.tr}", parsed.tr.contains("SRC:", ignoreCase = true))
        assertFalse("TR leaked into tr: ${parsed.tr}", parsed.tr.contains("TR:", ignoreCase = true))
        assertFalse("TR leaked into src: ${parsed.src}", parsed.src.contains("TR:", ignoreCase = true))
    }
}
