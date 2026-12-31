package com.substream.browser.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.substream.browser.ui.components.StatusBadge
import java.util.Locale

/**
 * AI-NOTE: Compact multi-layer buffer bar for Video + Whisper + Translation pipeline.
 * Shows exact seconds buffered per stage, bottleneck indicator, a 1-tap "Play anyway" override
 * during pre-buffering, and a speed hint if Whisper RTF > 0.95x.
 */
@Composable
fun PipelineStatusBar(
    status: PipelineStatus,
    videoAheadMs: Long,
    onPlayAnyway: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(visible = status.active, modifier = modifier) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusBadge(
                            label = "Vid +${(videoAheadMs / 1000L).coerceAtLeast(0L)}s",
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val rtfStr = if (status.whisperRtf > 0f) {
                            String.format(Locale.US, " (%.1fx)", status.whisperRtf)
                        } else ""
                        StatusBadge(
                            label = "ASR +${(status.whisperAheadMs / 1000L).coerceAtLeast(0L)}s$rtfStr",
                            containerColor = Color(0xFF1D4ED8).copy(alpha = 0.25f),
                            contentColor = Color(0xFF93C5FD),
                        )
                        StatusBadge(
                            label = "Trans +${(status.translatedAheadMs / 1000L).coerceAtLeast(0L)}s",
                            containerColor = Color(0xFFB45309).copy(alpha = 0.25f),
                            contentColor = Color(0xFFFDE047),
                        )
                    }
                    if (status.waitingForBuffer) {
                        TextButton(onClick = onPlayAnyway) {
                            Text("Play anyway", style = MaterialTheme.typography.labelMedium)
                        }
                    } else if (status.bottleneck != "Ready") {
                        Text(
                            text = "Slow: ${status.bottleneck}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                if (status.suggestFasterWhisperModel) {
                    Text(
                        text = "Tip: Whisper is slower than real-time on CPU — switch to Whisper Tiny (75 MB) in Settings for faster buffering.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
