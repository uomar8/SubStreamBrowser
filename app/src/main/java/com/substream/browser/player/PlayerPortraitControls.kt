package com.substream.browser.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

@Composable
internal fun PlayerPortraitControls(
    exoPlayer: ExoPlayer,
    playerEngine: PlayerEngine,
    loadedVideoId: String?,
    isPlaying: Boolean,
    currentPosMs: Long,
    bufferedPosMs: Long,
    bufferedAheadMs: Long,
    durationMs: Long,
    playbackSpeed: Float,
    sleepTimerRemainingSec: Int,
    onSeekFeedback: (String) -> Unit,
    onEnterFullscreen: () -> Unit,
    onTogglePlayPause: (() -> Unit)? = null,
    uiSnapshotProvider: (() -> com.substream.browser.model.AiTrace.UiControlSnapshot)? = null,
) {
    var portraitScrubPosMs by remember { mutableStateOf<Long?>(null) }
    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
        if (durationMs > 0L) {
            BufferedTimelineSlider(
                currentPosMs = currentPosMs,
                bufferedPosMs = bufferedPosMs,
                durationMs = durationMs,
                onScrubChange = { portraitScrubPosMs = it },
                onSeek = { target ->
                    portraitScrubPosMs = null
                    exoPlayer.seekTo(target)
                    playerEngine.pollProgress()
                },
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(
                    text = "${formatMmSs(portraitScrubPosMs ?: currentPosMs)} / ${formatMmSs(durationMs)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (portraitScrubPosMs != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = if (portraitScrubPosMs != null) FontWeight.Bold else FontWeight.Normal,
                )
                if (loadedVideoId != null) {
                    val aheadSec = (bufferedAheadMs / 1000L).coerceAtLeast(0L)
                    val bufText = if (aheadSec >= 60L) "+${aheadSec / 60}m ${aheadSec % 60}s buffered" else "+${aheadSec}s buffered"
                    Text(
                        text = if (sleepTimerRemainingSec > 0) "$bufText · Sleep ${sleepTimerRemainingSec / 60}m" else bufText,
                        fontSize = 11.sp,
                        color = if (aheadSec >= 15L) Color(0xFF4ADE80) else Color(0xFFFACC15),
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { exoPlayer.seekTo((exoPlayer.currentPosition - 10_000).coerceAtLeast(0)) }) {
                    Icon(Icons.Default.Replay10, contentDescription = "Back 10s")
                }
                FilledTonalIconButton(
                    onClick = {
                        val run = { onTogglePlayPause?.invoke() ?: playerEngine.togglePlayPause() }
                        val snap = uiSnapshotProvider
                        if (snap != null) com.substream.browser.model.AiTrace.traceUiClick("portrait_play", snap, run) else run()
                    },
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.primary,
                    ),
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = "Play/Pause",
                    )
                }
                IconButton(onClick = { exoPlayer.seekTo(exoPlayer.currentPosition + 10_000) }) {
                    Icon(Icons.Default.Forward10, contentDescription = "Forward 10s")
                }
                TextButton(onClick = {
                    exoPlayer.seekTo(exoPlayer.currentPosition + 85_000)
                    onSeekFeedback("+85s Intro ⏩")
                }) {
                    Text("+85s", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.clickable {
                        val speeds = listOf(1.0f, 1.25f, 1.5f, 2.0f)
                        val next = speeds.firstOrNull { it > playbackSpeed + 0.05f } ?: speeds.first()
                        playerEngine.setPlaybackSpeed(next)
                    },
                ) {
                    Text(
                        text = "${playbackSpeed}x",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
                IconButton(onClick = onEnterFullscreen) {
                    Icon(
                        imageVector = Icons.Default.Fullscreen,
                        contentDescription = "Fullscreen",
                    )
                }
            }
        }
    }
}
