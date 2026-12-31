package com.substream.browser.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.substream.browser.ai.OcrPreprocessMode
import com.substream.browser.ai.OcrPreset
import com.substream.browser.ai.OcrTuningPrefs
import kotlin.math.roundToInt

/**
 * Simple presets + expandable "All Params" UI for Bitmap Subtitle OCR (PGS / VobSub in .mkv).
 * Mirrors [AiTuningSection] so simple and advanced users share one clean control panel.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OcrTuningSection(
    ocrTuningPrefs: OcrTuningPrefs,
    enabled: Boolean = true,
) {
    val context = LocalContext.current
    val cfg by ocrTuningPrefs.config.collectAsStateWithLifecycle()
    var showAdvanced by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("OCR Preset", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(
                    cfg.preset.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(enabled = enabled, onClick = { showAdvanced = !showAdvanced }) {
                Text(if (showAdvanced) "Hide Params" else "All Params")
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OcrPreset.entries.forEach { preset ->
                FilterChip(
                    enabled = enabled,
                    selected = cfg.preset == preset,
                    onClick = { ocrTuningPrefs.applyPreset(preset) },
                    label = { Text(preset.label) },
                )
            }
        }

        if (showAdvanced && enabled) {
            HorizontalDivider()
            Text("Image Preprocessing", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OcrPreprocessMode.entries.forEach { mode ->
                    FilterChip(
                        selected = cfg.preprocessMode == mode,
                        onClick = { ocrTuningPrefs.update { it.copy(preprocessMode = mode) } },
                        label = { Text(mode.label) },
                    )
                }
            }
            OcrSlider("Max Image Width", "${cfg.maxImageWidthPx} px", cfg.maxImageWidthPx.toFloat(), 640f..1920f) { v ->
                ocrTuningPrefs.update { it.copy(maxImageWidthPx = (v.roundToInt() / 160) * 160) }
            }
            OcrSwitchRow(
                title = "Upscale Small Subtitles (VobSub)",
                subtitle = "2× upscales bitmaps shorter than 60px for sharper DVD text",
                checked = cfg.upscaleSmallBitmaps,
                onChange = { on -> ocrTuningPrefs.update { it.copy(upscaleSmallBitmaps = on) } },
            )

            HorizontalDivider()
            Text("Dedupe & Performance", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            OcrSlider("Fingerprint Grid", "${cfg.dedupeGridSize}×${cfg.dedupeGridSize}", cfg.dedupeGridSize.toFloat(), 4f..16f) { v ->
                ocrTuningPrefs.update { it.copy(dedupeGridSize = v.roundToInt()) }
            }
            OcrSlider("Fade Color Tolerance", "${cfg.colorTolerance}", cfg.colorTolerance.toFloat(), 0f..48f) { v ->
                ocrTuningPrefs.update { it.copy(colorTolerance = (v.roundToInt() / 4) * 4) }
            }
            OcrSlider("Min OCR Interval", "${cfg.minIntervalMs} ms", cfg.minIntervalMs.toFloat(), 0f..500f) { v ->
                ocrTuningPrefs.update { it.copy(minIntervalMs = ((v.roundToInt() / 50) * 50).toLong()) }
            }

            HorizontalDivider()
            Text("Text Filtering & Cleanup", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            OcrSlider("Min Line Confidence", "${(cfg.minConfidence * 100).roundToInt()}%", cfg.minConfidence, 0f..0.95f) { v ->
                ocrTuningPrefs.update { it.copy(minConfidence = (v * 20f).roundToInt() / 20f) }
            }
            OcrSlider("Min Line Length", "${cfg.minLineChars} chars", cfg.minLineChars.toFloat(), 1f..6f) { v ->
                ocrTuningPrefs.update { it.copy(minLineChars = v.roundToInt()) }
            }
            OcrSlider("Min Letter/Digit Ratio", "${(cfg.minAlphaNumRatio * 100).roundToInt()}%", cfg.minAlphaNumRatio, 0f..0.8f) { v ->
                ocrTuningPrefs.update { it.copy(minAlphaNumRatio = (v * 10f).roundToInt() / 10f) }
            }
            OcrSlider("Max Lines per Cue", "${cfg.maxLines} lines", cfg.maxLines.toFloat(), 1f..6f) { v ->
                ocrTuningPrefs.update { it.copy(maxLines = v.roundToInt()) }
            }
            OcrSwitchRow(
                title = "Strip Border Noise (| ¦ ~)",
                subtitle = "Removes common OCR edge artifacts from subtitle frames",
                checked = cfg.stripNoiseSymbols,
                onChange = { on -> ocrTuningPrefs.update { it.copy(stripNoiseSymbols = on) } },
            )
            OcrSwitchRow(
                title = "Merge Multi-Line Cues",
                subtitle = "Joins lines into one line for smoother RTL & translation",
                checked = cfg.mergeLines,
                onChange = { on -> ocrTuningPrefs.update { it.copy(mergeLines = on) } },
            )

            OutlinedButton(
                onClick = {
                    ocrTuningPrefs.resetToAuto()
                    Toast.makeText(context, "OCR settings reset to Auto defaults", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Reset OCR to Auto Defaults") }
        }
    }
}

@Composable
private fun OcrSlider(
    title: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            Text(valueLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun OcrSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
