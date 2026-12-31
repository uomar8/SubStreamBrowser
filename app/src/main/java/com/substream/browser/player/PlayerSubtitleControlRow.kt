package com.substream.browser.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.substream.browser.model.SubtitleDisplayMode
import java.util.Locale

/**
 * Compact Subtitle Display Mode, Style, Quick Sync Nudge (-0.5s / +0.5s), and Translating-Stop row
 * extracted from PlayerScreen for simplicity and smaller composable scopes.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerSubtitleControlRow(
    displayMode: SubtitleDisplayMode,
    onSelectDisplayMode: (SubtitleDisplayMode) -> Unit,
    onOpenStyleSheet: () -> Unit,
    subOffsetMs: Long,
    onChangeSubOffset: (Long) -> Unit,
    isTranslating: Boolean,
    translateProgress: Float,
    onCancelTranslation: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            SubtitleDisplayMode.entries.forEach { mode ->
                FilterChip(
                    selected = displayMode == mode,
                    onClick = { onSelectDisplayMode(mode) },
                    label = { Text(mode.label, maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelMedium) },
                )
            }
            IconButton(onClick = onOpenStyleSheet) {
                Icon(Icons.Default.TextFields, contentDescription = "Subtitle Style")
            }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "Sync:",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
            FilterChip(
                selected = false,
                onClick = { onChangeSubOffset((subOffsetMs - 500L).coerceAtLeast(-60_000L)) },
                label = { Text("-0.5s", maxLines = 1, softWrap = false) },
            )
            FilterChip(
                selected = subOffsetMs != 0L,
                onClick = { onChangeSubOffset(0L) },
                label = {
                    val sign = if (subOffsetMs > 0) "+" else ""
                    Text("${sign}${String.format(Locale.US, "%.1f", subOffsetMs / 1000.0)}s", maxLines = 1, softWrap = false)
                },
            )
            FilterChip(
                selected = false,
                onClick = { onChangeSubOffset((subOffsetMs + 500L).coerceAtMost(60_000L)) },
                label = { Text("+0.5s", maxLines = 1, softWrap = false) },
            )
            if (isTranslating) {
                FilterChip(
                    selected = true,
                    onClick = onCancelTranslation,
                    leadingIcon = { Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text("Translating ${(translateProgress * 100).toInt()}% · Stop", maxLines = 1, softWrap = false) },
                )
            }
        }
    }
}
