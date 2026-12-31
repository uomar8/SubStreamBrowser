package com.substream.browser.subtitle

data class PixelRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = (right - left + 1).coerceAtLeast(0)
    val height: Int get() = (bottom - top + 1).coerceAtLeast(0)
}

/**
 * Pure-Kotlin tight alpha bounding-box cropper for full-frame 1080p `.mkv` PGS/VobSub bitmaps.
 * Cuts transparent margins before ML Kit preprocessing/OCR for dramatic speed & memory savings.
 */
object OcrRoiCropper {
    fun findAlphaBounds(
        argb: IntArray,
        width: Int,
        height: Int,
        alphaThreshold: Int = 24,
    ): PixelRect? {
        if (width <= 0 || height <= 0 || argb.size < width * height) return null
        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                val alpha = (argb[rowOffset + x] ushr 24) and 0xFF
                if (alpha > alphaThreshold) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        return if (maxX < minX || maxY < minY) null else PixelRect(minX, minY, maxX, maxY)
    }
}
