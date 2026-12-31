package com.substream.browser

import com.substream.browser.data.SubtitlePresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** AI-NOTE: Presets must stay inside the slider ranges of SubtitleStyleControls, or the UI shows out-of-range values. */
class SubtitlePresetsTest {
    @Test fun namesAreUniqueAndNonEmpty() {
        val names = SubtitlePresets.ALL.map { it.name }
        assertTrue(names.all { it.isNotBlank() })
        assertEquals(names.size, names.toSet().size)
    }

    @Test fun valuesInsideSliderRanges() {
        for (p in SubtitlePresets.ALL) {
            assertTrue(p.name, p.translatedSizeSp in 12f..32f)
            assertTrue(p.name, p.originalSizeSp in 10f..26f)
            assertTrue(p.name, p.bgOpacity in 0f..1f)
            assertTrue(p.name, p.paddingDp in 2..24)
            assertTrue(p.name, p.cornerRadiusDp in 0..20)
            assertTrue(p.name, p.bottomMarginDp in 0..80)
        }
    }
}
