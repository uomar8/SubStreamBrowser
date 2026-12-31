package com.substream.browser.subtitle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OcrRoiCropperTest {
    @Test fun findAlphaBounds_transparentReturnsNull() {
        assertNull(OcrRoiCropper.findAlphaBounds(IntArray(100), 10, 10))
    }

    @Test fun findAlphaBounds_returnsTightBox() {
        val w = 20
        val h = 10
        val buf = IntArray(w * h)
        buf[3 * w + 5] = 0xFFFFFFFF.toInt()
        buf[6 * w + 12] = 0xCCFFFFFF.toInt()
        val rect = OcrRoiCropper.findAlphaBounds(buf, w, h)
        assertEquals(PixelRect(5, 3, 12, 6), rect)
    }
}
