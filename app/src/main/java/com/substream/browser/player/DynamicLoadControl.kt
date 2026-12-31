package com.substream.browser.player

import androidx.annotation.OptIn
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator

/**
 * Wraps [DefaultLoadControl] without Kotlin `by` delegation (which skips Java `default` methods
 * on [LoadControl], causing `getBackBufferDurationUs not implemented` at ExoPlayer init).
 */
@OptIn(UnstableApi::class)
internal class DynamicLoadControl(
    private val base: DefaultLoadControl,
    private val backBufferSec: () -> Int = { 30 },
    private val resumeThresholdSec: () -> Int = { 5 },
    private val maxBufferSec: () -> Int,
) : LoadControl {
    override fun onPrepared(playerId: PlayerId) = base.onPrepared(playerId)
    override fun onTracksSelected(parameters: LoadControl.Parameters, trackGroups: TrackGroupArray, trackSelections: Array<out ExoTrackSelection?>) =
        base.onTracksSelected(parameters, trackGroups, trackSelections)
    override fun onStopped(playerId: PlayerId) = base.onStopped(playerId)
    override fun onReleased(playerId: PlayerId) = base.onReleased(playerId)
    override fun getAllocator(playerId: PlayerId): Allocator = base.getAllocator(playerId)
    override fun getBackBufferDurationUs(playerId: PlayerId): Long = backBufferSec().coerceIn(5, 180) * 1_000_000L
    override fun retainBackBufferFromKeyframe(playerId: PlayerId): Boolean = base.retainBackBufferFromKeyframe(playerId)
    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean =
        parameters.bufferedDurationUs <= maxBufferSec() * 1_000_000L && base.shouldContinueLoading(parameters)
    override fun shouldContinuePreloading(playerId: PlayerId, timeline: Timeline, mediaPeriodId: MediaSource.MediaPeriodId, bufferedDurationUs: Long): Boolean =
        base.shouldContinuePreloading(playerId, timeline, mediaPeriodId, bufferedDurationUs)
    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        val thresholdUs = resumeThresholdSec().coerceIn(1, 30) * 1_000_000L
        return parameters.bufferedDurationUs >= thresholdUs || base.shouldStartPlayback(parameters)
    }
}
