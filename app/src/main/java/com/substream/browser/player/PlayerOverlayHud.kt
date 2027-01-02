package com.substream.browser.player

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun BoxScope.PlayerOverlayHud(
    context: Context,
    exoPlayer: ExoPlayer,
    playerEngine: PlayerEngine,
    loadedVideoId: String?,
    pageTitle: String,
    isFullscreen: Boolean,
    isInPipMode: Boolean,
    isScreenLocked: Boolean,
    onScreenLockedChange: (Boolean) -> Unit,
    showOverlayHud: Boolean,
    onShowOverlayHudChange: (Boolean) -> Unit,
    quickBarExpanded: Boolean,
    onToggleQuickBar: () -> Unit,
    abStartMs: Long?,
    abEndMs: Long?,
    onSetAbLoop: (Long?, Long?) -> Unit,
    isSwDecoder: Boolean,
    onToggleDecoder: () -> Unit,
    nightModeEnabled: Boolean,
    onToggleNightMode: () -> Unit,
    isAudioMuted: Boolean,
    onToggleMute: () -> Unit,
    fastSeekEnabled: Boolean,
    onToggleFastSeek: () -> Unit,
    videoScaleMode: VideoScaleMode,
    onCycleScaleMode: () -> Unit,
    showSpeedMenu: Boolean,
    onShowSpeedMenuChange: (Boolean) -> Unit,
    onShowQualitySheet: () -> Unit,
    onShowToolsSheet: () -> Unit,
    onEnterPip: () -> Unit,
    onToggleFullscreen: (Boolean) -> Unit,
    isPlaying: Boolean,
    isBuffering: Boolean,
    currentPosMs: Long,
    bufferedPosMs: Long,
    bufferedAheadMs: Long,
    durationMs: Long,
    playbackSpeed: Float,
    onSeekFeedback: (String) -> Unit,
    onTogglePlayPause: (() -> Unit)? = null,
    uiSnapshotProvider: (() -> com.substream.browser.model.AiTrace.UiControlSnapshot)? = null,
) {
    if (isScreenLocked && isFullscreen && !isInPipMode) {
        IconButton(
            onClick = {
                onScreenLockedChange(false)
                onShowOverlayHudChange(true)
                Toast.makeText(context, "Screen unlocked", Toast.LENGTH_SHORT).show()
            },
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(12.dp)
                .background(Color(0x99000000), RoundedCornerShape(10.dp)),
        ) {
            Icon(Icons.Default.LockOpen, contentDescription = "Unlock Screen", tint = Color(0xFFFDE047))
        }
    }

    if (!showOverlayHud || isScreenLocked || isInPipMode) return

    val insetMod = if (isFullscreen) Modifier.safeDrawingPadding() else Modifier
    val rootView = LocalView.current
    Row(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .then(insetMod)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (isFullscreen && loadedVideoId != null) {
                val aheadSec = (bufferedAheadMs / 1000L).coerceAtLeast(0L)
                val safeToWatch = aheadSec >= 15L
                val bufLabel = if (aheadSec >= 60L) "Buffer +${aheadSec / 60}m ${aheadSec % 60}s" else "Buffer +${aheadSec}s"
                Text(
                    text = if (isBuffering) "Loading... ($bufLabel)" else bufLabel,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (safeToWatch) Color(0xFF4ADE80) else Color(0xFFFACC15),
                    modifier = Modifier
                        .background(Color(0x99000000), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            PlayerOverlayQuickBar(
                expanded = quickBarExpanded,
                onToggleExpand = onToggleQuickBar,
                isLocked = isScreenLocked,
                onToggleLock = {
                    onScreenLockedChange(true)
                    onShowOverlayHudChange(false)
                    Toast.makeText(context, "Screen locked", Toast.LENGTH_SHORT).show()
                },
                abStartMs = abStartMs,
                abEndMs = abEndMs,
                onTapAbRepeat = {
                    when {
                        abStartMs == null -> {
                            onSetAbLoop(currentPosMs, null)
                            Toast.makeText(context, "A-B loop start set", Toast.LENGTH_SHORT).show()
                        }
                        abEndMs == null -> {
                            if (currentPosMs > abStartMs + 500L) {
                                onSetAbLoop(abStartMs, currentPosMs)
                                Toast.makeText(context, "A-B loop active", Toast.LENGTH_SHORT).show()
                            } else {
                                onSetAbLoop(null, null)
                            }
                        }
                        else -> {
                            onSetAbLoop(null, null)
                            Toast.makeText(context, "A-B loop cleared", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                isSwDecoder = isSwDecoder,
                onToggleDecoder = onToggleDecoder,
                nightMode = nightModeEnabled,
                onToggleNightMode = onToggleNightMode,
                isMuted = isAudioMuted,
                onToggleMute = onToggleMute,
                fastSeek = fastSeekEnabled,
                onToggleFastSeek = {
                    onToggleFastSeek()
                    exoPlayer.setSeekParameters(if (!fastSeekEnabled) SeekParameters.CLOSEST_SYNC else SeekParameters.DEFAULT)
                },
                onScreenshot = {
                    val tv = PlayerFrameCapture.findTextureView(rootView)
                    PlayerFrameCapture.captureToPictures(context, tv, pageTitle)
                        .onSuccess { Toast.makeText(context, "Saved $it", Toast.LENGTH_SHORT).show() }
                        .onFailure { Toast.makeText(context, "Screenshot failed: ${it.message}", Toast.LENGTH_SHORT).show() }
                },
            )
        }

        val maxActionRowWidth = (LocalConfiguration.current.screenWidthDp - 72).coerceAtLeast(180).dp
        Row(
            modifier = Modifier
                .widthIn(max = maxActionRowWidth)
                .background(Color(0x88000000), RoundedCornerShape(10.dp))
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onCycleScaleMode) {
                Icon(Icons.Default.AspectRatio, contentDescription = "Aspect Ratio", tint = Color.White)
            }
            IconButton(onClick = onShowQualitySheet) {
                Icon(Icons.Default.HighQuality, contentDescription = "Quality & Audio", tint = Color.White)
            }
            Box {
                IconButton(onClick = { onShowSpeedMenuChange(true) }) {
                    Icon(Icons.Default.Speed, contentDescription = "Playback Speed", tint = Color.White)
                }
                DropdownMenu(expanded = showSpeedMenu, onDismissRequest = { onShowSpeedMenuChange(false) }) {
                    PLAYBACK_SPEEDS.forEach { spd ->
                        DropdownMenuItem(
                            text = { Text("${spd}x${if (spd == playbackSpeed) " ✓" else ""}") },
                            onClick = {
                                playerEngine.setPlaybackSpeed(spd)
                                onShowSpeedMenuChange(false)
                            },
                        )
                    }
                }
            }
            IconButton(onClick = onShowToolsSheet) {
                Icon(Icons.Default.Tune, contentDescription = "Player Tools", tint = Color.White)
            }
            if (isFullscreen) {
                IconButton(
                    onClick = {
                        onScreenLockedChange(true)
                        onShowOverlayHudChange(false)
                        Toast.makeText(context, "Screen locked", Toast.LENGTH_SHORT).show()
                    },
                ) {
                    Icon(Icons.Default.Lock, contentDescription = "Lock Screen", tint = Color.White)
                }
            }
            IconButton(onClick = onEnterPip) {
                Icon(Icons.Default.PictureInPictureAlt, contentDescription = "Picture-in-Picture", tint = Color.White)
            }
            IconButton(onClick = {
                val target = !isFullscreen
                com.substream.browser.model.AiTrace.recordEvent("UI", "NAV", kv = "from=${if (isFullscreen) "FULLSCREEN" else "PLAYER"} to=${if (target) "FULLSCREEN" else "PLAYER"}")
                onToggleFullscreen(target)
            }) {
                Icon(
                    imageVector = if (isFullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                    contentDescription = "Fullscreen",
                    tint = Color.White,
                )
            }
        }
    }

    var scrubbingPosMs by remember { mutableStateOf<Long?>(null) }
    if (isFullscreen) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color(0x99000000))
                .displayCutoutPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            if (durationMs > 0L) {
                BufferedTimelineSlider(
                    currentPosMs = currentPosMs,
                    bufferedPosMs = bufferedPosMs,
                    durationMs = durationMs,
                    onScrubChange = { scrubbingPosMs = it },
                    onSeek = { target ->
                        scrubbingPosMs = null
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
                Text(
                    text = "${formatMmSs(scrubbingPosMs ?: currentPosMs)} / ${formatMmSs(durationMs)}",
                    color = if (scrubbingPosMs != null) Color(0xFF38BDF8) else Color.White,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (scrubbingPosMs != null) FontWeight.Bold else FontWeight.Normal,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { exoPlayer.seekTo((exoPlayer.currentPosition - 10_000).coerceAtLeast(0)) }) {
                        Icon(Icons.Default.Replay10, contentDescription = "Back 10s", tint = Color.White)
                    }
                    IconButton(onClick = {
                        val run = { onTogglePlayPause?.invoke() ?: playerEngine.togglePlayPause() }
                        val snap = uiSnapshotProvider
                        if (snap != null) com.substream.browser.model.AiTrace.traceUiClick("hud_play", snap, run) else run()
                    }) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Play/Pause",
                            tint = Color.White,
                        )
                    }
                    IconButton(onClick = { exoPlayer.seekTo(exoPlayer.currentPosition + 10_000) }) {
                        Icon(Icons.Default.Forward10, contentDescription = "Forward 10s", tint = Color.White)
                    }
                    TextButton(onClick = {
                        exoPlayer.seekTo(exoPlayer.currentPosition + 85_000)
                        onSeekFeedback("+85s Intro ⏩")
                    }) {
                        Text("+85s", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold)
                    }
                }
                Text(
                    text = "${playbackSpeed}x",
                    color = Color(0xFFFDE047),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}
