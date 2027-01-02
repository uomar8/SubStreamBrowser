package com.substream.browser.settings

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.substream.browser.AppContainer
import com.substream.browser.model.AiTrace
import com.substream.browser.subtitle.BitmapSubtitleOcr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PGS_EXPECTED = "Don't move a muscle.\nWe only have 30 seconds left!"
private const val VOBSUB_EXPECTED = "Are you sure about this?\nLet's check the north gate."

/**
 * 3rd tab inside [DebugAiLabCard]: tests the offline ML Kit Bitmap Subtitle OCR pipeline
 * (Preprocess -> ML Kit TextRecognizer -> Confidence Filter -> Cleanup) using synthetic PGS/VobSub
 * bitmaps or any screenshot picked from the device.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DebugOcrLabTab(container: AppContainer) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ocr = remember(container) { BitmapSubtitleOcr { container.ocrTuningPrefs.config.value } }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<BitmapSubtitleOcr.OcrTestResult?>(null) }

    DisposableEffect(ocr) {
        onDispose { ocr.close() }
    }

    fun runSample(label: String, expected: String, bitmapProvider: () -> Bitmap?) {
        busy = true
        scope.launch {
            val prev = AiTrace.debugEnabled
            AiTrace.debugEnabled = true
            val bmp = withContext(Dispatchers.IO) { bitmapProvider() }
            if (bmp == null) {
                result = BitmapSubtitleOcr.OcrTestResult(
                    label, 0, 0, 0, 0, 0L, 0L,
                    container.ocrTuningPrefs.config.value.toSummaryString(),
                    expected, "", emptyList(), null, null, "Could not decode image.",
                )
            } else {
                val res = ocr.runDiagnosticTest(bmp, label, expected)
                result = res
                AiTrace.lastOcrLabReport = formatOcrLabReport(res)
                AiTrace.recordEvent("OCR", "OCR_LAB", durMs = res.elapsedMs, kv = "${res.originalWidth}x${res.originalHeight}->${res.processedWidth}x${res.processedHeight}")
            }
            ocr.close()
            AiTrace.debugEnabled = prev
            busy = false
        }
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            runSample("Picked Image", "") {
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            }
        }
    }

    Text(
        "Tests the Bitmap Subtitle OCR pipeline (Preprocess → ML Kit Latin → Confidence Gate → Cleanup). Uses your live OCR preset/params.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Button(
            enabled = !busy,
            onClick = { runSample("Synthetic PGS (White/Black Outline)", PGS_EXPECTED) { renderSyntheticPgs() } },
        ) {
            if (busy) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            else Text("PGS Sample")
        }
        OutlinedButton(
            enabled = !busy,
            onClick = { runSample("Noisy VobSub (Yellow Italic)", VOBSUB_EXPECTED) { renderNoisyVobSub() } },
        ) { Text("Noisy VobSub") }
        OutlinedButton(
            enabled = !busy,
            onClick = { imagePicker.launch("image/*") },
        ) { Text("Pick Image") }
    }

    result?.let { r ->
        r.previewBitmap?.takeIf { !it.isRecycled }?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Preprocessed OCR preview",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 120.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(androidx.compose.ui.graphics.Color.Black),
            )
        }
        DebugTraceBlock(
            "INPUT & PARAMS",
            "Source: ${r.sourceLabel}\n" +
                "Size: ${r.originalWidth}x${r.originalHeight} → ${r.processedWidth}x${r.processedHeight} · " +
                "FP: ${java.lang.Long.toHexString(r.fingerprint)} · ${r.elapsedMs}ms\n${r.paramsSummary}",
            isError = r.error != null,
        )
        r.error?.let { DebugTraceBlock("ERROR", it, isError = true) }
        if (r.expectedText.isNotBlank()) DebugTraceBlock("EXPECTED ANSWER (GROUND TRUTH)", r.expectedText)
        DebugTraceBlock(
            "RAW ML KIT OUTPUT",
            "text: ${r.rawText.ifBlank { "(empty)" }}\n" + r.rawLines.joinToString("\n").ifBlank { "(no lines)" },
        )
        DebugTraceBlock("CLEANED SUBTITLE OUTPUT", r.cleanedText ?: "(filtered / empty)")
    }
}

private fun renderSyntheticPgs(): Bitmap {
    val bmp = Bitmap.createBitmap(1280, 220, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.drawColor(Color.rgb(18, 22, 28))
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; textSize = 54f; textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        style = Paint.Style.STROKE; strokeWidth = 8f
    }
    val fill = Paint(stroke).apply { color = Color.WHITE; style = Paint.Style.FILL }
    PGS_EXPECTED.lines().forEachIndexed { i, line ->
        val y = 90f + i * 74f
        canvas.drawText(line, 640f, y, stroke)
        canvas.drawText(line, 640f, y, fill)
    }
    return bmp
}

private fun renderNoisyVobSub(): Bitmap {
    val bmp = Bitmap.createBitmap(720, 140, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.drawColor(Color.rgb(52, 54, 62))
    val noise = Paint().apply { color = Color.argb(65, 210, 210, 195); strokeWidth = 2f }
    for (i in 0..720 step 24) canvas.drawLine(i.toFloat(), 0f, i.toFloat(), 140f, noise)
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK; textSize = 36f; textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
        style = Paint.Style.STROKE; strokeWidth = 5f
    }
    val fill = Paint(stroke).apply { color = Color.rgb(245, 225, 110); style = Paint.Style.FILL }
    VOBSUB_EXPECTED.lines().forEachIndexed { i, line ->
        val y = 58f + i * 48f
        canvas.drawText(line, 360f, y, stroke)
        canvas.drawText(line, 360f, y, fill)
    }
    return bmp
}

private fun formatOcrLabReport(r: BitmapSubtitleOcr.OcrTestResult): String = buildString {
    appendLine("[OCR Lab] ${r.sourceLabel} · ${r.originalWidth}x${r.originalHeight}->${r.processedWidth}x${r.processedHeight} · ${r.elapsedMs}ms")
    appendLine("Params: ${r.paramsSummary}")
    r.error?.let { appendLine("Error: $it") }
    if (r.expectedText.isNotBlank()) appendLine("Expected: ${r.expectedText.replace("\n", " | ")}")
    appendLine("Raw Text: ${r.rawText.ifBlank { "(empty)" }.replace("\n", " | ")}")
    if (r.rawLines.isNotEmpty()) {
        appendLine("Lines:")
        r.rawLines.forEach { appendLine("  $it") }
    }
    appendLine("Cleaned: ${r.cleanedText?.replace("\n", " | ") ?: "(filtered / empty)"}")
}.trimEnd()
