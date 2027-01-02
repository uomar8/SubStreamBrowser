package com.substream.browser.player

import android.content.Context
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.substream.browser.data.AppSettings
import com.substream.browser.model.AiRunState
import com.substream.browser.model.AiTrace
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.VideoStream
import kotlinx.coroutines.flow.combine
import java.util.Locale

/** Binary search for the active subtitle cue at [effectiveSubPosMs]. */
internal fun findActiveCueBinary(cues: List<SubtitleCue>, effectiveSubPosMs: Long): SubtitleCue? {
    if (cues.isEmpty()) return null
    var lo = 0
    var hi = cues.lastIndex
    var matchIdx = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (effectiveSubPosMs < cues[mid].startMs) hi = mid - 1 else { matchIdx = mid; lo = mid + 1 }
    }
    return if (matchIdx >= 0 && effectiveSubPosMs <= cues[matchIdx].endMs) {
        cues[matchIdx]
    } else {
        cues.firstOrNull { effectiveSubPosMs in it.startMs..it.endMs }
    }
}

/** Reactive adaptive buffer sizing + optional auto-pause guard (with 3s/8s hysteresis). */
@Composable
internal fun PlayerAdaptiveBufferEffect(
    selectedVideo: VideoStream?,
    settings: AppSettings,
    playerEngine: PlayerEngine,
    coordinator: PlayerCoordinator,
    onAutoPausedChange: (Boolean) -> Unit,
    autoPausedByBufferGuard: () -> Boolean,
) {
    LaunchedEffect(selectedVideo?.id, settings.autoBufferMode, settings.bufferTargetSec, settings.pauseWhileBufferingOrTranslating) {
        onAutoPausedChange(false)
        var smoothedBps = 0L
        combine(playerEngine.snapshot, coordinator.uiState, AiTrace.snapshot) { snap, coordNow, aiSnap ->
            Triple(snap, coordNow, aiSnap)
        }.collect { (snap, coordNow, aiSnap) ->
            smoothedBps = AdaptiveBufferController.smoothBandwidthBps(smoothedBps, playerEngine.bandwidthEstimateBps())
            val wRatio = if (aiSnap.whisperLastDurMs > 0L) aiSnap.whisperLastMs.toFloat() / aiSnap.whisperLastDurMs else 0.3f
            val tierCapSec = when (com.substream.browser.ai.DeviceAiProfiler.cachedProfile?.tier) {
                com.substream.browser.ai.DeviceAiTier.LOW -> 180
                com.substream.browser.ai.DeviceAiTier.HIGH -> 600
                else -> 360
            }
            val rec = AdaptiveBufferController.compute(
                AdaptiveBufferController.Inputs(
                    downloadSpeedBps = smoothedBps,
                    streamBitrateBps = playerEngine.videoBitrateBps(),
                    playbackSpeed = snap.playbackSpeed,
                    llmAvgMs = aiSnap.llmAvgMs,
                    whisperSpeedRatio = wRatio,
                    isTranslating = coordNow.isTranslating,
                    isWhisperActive = coordNow.asrEnabled,
                    hasCompanionAudio = !selectedVideo?.companionAudioUrl.isNullOrBlank(),
                    maxBufferCapSec = minOf(tierCapSec, settings.bufferTargetSec.coerceAtLeast(45)),
                ),
            )
            playerEngine.updateBufferConfig(
                if (settings.autoBufferMode) rec.frontBufferSec else settings.bufferTargetSec,
                rec.backBufferSec,
                rec.resumeThresholdSec,
            )
            if (AiTrace.debugEnabled) {
                AiTrace.lastBufferPolicy = "ewma=${smoothedBps / 1000}kbps · front=${rec.frontBufferSec}s · back=${rec.backBufferSec}s · resume=${rec.resumeThresholdSec}s (${rec.reason})"
            }
            if (settings.pauseWhileBufferingOrTranslating && snap.loadedVideoId != null) {
                val vidUrl = selectedVideo?.url.orEmpty()
                val isLocal = vidUrl.startsWith("file://") || vidUrl.startsWith("content://")
                val needsBuf = !isLocal && snap.bufferedAheadMs < 3_000L && snap.durationMs > 15_000L
                val needsTrans = coordNow.isTranslating && snap.cues.firstOrNull { snap.currentPosMs in it.startMs..it.endMs }?.translatedText.isNullOrBlank()
                val needsAsr = coordNow.asrEnabled && !coordinator.userForcedPlayUntilSeek &&
                    (aiSnap.whisperState == AiRunState.LOADING || aiSnap.llmState == AiRunState.LOADING || coordinator.isWhisperInitialBuffering())
                val resumeBufMs = maxOf(8_000L, rec.resumeThresholdSec * 1000L)
                if ((needsBuf || needsTrans || needsAsr) && playerEngine.exoPlayer.isPlaying) {
                    onAutoPausedChange(true)
                    playerEngine.exoPlayer.pause()
                } else if (autoPausedByBufferGuard() && !needsTrans && !needsAsr && (isLocal || snap.bufferedAheadMs >= resumeBufMs)) {
                    onAutoPausedChange(false)
                    playerEngine.exoPlayer.play()
                }
            } else if (autoPausedByBufferGuard()) {
                onAutoPausedChange(false)
            }
        }
    }
}

/** Offline Android TextToSpeech read-aloud lifecycle for translated subtitles (0 MB, zero APIs). */
@Composable
internal fun PlayerTtsEffect(
    context: Context,
    ttsEnabled: Boolean,
    onTtsEnabledChange: (Boolean) -> Unit,
    activeCue: SubtitleCue?,
    isPlaying: Boolean,
    targetLangCode: String,
) {
    var ttsEngine by remember { mutableStateOf<TextToSpeech?>(null) }
    var ttsReady by remember { mutableStateOf(false) }

    DisposableEffect(ttsEnabled) {
        if (!ttsEnabled) {
            ttsEngine?.stop()
            ttsEngine?.shutdown()
            ttsEngine = null
            ttsReady = false
            onDispose { }
        } else {
            var disposed = false
            lateinit var engineRef: TextToSpeech
            engineRef = TextToSpeech(context.applicationContext) { status ->
                if (disposed || ttsEngine !== engineRef) return@TextToSpeech
                val ok = (status == TextToSpeech.SUCCESS)
                ttsReady = ok
                if (!ok) {
                    onTtsEnabledChange(false)
                    AiTrace.log("TTS_ERR", "init status=$status")
                    Toast.makeText(context, "Text-to-Speech unavailable on this device", Toast.LENGTH_SHORT).show()
                }
            }
            ttsEngine = engineRef
            onDispose {
                disposed = true
                engineRef.stop()
                engineRef.shutdown()
                if (ttsEngine === engineRef) ttsEngine = null
                ttsReady = false
            }
        }
    }

    LaunchedEffect(ttsEnabled, ttsReady, activeCue?.index, isPlaying, targetLangCode) {
        if (!ttsEnabled || !ttsReady) return@LaunchedEffect
        val engine = ttsEngine ?: return@LaunchedEffect
        if (!isPlaying) {
            engine.stop()
            return@LaunchedEffect
        }
        val line = (activeCue?.translatedText?.ifBlank { null } ?: activeCue?.text)?.trim()
        if (!line.isNullOrBlank()) {
            runCatching {
                engine.language = Locale.forLanguageTag(targetLangCode)
                engine.speak(line, TextToSpeech.QUEUE_FLUSH, null, "cue_${activeCue?.index}")
            }.onFailure {
                AiTrace.log("TTS_ERR", it.message ?: "speak failed")
            }
        }
    }
}
