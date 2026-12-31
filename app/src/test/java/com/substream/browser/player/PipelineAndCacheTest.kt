package com.substream.browser.player

import com.substream.browser.model.SubtitleCue
import com.substream.browser.subtitle.WhisperSubtitleCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.File

/** AI-NOTE: Pure JVM tests for PipelineMath (RTF cushion + bottleneck) and WhisperSubtitleCache disk round-trip. */
class PipelineAndCacheTest {

    @Test fun recommendedCushionAdaptsToWhisperRtf() {
        assertEquals(10_000L, PipelineMath.recommendedCushionMs(0.45f))
        assertEquals(18_000L, PipelineMath.recommendedCushionMs(0.82f))
        assertEquals(25_000L, PipelineMath.recommendedCushionMs(1.15f))
    }

    @Test fun bottleneckIdentifiesSlowestStage() {
        assertEquals("Ready", PipelineMath.computeBottleneck(30_000L, true, 20_000L, true, 15_000L))
        assertEquals("Whisper", PipelineMath.computeBottleneck(30_000L, true, 4_000L, true, 12_000L))
        assertEquals("Translate", PipelineMath.computeBottleneck(30_000L, true, 18_000L, true, 3_000L))
        assertEquals("Video", PipelineMath.computeBottleneck(2_000L, true, 18_000L, true, 15_000L))
    }

    @Test fun whisperCacheRoundTripsCuesAndCoveredEndMs() {
        val dir = File.createTempFile("whisper_cache_test", "").apply { delete(); mkdirs() }
        try {
            val cache = WhisperSubtitleCache(dir)
            val cues = listOf(
                SubtitleCue(0, 1000L, 3500L, "Hello world", "مرحبا بالعالم"),
                SubtitleCue(1, 4000L, 6500L, "How are you?", null),
            )
            cache.save("https://example.com/v.mp4", "ar", cues, coveredEndMs = 20_000L)
            val loaded = cache.load("https://example.com/v.mp4", "ar")
            assertNotNull(loaded)
            assertEquals(20_000L, loaded!!.coveredEndMs)
            assertEquals(2, loaded.cues.size)
            assertEquals("مرحبا بالعالم", loaded.cues[0].translatedText)
            assertEquals(null, loaded.cues[1].translatedText)
        } finally {
            dir.deleteRecursively()
        }
    }
}
