package com.substream.browser

import com.substream.browser.subtitle.SubtitleLoader
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AI-NOTE: Golden-file parser tests. Fixtures live in `app/src/test/resources/fixtures/` (anonymized, no URLs).
 * When a user log shows a subtitle that parsed wrong: copy a minimal sample here, add a test, then fix the parser.
 */
class SubtitleLoaderParsingTest {
    private val loader = SubtitleLoader(OkHttpClient())
    private fun fixture(name: String) =
        checkNotNull(javaClass.getResource("/fixtures/$name")) { "missing fixture $name" }.readText()

    @Test fun srt_handlesBomCrlfHtmlAndHours() {
        val cues = loader.parseSimpleVttOrSrt(fixture("sample.srt"))
        assertEquals(3, cues.size)
        assertEquals(1000L, cues[0].startMs)
        assertEquals("[John]: Hello there", cues[0].text)
        assertEquals("Line one\nLine two", cues[2].text)
        assertEquals(3_723_250L, cues[2].startMs)
    }

    @Test fun srt_flashCueGetsMinimumDuration() {
        val flash = loader.parseSimpleVttOrSrt(fixture("sample.srt"))[1]
        assertTrue(flash.endMs - flash.startMs >= 500)
    }

    @Test fun vtt_skipsHeaderNoteStyleAndGarbage() {
        val cues = loader.parseSimpleVttOrSrt(fixture("sample.vtt"))
        assertEquals(2, cues.size)
        assertEquals(1000L, cues[0].startMs)
        assertEquals("Voice tag removed", cues[1].text)
    }

    @Test fun cuesAreSortedAndReindexed() {
        val raw = "2\n00:00:09.000 --> 00:00:10.000\nB\n\n1\n00:00:01.000 --> 00:00:02.000\nA\n"
        val cues = loader.parseSimpleVttOrSrt(raw)
        assertEquals(listOf("A", "B"), cues.map { it.text })
        assertEquals(listOf(0, 1), cues.map { it.index })
    }

    @Test fun youtubeXml_v1() {
        val cues = loader.parseYoutubeXmlSubtitles(fixture("youtube_timedtext_v1.xml"))
        assertEquals(2, cues.size)
        assertEquals("Hello & welcome", cues[0].text)
        assertEquals(1500L, cues[0].startMs)
        assertEquals("It's fine", cues[1].text)
    }

    @Test fun youtubeXml_v3() {
        val cues = loader.parseYoutubeXmlSubtitles(fixture("youtube_timedtext_v3.xml"))
        assertEquals(listOf("First", "Second"), cues.map { it.text })
        assertEquals(4000L, cues[1].startMs)
    }

    @Test fun timestamps() {
        assertEquals(61_500L, loader.parseTimestampMs("01:01,500"))
        assertEquals(3_600_000L, loader.parseTimestampMs("01:00:00.000"))
    }

    @Test fun emptyOrGarbageInput() {
        assertTrue(loader.parseSimpleVttOrSrt("").isEmpty())
        assertTrue(loader.parseSimpleVttOrSrt("not a subtitle").isEmpty())
    }
}
