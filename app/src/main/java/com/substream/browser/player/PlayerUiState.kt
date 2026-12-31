package com.substream.browser.player

import androidx.compose.runtime.Immutable

/** High-frequency (~250ms) playback progress snapshot isolated from chrome and cue state. */
@Immutable
data class PlayerProgressState(
    val currentPosMs: Long,
    val bufferedPosMs: Long,
    val bufferedAheadMs: Long,
    val durationMs: Long,
) {
    companion object {
        fun from(snap: PlayerSnapshot): PlayerProgressState = PlayerProgressState(
            currentPosMs = snap.currentPosMs,
            bufferedPosMs = snap.bufferedPosMs,
            bufferedAheadMs = snap.bufferedAheadMs,
            durationMs = snap.durationMs,
        )
    }
}

/** Low-frequency UI chrome snapshot for player surface and HUD controls. */
@Immutable
data class PlayerChromeState(
    val isPlaying: Boolean,
    val isBuffering: Boolean,
    val isFullscreen: Boolean,
    val isInPipMode: Boolean,
    val isScreenLocked: Boolean,
    val showOverlayHud: Boolean,
)
