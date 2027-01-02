package com.substream.browser.subtitle

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.substream.browser.ai.OcrPreprocessMode
import com.substream.browser.ai.OcrTuningConfig
import com.substream.browser.model.AiTrace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

/**
 * On-device offline OCR for bitmap subtitles (PGS / VobSub in .mkv) via ML Kit Text Recognition.
 * Lazy-initialized on first bitmap cue so cold start pays zero overhead.
 */
class BitmapSubtitleOcr(
    private val tuningProvider: () -> OcrTuningConfig = { OcrTuningConfig() },
) {
    data class OcrTestResult(
        val sourceLabel: String,
        val originalWidth: Int,
        val originalHeight: Int,
        val processedWidth: Int,
        val processedHeight: Int,
        val fingerprint: Long,
        val elapsedMs: Long,
        val paramsSummary: String,
        val expectedText: String,
        val rawText: String,
        val rawLines: List<String>,
        val cleanedText: String?,
        val previewBitmap: Bitmap?,
        val error: String? = null,
    )

    @Volatile private var recognizer: TextRecognizer? = null
    @Volatile private var lastFingerprint: Long = 0L
    @Volatile private var lastText: String? = null
    @Volatile private var lastRunMs: Long = 0L
    private val gen = com.substream.browser.model.SessionGeneration()

    private fun getOrCreateRecognizerLocked(): TextRecognizer =
        recognizer ?: TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).also {
            recognizer = it
            AiTrace.log("OCR_INIT", "ML Kit Latin text recognizer initialized")
        }

    suspend fun recognize(bitmap: Bitmap): String? = withContext(Dispatchers.IO) {
        if (bitmap.isRecycled || bitmap.width < MIN_MLKIT_IMAGE_PX || bitmap.height < MIN_MLKIT_IMAGE_PX) return@withContext null
        val cfg = tuningProvider()
        val now = SystemClock.elapsedRealtime()
        if (cfg.minIntervalMs > 0L && now - lastRunMs < cfg.minIntervalMs) return@withContext lastText
        val fp = computeBitmapFingerprint(
            bitmap.width, bitmap.height, cfg.dedupeGridSize, cfg.colorTolerance,
        ) { x, y -> bitmap.getPixel(x, y) }
        if (fp == lastFingerprint) return@withContext lastText
        var processed: Bitmap? = null
        try {
            processed = preprocessBitmap(bitmap, cfg)
            if (processed.width < MIN_MLKIT_IMAGE_PX || processed.height < MIN_MLKIT_IMAGE_PX) return@withContext null
            val callGen = gen.current()
            val t0 = SystemClock.elapsedRealtime()
            val task = synchronized(this@BitmapSubtitleOcr) {
                getOrCreateRecognizerLocked().process(InputImage.fromBitmap(processed, 0))
            }
            val result = awaitTask(task)
            val elapsed = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L)
            val filteredRaw = filterLinesByConfidence(result, cfg.minConfidence).first
            val cleaned = cleanOcrText(filteredRaw, cfg)
            if (gen.isCurrent(callGen)) {
                lastFingerprint = fp
                lastText = cleaned
                lastRunMs = SystemClock.elapsedRealtime()
            }
            AiTrace.lastOcrEvent = "ok ${elapsed}ms ${processed.width}x${processed.height} ${if (cleaned != null) "len=${cleaned.length}" else "empty"}"
            if (AiTrace.debugEnabled) AiTrace.log("OCR_RUN", AiTrace.lastOcrEvent)
            cleaned
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = "${e.javaClass.simpleName}: ${e.message?.take(80)}"
            AiTrace.lastOcrEvent = "err: $msg"
            AiTrace.log("OCR_ERR", msg)
            null
        }
    }

    /** Debug Lab entry point: bypasses dedupe/throttle and returns full raw + cleaned diagnostics. */
    suspend fun runDiagnosticTest(
        bitmap: Bitmap,
        sourceLabel: String,
        expectedText: String = "",
    ): OcrTestResult = withContext(Dispatchers.IO) {
        val cfg = tuningProvider()
        val fp = computeBitmapFingerprint(
            bitmap.width, bitmap.height, cfg.dedupeGridSize, cfg.colorTolerance,
        ) { x, y -> bitmap.getPixel(x, y) }
        var processed: Bitmap? = null
        try {
            processed = preprocessBitmap(bitmap, cfg)
            val t0 = SystemClock.elapsedRealtime()
            val result = awaitTask(synchronized(this@BitmapSubtitleOcr) { getOrCreateRecognizerLocked().process(InputImage.fromBitmap(processed, 0)) })
            val elapsed = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L)
            val (filteredRaw, linesMeta) = filterLinesByConfidence(result, cfg.minConfidence)
            val cleaned = cleanOcrText(filteredRaw, cfg)
            val preview = processed.copy(Bitmap.Config.ARGB_8888, false)
            AiTrace.lastOcrEvent = "lab ${elapsed}ms ${processed.width}x${processed.height}"
            OcrTestResult(
                sourceLabel = sourceLabel,
                originalWidth = bitmap.width,
                originalHeight = bitmap.height,
                processedWidth = processed.width,
                processedHeight = processed.height,
                fingerprint = fp,
                elapsedMs = elapsed,
                paramsSummary = cfg.toSummaryString(),
                expectedText = expectedText,
                rawText = result.text,
                rawLines = linesMeta,
                cleanedText = cleaned,
                previewBitmap = preview,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            OcrTestResult(
                sourceLabel = sourceLabel,
                originalWidth = bitmap.width,
                originalHeight = bitmap.height,
                processedWidth = processed?.width ?: bitmap.width,
                processedHeight = processed?.height ?: bitmap.height,
                fingerprint = fp,
                elapsedMs = 0L,
                paramsSummary = cfg.toSummaryString(),
                expectedText = expectedText,
                rawText = "",
                rawLines = emptyList(),
                cleanedText = null,
                previewBitmap = null,
                error = "${e.javaClass.simpleName}: ${e.message?.take(120)}",
            )
        } finally {
            if (processed != null && processed !== bitmap && !processed.isRecycled) {
                processed.recycle()
            }
        }
    }

    fun close() {
        synchronized(this) {
            gen.next()
            runCatching { recognizer?.close() }
            recognizer = null
            lastFingerprint = 0L
            lastText = null
            lastRunMs = 0L
        }
    }

    private fun filterLinesByConfidence(
        result: com.google.mlkit.vision.text.Text,
        minConfidence: Float,
    ): Pair<String, List<String>> {
        val kept = mutableListOf<String>()
        val meta = mutableListOf<String>()
        for (block in result.textBlocks) {
            for (line in block.lines) {
                val conf = line.confidence
                val confLabel = if (conf >= 0f) String.format(Locale.US, "%.2f", conf) else "n/a"
                val pass = minConfidence <= 0f || conf < 0f || conf >= minConfidence
                meta.add("[conf=$confLabel${if (pass) "" else " DROP"}] ${line.text}")
                if (pass) kept.add(line.text)
            }
        }
        return kept.joinToString("\n") to meta
    }

    private fun preprocessBitmap(src: Bitmap, cfg: OcrTuningConfig): Bitmap {
        var cur = cropTransparentMargins(src)
        val scaled = if (cfg.upscaleSmallBitmaps && cur.width in 1 until cfg.maxImageWidthPx && cur.height in 1..180) {
            val targetW = (cur.width * 2).coerceAtMost(cfg.maxImageWidthPx)
            val scale = targetW.toFloat() / cur.width.toFloat()
            val targetH = (cur.height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(cur, targetW, targetH, true)
        } else if (cur.width > cfg.maxImageWidthPx) {
            val scale = cfg.maxImageWidthPx.toFloat() / cur.width.toFloat()
            val h = (cur.height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(cur, cfg.maxImageWidthPx, h, true)
        } else cur
        if (scaled !== cur && cur !== src && !cur.isRecycled) cur.recycle()
        cur = scaled
        val mode = when (cfg.preprocessMode) {
            OcrPreprocessMode.AUTO -> if (isMostlyDark(cur)) OcrPreprocessMode.NONE else OcrPreprocessMode.ENHANCE_CONTRAST
            else -> cfg.preprocessMode
        }
        if (mode == OcrPreprocessMode.NONE) return cur
        val out = Bitmap.createBitmap(cur.width, cur.height, Bitmap.Config.ARGB_8888)
        val matrix = when (mode) {
            OcrPreprocessMode.ENHANCE_CONTRAST -> ColorMatrix().apply {
                setSaturation(0f)
                val c = 1.55f
                val t = (-0.5f * c + 0.5f) * 255f
                postConcat(ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, t, 0f, c, 0f, 0f, t, 0f, 0f, c, 0f, t, 0f, 0f, 0f, 1f, 0f)))
            }
            OcrPreprocessMode.INVERT_LIGHT_TEXT -> ColorMatrix().apply {
                setSaturation(0f)
                postConcat(ColorMatrix(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)))
            }
            else -> ColorMatrix()
        }
        Canvas(out).drawBitmap(cur, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(matrix) })
        if (cur !== src && cur !== out && !cur.isRecycled) cur.recycle()
        return out
    }

    private fun cropTransparentMargins(src: Bitmap): Bitmap {
        if (!src.hasAlpha() || src.width * src.height > 1920 * 1080) return src
        val px = IntArray(src.width * src.height)
        src.getPixels(px, 0, src.width, 0, 0, src.width, src.height)
        val b = OcrRoiCropper.findAlphaBounds(px, src.width, src.height) ?: return src
        val pad = 16
        val left = (b.left - pad).coerceAtLeast(0)
        val top = (b.top - pad).coerceAtLeast(0)
        val right = (b.right + pad).coerceAtMost(src.width - 1)
        val bottom = (b.bottom + pad).coerceAtMost(src.height - 1)
        val cw = right - left + 1
        val ch = bottom - top + 1
        if (cw < MIN_MLKIT_IMAGE_PX || ch < MIN_MLKIT_IMAGE_PX) return src
        if (cw >= src.width * 9 / 10 && ch >= src.height * 9 / 10) return src
        return Bitmap.createBitmap(src, left, top, cw, ch)
    }

    private fun isMostlyDark(bmp: Bitmap): Boolean {
        val sx = (bmp.width / 6).coerceAtLeast(1)
        val sy = (bmp.height / 4).coerceAtLeast(1)
        var dark = 0; var total = 0
        var y = sy / 2
        while (y < bmp.height) {
            var x = sx / 2
            while (x < bmp.width) {
                val p = bmp.getPixel(x, y)
                val lum = (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
                if (lum < 110) dark++
                total++
                x += sx
            }
            y += sy
        }
        return total == 0 || dark * 2 >= total
    }

    private suspend fun <T> awaitTask(task: com.google.android.gms.tasks.Task<T>): T =
        suspendCancellableCoroutine { cont ->
            task.addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resumeWithException(it) }
                .addOnCanceledListener { if (cont.isActive) cont.cancel() }
        }

    companion object {
        const val MIN_MLKIT_IMAGE_PX = 32

        internal fun computeBitmapFingerprint(
            width: Int,
            height: Int,
            gridSize: Int = 8,
            colorTolerance: Int = 0,
            samplePixel: (x: Int, y: Int) -> Int,
        ): Long {
            val g = gridSize.coerceIn(4, 16)
            val bucket = (colorTolerance.coerceIn(0, 48) + 1)
            var h = 1125899906842597L
            h = 31L * h + width
            h = 31L * h + height
            val stepX = (width / g).coerceAtLeast(1)
            val stepY = (height / g).coerceAtLeast(1)
            var y = stepY / 2
            while (y < height) {
                var x = stepX / 2
                while (x < width) {
                    val px = samplePixel(x, y)
                    val q = if (bucket > 1) {
                        val a = ((px ushr 24) and 0xFF) / bucket
                        val r = ((px shr 16) and 0xFF) / bucket
                        val gr = ((px shr 8) and 0xFF) / bucket
                        val b = (px and 0xFF) / bucket
                        ((a.toLong() shl 24) or (r.toLong() shl 16) or (gr.toLong() shl 8) or b.toLong())
                    } else px.toLong()
                    h = 31L * h + q
                    x += stepX
                }
                y += stepY
            }
            return h
        }

        internal fun cleanOcrText(raw: String, cfg: OcrTuningConfig = OcrTuningConfig()): String? {
            val lines = raw.lineSequence()
                .map { line ->
                    var s = line.trim().replace(Regex("\\s+"), " ")
                    if (cfg.stripNoiseSymbols) {
                        s = s.trim('|', '¦', '~', '•', '·').replace(Regex("\\s+"), " ").trim()
                    }
                    s
                }
                .filter { line ->
                    if (line.length < cfg.minLineChars) return@filter false
                    val alphaNum = line.count { it.isLetterOrDigit() }
                    if (alphaNum == 0) return@filter false
                    alphaNum.toFloat() / line.length.toFloat() >= cfg.minAlphaNumRatio
                }
                .take(cfg.maxLines)
                .toList()
            if (lines.isEmpty()) return null
            return if (cfg.mergeLines) lines.joinToString(" ") else lines.joinToString("\n")
        }
    }
}
