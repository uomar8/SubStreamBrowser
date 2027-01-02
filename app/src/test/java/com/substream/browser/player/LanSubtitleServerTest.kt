package com.substream.browser.player

import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.SubtitleDisplayMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanSubtitleServerTest {

    @Test
    fun webVttPrependsRlmOnArabicLinesWithoutBom() {
        val cues = listOf(SubtitleCue(index = 0, startMs = 1500, endMs = 3500, text = "Hello!", translatedText = "مرحبا!"))
        val vtt = LanSubtitleServer.exportCuesToWebVtt(cues, SubtitleDisplayMode.TRANSLATED_ONLY)
        assertTrue(vtt.startsWith("WEBVTT\n\n"))
        assertFalse(vtt.startsWith("\uFEFF"))
        assertTrue(vtt.contains("00:00:01.500 --> 00:00:03.500"))
        assertTrue(vtt.contains("\u200Fمرحبا!"))
    }

    @Test
    fun srtIncludesBomAndRlePdfOnArabicLines() {
        val cues = listOf(SubtitleCue(index = 0, startMs = 1500, endMs = 3500, text = "Hello!", translatedText = "مرحبا!"))
        val srt = LanSubtitleServer.exportCuesToSrt(cues, SubtitleDisplayMode.TRANSLATED_ONLY)
        assertTrue(srt.startsWith("\uFEFF"))
        assertTrue(srt.contains("00:00:01,500 --> 00:00:03,500"))
        assertTrue(srt.contains("\u202Bمرحبا!\u202C"))
    }
}
