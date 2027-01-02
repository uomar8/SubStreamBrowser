package com.substream.browser.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import com.substream.browser.data.AppSettings
import com.substream.browser.data.TorrentSessionState
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.SubtitleDisplayMode
import com.substream.browser.model.SubtitleTrack
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Video surface, gesture detector, night filter, torrent/buffering overlay,
 * resume pill, seek feedback pill, dual-subtitle overlay, and live debug HUD.
 *
 * AI-NOTE: Must use SURFACE_TYPE_TEXTURE_VIEW so Compose overlays stay above video.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun PlayerVideoSurfaceBox(
    context: Context,
    exoPlayer: ExoPlayer,
    playerEngine: PlayerEngine,
    playerSnap: PlayerSnapshot,
    settings: AppSettings,
    torrentState: TorrentSessionState?,
    expandedVideo: Boolean,
    isFullscreen: Boolean,
    isInPipMode: Boolean,
    isScreenLocked: Boolean,
    showOverlayHud: Boolean,
    onToggleHud: () -> Unit,
    playbackSpeed: Float,
    durationMs: Long,
    currentPosMs: Long,
    bufferedAheadMs: Long,
    isBuffering: Boolean,
    videoZoom: Float,
    onVideoZoomChange: (Float) -> Unit,
    videoScaleMode: VideoScaleMode,
    nightModeEnabled: Boolean,
    resumedFromMs: Long?,
    onClearResumedFrom: () -> Unit,
    onStartFresh: () -> Unit,
    seekFeedback: String?,
    onSeekFeedback: (String?) -> Unit,
    showSubtitles: Boolean,
    displayMode: SubtitleDisplayMode,
    originalSubText: String?,
    translatedSubText: String?,
    isTranslatedRtl: Boolean,
    pipelineStatus: PipelineStatus,
    selectedSubtitle: SubtitleTrack?,
    cues: List<SubtitleCue>,
    activeCue: SubtitleCue?,
    subOffsetMs: Long,
    debugLogs: List<String>,
    onDismissDebugHud: () -> Unit,
    overlayContent: @Composable BoxScope.() -> Unit,
) {
    val config = LocalConfiguration.current
    val density = LocalDensity.current
    val isLargeScreen = config.screenWidthDp >= 600
    val gesturesActive = (isFullscreen || isLargeScreen) && !isScreenLocked && !isInPipMode
    val maxInlineVideoHeight = (config.screenHeightDp * 0.55f).coerceAtLeast(180f).dp
    val minPxPerSec = with(density) { 4.dp.toPx() }
    val minVertRangePx = with(density) { 220.dp.toPx() }
    val maxVertRangePx = with(density) { 360.dp.toPx() }

    val latestVideoZoom by rememberUpdatedState(videoZoom)
    val latestDurationMs by rememberUpdatedState(durationMs)
    val latestOnVideoZoomChange by rememberUpdatedState(onVideoZoomChange)
    val latestOnSeekFeedback by rememberUpdatedState(onSeekFeedback)
    val latestPlaybackSpeed by rememberUpdatedState(playbackSpeed)

    val outerWrapperMod = if (expandedVideo) Modifier.fillMaxSize() else Modifier.fillMaxWidth()
    BoxWithConstraints(modifier = outerWrapperMod) {
        val exactInlineHeight = (maxWidth * (9f / 16f)).coerceAtMost(maxInlineVideoHeight)
        val videoBoxModifier = if (expandedVideo) {
            Modifier.fillMaxSize().clipToBounds().background(Color.Black)
        } else {
            Modifier.fillMaxWidth().height(exactInlineHeight).clipToBounds().background(Color.Black)
        }

        Box(
            modifier = videoBoxModifier
                .pointerInput(exoPlayer, isScreenLocked, isFullscreen, isLargeScreen) {
                var holding2x = false
                var prevSpeed = 1.0f
                detectTapGestures(
                    onTap = { pos ->
                        if (!isScreenLocked) {
                            if (showOverlayHud && size.width > 0 && size.height > 0) {
                                val xPct = (pos.x * 100f / size.width).toInt().coerceIn(0, 100)
                                val yPct = (pos.y * 100f / size.height).toInt().coerceIn(0, 100)
                                com.substream.browser.model.AiTrace.recordEvent("UI", "SURFACE_TAP", kv = "hudVis=1 xPct=$xPct yPct=$yPct")
                            }
                            onToggleHud()
                        }
                    },
                    onDoubleTap = { offset ->
                        if (isScreenLocked) return@detectTapGestures
                        val isLeftHalf = offset.x < size.width / 2f
                        val delta = if (isLeftHalf) -10_000L else 10_000L
                        val target = (exoPlayer.currentPosition + delta).coerceAtLeast(0L)
                        exoPlayer.seekTo(target)
                        latestOnSeekFeedback(if (isLeftHalf) "⏪ -10s" else "+10s ⏩")
                    },
                    onLongPress = {
                        if ((isFullscreen || isLargeScreen) && !isScreenLocked) {
                            prevSpeed = latestPlaybackSpeed
                            holding2x = true
                            playerEngine.setPlaybackSpeed(2.0f)
                            latestOnSeekFeedback("2.0x ⏩ (Hold)")
                        }
                    },
                    onPress = {
                        tryAwaitRelease()
                        if (holding2x) {
                            holding2x = false
                            playerEngine.setPlaybackSpeed(prevSpeed)
                            latestOnSeekFeedback("${prevSpeed}x")
                        }
                    },
                )
            }
            .pointerInput(gesturesActive, exoPlayer, minPxPerSec, minVertRangePx, maxVertRangePx) {
                if (!gesturesActive) return@pointerInput
                awaitEachGesture {
                    val firstDown = awaitFirstDown(requireUnconsumed = false)
                    val touchSlop = viewConfiguration.touchSlop
                    var mode = 0 // 0=undecided, 1=horizontal scrub, 2=vertical bright/vol, 3=pinch zoom
                    var accumX = 0f
                    var accumY = 0f
                    var scrubStartPosMs = 0L
                    var scrubDeltaMs = 0L
                    val dragStartX = firstDown.position.x
                    var floatBrightness = 0.5f
                    var floatVolume = 0f
                    var maxVol = 15
                    var currentZoom = latestVideoZoom
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

                    fun applyHorizontal(dx: Float) {
                        val pxPerSec = (size.width / 90f).coerceAtLeast(minPxPerSec)
                        scrubDeltaMs += ((dx / pxPerSec) * 1000f).toLong()
                        val target = (scrubStartPosMs + scrubDeltaMs).coerceIn(0L, latestDurationMs.coerceAtLeast(scrubStartPosMs + 60_000L))
                        val deltaSec = (target - scrubStartPosMs) / 1000L
                        val sign = if (deltaSec >= 0) "+" else ""
                        latestOnSeekFeedback("${formatMmSs(target)} (${sign}${deltaSec}s)")
                    }

                    fun applyVertical(dy: Float) {
                        val isLeftHalf = dragStartX < size.width / 2f
                        val fullRangePx = (size.height * 0.55f).coerceIn(minVertRangePx, maxVertRangePx)
                        val deltaFraction = -dy / fullRangePx
                        if (isLeftHalf) {
                            val act = context.findActivity() ?: return
                            floatBrightness = (floatBrightness + deltaFraction).coerceIn(0.05f, 1.0f)
                            val lp = act.window.attributes
                            lp.screenBrightness = floatBrightness
                            act.window.attributes = lp
                            latestOnSeekFeedback("☀ ${(floatBrightness * 100).toInt()}%")
                        } else {
                            floatVolume = (floatVolume + deltaFraction * maxVol).coerceIn(0f, maxVol.toFloat())
                            val targetVol = kotlin.math.round(floatVolume).toInt().coerceIn(0, maxVol)
                            if (am.getStreamVolume(AudioManager.STREAM_MUSIC) != targetVol) {
                                am.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
                            }
                            latestOnSeekFeedback("🔊 ${(targetVol * 100 / maxVol)}%")
                        }
                    }

                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break

                        if (pressed.size >= 2) {
                            if (mode != 3) {
                                mode = 3
                                currentZoom = latestVideoZoom
                            }
                            val zoomChange = event.calculateZoom()
                            if (kotlin.math.abs(zoomChange - 1f) > 0.005f) {
                                currentZoom = (currentZoom * zoomChange).coerceIn(1f, 3f)
                                latestOnVideoZoomChange(currentZoom)
                                latestOnSeekFeedback("Zoom ${String.format(Locale.US, "%.1fx", currentZoom)}")
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                            continue
                        }

                        if (mode == 3) {
                            // One finger lifted after pinch: ignore trailing movement until all fingers lift.
                            continue
                        }

                        val change = pressed[0]
                        val delta = change.positionChange()
                        if (mode == 0) {
                            accumX += delta.x
                            accumY += delta.y
                            if (kotlin.math.abs(accumX) > touchSlop || kotlin.math.abs(accumY) > touchSlop) {
                                if (kotlin.math.abs(accumX) >= kotlin.math.abs(accumY)) {
                                    mode = 1
                                    scrubStartPosMs = exoPlayer.currentPosition
                                    scrubDeltaMs = 0L
                                    change.consume()
                                    applyHorizontal(accumX)
                                } else {
                                    mode = 2
                                    val act = context.findActivity()
                                    val curBright = act?.window?.attributes?.screenBrightness ?: -1f
                                    floatBrightness = if (curBright < 0f) 0.5f else curBright
                                    maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                    floatVolume = am.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
                                    change.consume()
                                    applyVertical(accumY)
                                }
                            }
                        } else if (mode == 1) {
                            if (change.positionChanged()) {
                                change.consume()
                                applyHorizontal(delta.x)
                            }
                        } else if (mode == 2) {
                            if (change.positionChanged()) {
                                change.consume()
                                applyVertical(delta.y)
                            }
                        }
                    }

                    if (mode == 1 && kotlin.math.abs(scrubDeltaMs) >= 1000L) {
                        val target = (scrubStartPosMs + scrubDeltaMs).coerceIn(0L, latestDurationMs.coerceAtLeast(scrubStartPosMs + 60_000L))
                        exoPlayer.seekTo(target)
                    }
                }
            },
    ) {
        val ratio = videoScaleMode.forcedRatio
        val vSize = exoPlayer.videoSize
        val naturalRatio = if (vSize.width > 0 && vSize.height > 0) {
            ((vSize.width * vSize.pixelWidthHeightRatio) / vSize.height.toFloat()).coerceIn(0.4f, 4f)
        } else {
            16f / 9f
        }
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val boxRatio = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else 16f / 9f
            val targetRatio = ratio ?: naturalRatio
            val frameMod = if (videoScaleMode == VideoScaleMode.FIT && ratio == null) {
                Modifier
                    .align(Alignment.Center)
                    .aspectRatio(targetRatio, matchHeightConstraintsFirst = boxRatio > targetRatio)
            } else if (ratio != null) {
                Modifier
                    .align(Alignment.Center)
                    .aspectRatio(ratio, matchHeightConstraintsFirst = boxRatio > ratio)
            } else {
                Modifier
                    .align(Alignment.Center)
                    .fillMaxSize()
            }
            ContentFrame(
                player = exoPlayer,
                modifier = frameMod.graphicsLayer {
                    scaleX = videoZoom
                    scaleY = videoZoom
                    clip = true
                },
                surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
                contentScale = videoScaleMode.scale,
            )
        }

        if (nightModeEnabled) {
            Box(modifier = Modifier.fillMaxSize().background(Color(0x521F0F00)))
        }

        if (torrentState != null && (!torrentState.isReadyToPlay || playerSnap.loadedVideoId == null || isBuffering) && !isInPipMode) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .align(Alignment.Center)
                    .widthIn(max = 460.dp)
                    .fillMaxWidth(0.86f)
                    .background(Color(0xCC0B0F17), RoundedCornerShape(14.dp))
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Text(
                    text = torrentState.title,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = torrentState.statusText,
                    color = Color(0xFF38BDF8),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (torrentState.bufferProgress > 0f && !torrentState.isReadyToPlay) {
                    LinearProgressIndicator(progress = { torrentState.bufferProgress }, modifier = Modifier.fillMaxWidth(), color = Color(0xFF38BDF8))
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Color(0xFF38BDF8))
                }
            }
        } else if (isBuffering && !isInPipMode) {
            CircularProgressIndicator(color = Color(0xFF38BDF8), strokeWidth = 3.dp, modifier = Modifier.align(Alignment.Center))
        }

        LaunchedEffect(resumedFromMs) {
            if (resumedFromMs != null) { delay(8000); onClearResumedFrom() }
        }
        val hudInsetMod = if (isFullscreen) Modifier.safeDrawingPadding() else Modifier
        val hudScale = config.fontScale.coerceIn(1f, 1.8f)
        if (resumedFromMs != null && !isInPipMode) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .then(hudInsetMod)
                    .padding(top = if (isFullscreen && showOverlayHud) (92f * hudScale).dp else if (showOverlayHud) (58f * hudScale).dp else 10.dp)
                    .background(Color(0xCC0B0F17), RoundedCornerShape(18.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text("Resumed ${formatMmSs(resumedFromMs)}", color = Color.White, style = MaterialTheme.typography.labelSmall)
                Text(
                    text = "Start Fresh",
                    color = Color(0xFF38BDF8),
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.clickable(onClick = onStartFresh),
                )
            }
        }

        if (seekFeedback != null && !isInPipMode) {
            Text(
                text = seekFeedback,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Color(0xB3000000), RoundedCornerShape(20.dp))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        if (showSubtitles && displayMode != SubtitleDisplayMode.OFF) {
            DualSubtitleOverlay(
                originalText = originalSubText,
                translatedText = translatedSubText,
                displayMode = displayMode,
                isTranslatedRtl = isTranslatedRtl,
                settings = settings,
                isCompactPip = isInPipMode,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (showOverlayHud && !isScreenLocked && isFullscreen && !isInPipMode) (104f * hudScale).dp else 0.dp),
            )
        }

        if (settings.showVideoDebugStats && !isInPipMode) {
            VideoDebugHud(
                stats = playerSnap.debugStats,
                bufferedAheadMs = bufferedAheadMs,
                pipelineStatus = pipelineStatus,
                engineMode = settings.translationEngineMode,
                selectedSubtitle = selectedSubtitle,
                cues = cues,
                activeCue = activeCue,
                subOffsetMs = subOffsetMs,
                currentPosMs = currentPosMs,
                debugLogs = debugLogs,
                onDismiss = onDismissDebugHud,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .then(hudInsetMod)
                    .padding(
                        start = 8.dp,
                        top = when {
                            isFullscreen && showOverlayHud -> (92f * hudScale).dp
                            showOverlayHud -> (58f * hudScale).dp
                            else -> 8.dp
                        },
                    ),
            )
        }

        Box(modifier = Modifier.fillMaxSize().zIndex(2f)) {
            overlayContent()
        }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
