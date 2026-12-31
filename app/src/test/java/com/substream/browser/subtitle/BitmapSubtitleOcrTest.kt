package com.substream.browser.subtitle

import com.substream.browser.ai.OcrPreset
import com.substream.browser.ai.OcrTuningConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BitmapSubtitleOcrTest {

    @Test fun fingerprint_samePixelsMatch_differentDiffer() {
        val fpA = BitmapSubtitleOcr.computeBitmapFingerprint(100, 40) { x, y -> (x * 7 + y * 13) }
        val fpB = BitmapSubtitleOcr.computeBitmapFingerprint(100, 40) { x, y -> (x * 7 + y * 13) }
        val fpC = BitmapSubtitleOcr.computeBitmapFingerprint(100, 40) { x, y -> (x * 11 + y * 13) }
        val fpD = BitmapSubtitleOcr.computeBitmapFingerprint(120, 40) { x, y -> (x * 7 + y * 13) }
        assertEquals(fpA, fpB)
        assertNotEquals(fpA, fpC)
        assertNotEquals(fpA, fpD)
    }

    @Test fun fingerprint_colorToleranceBucketsMinorFadeChanges() {
        val base = BitmapSubtitleOcr.computeBitmapFingerprint(100, 40, gridSize = 8, colorTolerance = 15) { _, _ -> 0xFF808080.toInt() }
        val slight = BitmapSubtitleOcr.computeBitmapFingerprint(100, 40, gridSize = 8, colorTolerance = 15) { _, _ -> 0xFF828486.toInt() }
        val large = BitmapSubtitleOcr.computeBitmapFingerprint(100, 40, gridSize = 8, colorTolerance = 15) { _, _ -> 0xFF202020.toInt() }
        assertEquals(base, slight)
        assertNotEquals(base, large)
    }

    @Test fun cleanOcrText_joinsCleanLinesAndDropsNoise() {
        val raw = "  \n  Hello   world! \n --- \n  Second\tline  \n   "
        assertEquals("Hello world!\nSecond line", BitmapSubtitleOcr.cleanOcrText(raw))
    }

    @Test fun cleanOcrText_returnsNullOnBlankOrSymbolsOnly() {
        assertNull(BitmapSubtitleOcr.cleanOcrText(""))
        assertNull(BitmapSubtitleOcr.cleanOcrText("   \n  ...  \n --- "))
    }

    @Test fun cleanOcrText_respectsTuningFiltersAndMerge() {
        val cfg = OcrTuningConfig(
            minLineChars = 3,
            minAlphaNumRatio = 0.5f,
            stripNoiseSymbols = true,
            mergeLines = true,
            maxLines = 2,
        )
        val raw = "| Hi |\n| First line |\n!!! A !!!\n~ Second line ~\nThird line"
        assertEquals("First line Second line", BitmapSubtitleOcr.cleanOcrText(raw, cfg))
    }

    @Test fun ocrTuningConfig_presetsAndClampingWork() {
        OcrPreset.entries.forEach { preset ->
            val cfg = OcrTuningConfig().withPreset(preset)
            assertEquals(preset, cfg.preset)
            assertTrue(cfg.maxImageWidthPx in 640..1920)
            assertTrue(cfg.dedupeGridSize in 4..16)
            assertTrue(cfg.colorTolerance in 0..48)
            assertTrue(cfg.minIntervalMs in 0L..500L)
            assertTrue(cfg.minConfidence in 0f..0.95f)
            assertTrue(cfg.minLineChars in 1..6)
            assertTrue(cfg.maxLines in 1..6)
        }
        val clamped = OcrTuningConfig(maxImageWidthPx = 9999, dedupeGridSize = 1, minConfidence = 2f, maxLines = 0).sanitized()
        assertEquals(1920, clamped.maxImageWidthPx)
        assertEquals(4, clamped.dedupeGridSize)
        assertEquals(0.95f, clamped.minConfidence, 0.001f)
        assertEquals(1, clamped.maxLines)
    }
}
