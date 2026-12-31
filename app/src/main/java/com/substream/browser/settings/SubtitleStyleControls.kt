package com.substream.browser.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.substream.browser.data.AppSettings
import com.substream.browser.data.SettingsRepository
import com.substream.browser.player.DualSubtitleOverlay
import kotlinx.coroutines.launch

private val TRANSLATED_COLOR_SWATCHES = listOf(
    0xFFFDE047L, // Yellow
    0xFFFFFFFFL, // White
    0xFF38BDF8L, // Cyan
    0xFF4ADE80L, // Green
    0xFFFB923CL, // Orange
    0xFFF472B6L, // Pink
)

private val ORIGINAL_COLOR_SWATCHES = listOf(
    0xFFF3F4F6L, // Soft White
    0xFFFFFFFFL, // Pure White
    0xFFCBD5E1L, // Cool Gray
    0xFFFDE047L, // Yellow
)

private val BG_COLOR_SWATCHES = listOf(
    0xFF000000L, // Pure Black
    0xFF111827L, // Dark Slate
    0xFF1E293BL, // Navy Slate
    0xFF1E1B4BL, // Deep Indigo
)

/**
 * Reusable Subtitle Appearance Editor used both in SettingsScreen and in PlayerScreen's
 * live "Aa" bottom sheet.
 */
@Composable
fun SubtitleStyleControls(
    settings: AppSettings,
    settingsRepository: SettingsRepository,
    isRtlPreview: Boolean,
    showPreview: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (showPreview) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF1F2937), RoundedCornerShape(10.dp))
                    .padding(top = 12.dp, bottom = 6.dp),
                contentAlignment = Alignment.BottomCenter,
            ) {
                DualSubtitleOverlay(
                    originalText = "Hello, Mr. Snail!",
                    translatedText = if (isRtlPreview) "مرحباً يا سيد حلزون!" else "Translated subtitle preview",
                    displayMode = settings.defaultDisplayMode,
                    isTranslatedRtl = isRtlPreview,
                    settings = settings,
                )
            }
        }

        SubtitlePresetRow(settingsRepository)

        // Translated & Original Font Sizes
        Column {
            Text("Translated Size: ${settings.subtitleFontSizeSp.toInt()}sp", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = settings.subtitleFontSizeSp,
                onValueChange = { scope.launch { settingsRepository.setSubtitleFontSize(it) } },
                valueRange = 12f..32f,
            )
        }

        Column {
            Text("Original Size: ${settings.originalFontSizeSp.toInt()}sp", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = settings.originalFontSizeSp,
                onValueChange = { scope.launch { settingsRepository.setOriginalFontSize(it) } },
                valueRange = 10f..26f,
            )
        }

        // Background Opacity, Box Padding (Size), Corner Radius, Vertical Position
        Column {
            Text("Background Opacity: ${(settings.subtitleBgOpacity * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = settings.subtitleBgOpacity,
                onValueChange = { scope.launch { settingsRepository.setSubtitleBgOpacity(it) } },
                valueRange = 0f..1.0f,
            )
        }

        Column {
            Text("Background Box Padding: ${settings.subtitleBgPaddingDp}dp", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = settings.subtitleBgPaddingDp.toFloat(),
                onValueChange = { scope.launch { settingsRepository.setSubtitleBgPaddingDp(it.toInt()) } },
                valueRange = 2f..24f,
            )
        }

        Column {
            Text("Background Corner Radius: ${settings.subtitleCornerRadiusDp}dp", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = settings.subtitleCornerRadiusDp.toFloat(),
                onValueChange = { scope.launch { settingsRepository.setSubtitleCornerRadiusDp(it.toInt()) } },
                valueRange = 0f..20f,
            )
        }

        Column {
            Text("Bottom Position Margin: ${settings.subtitleBottomMarginDp}dp", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = settings.subtitleBottomMarginDp.toFloat(),
                onValueChange = { scope.launch { settingsRepository.setSubtitleBottomMarginDp(it.toInt()) } },
                valueRange = 0f..80f,
            )
        }

        // Color Swatches
        ColorSwatchRow(
            label = "Translated Color",
            swatches = TRANSLATED_COLOR_SWATCHES,
            selected = settings.translatedColorArgb,
            onSelect = { scope.launch { settingsRepository.setTranslatedColor(it) } },
        )
        ColorSwatchRow(
            label = "Original Color",
            swatches = ORIGINAL_COLOR_SWATCHES,
            selected = settings.originalColorArgb,
            onSelect = { scope.launch { settingsRepository.setOriginalColor(it) } },
        )
        ColorSwatchRow(
            label = "Background Color",
            swatches = BG_COLOR_SWATCHES,
            selected = settings.subtitleBgColorArgb,
            onSelect = { scope.launch { settingsRepository.setSubtitleBgColor(it) } },
        )

        // Style Toggles
        ToggleRow(
            title = "Bold Translated Text",
            checked = settings.subtitleBoldTranslated,
            onCheckedChange = { scope.launch { settingsRepository.setSubtitleBoldTranslated(it) } },
        )
        ToggleRow(
            title = "Text Shadow / Outline",
            checked = settings.subtitleTextShadow,
            onCheckedChange = { scope.launch { settingsRepository.setSubtitleTextShadow(it) } },
        )
        ToggleRow(
            title = "Translated Line on Top",
            checked = settings.subtitleTranslatedOnTop,
            onCheckedChange = { scope.launch { settingsRepository.setSubtitleTranslatedOnTop(it) } },
        )

        OutlinedButton(
            onClick = { scope.launch { settingsRepository.resetSubtitleStyleDefaults() } },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Reset Subtitle Style to Defaults")
        }
    }
}

@Composable
private fun ColorSwatchRow(
    label: String,
    swatches: List<Long>,
    selected: Long,
    onSelect: (Long) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            swatches.forEach { argb ->
                val isSel = argb == selected
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color(argb.toInt()))
                        .border(
                            width = if (isSel) 3.dp else 1.dp,
                            color = if (isSel) MaterialTheme.colorScheme.primary else Color(0xFF64748B),
                            shape = CircleShape,
                        )
                        .clickable { onSelect(argb) },
                )
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
