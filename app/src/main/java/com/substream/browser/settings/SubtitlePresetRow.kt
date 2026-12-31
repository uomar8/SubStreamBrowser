package com.substream.browser.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.dp
import com.substream.browser.data.SettingsRepository
import com.substream.browser.data.SubtitlePreset
import com.substream.browser.data.SubtitlePresets
import kotlinx.coroutines.launch

/** AI-NOTE (ROADMAP B6): one-tap subtitle looks above the sliders. The live preview in SubtitleStyleControls updates instantly. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SubtitlePresetRow(settingsRepository: SettingsRepository) {
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Quick Presets", style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SubtitlePresets.ALL.forEach { p ->
                AssistChip(onClick = { scope.launch { applyPreset(settingsRepository, p) } }, label = { Text(p.name) })
            }
        }
    }
}

private suspend fun applyPreset(r: SettingsRepository, p: SubtitlePreset) {
    r.setSubtitleFontSize(p.translatedSizeSp)
    r.setOriginalFontSize(p.originalSizeSp)
    r.setTranslatedColor(p.translatedColorArgb)
    r.setOriginalColor(p.originalColorArgb)
    r.setSubtitleBgColor(p.bgColorArgb)
    r.setSubtitleBgOpacity(p.bgOpacity)
    r.setSubtitleBgPaddingDp(p.paddingDp)
    r.setSubtitleCornerRadiusDp(p.cornerRadiusDp)
    r.setSubtitleBottomMarginDp(p.bottomMarginDp)
    r.setSubtitleBoldTranslated(p.boldTranslated)
    r.setSubtitleTextShadow(p.textShadow)
}
