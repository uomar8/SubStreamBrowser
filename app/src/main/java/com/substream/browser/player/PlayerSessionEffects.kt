package com.substream.browser.player

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.substream.browser.data.MediaSessionRepository
import com.substream.browser.data.PlaybackResumeStore
import com.substream.browser.model.AiTrace
import com.substream.browser.model.MediaSessionState
import com.substream.browser.model.SubtitleTrack
import com.substream.browser.model.VideoStream
import com.substream.browser.subtitle.LocalSubtitleMatcher
import kotlinx.coroutines.delay

/**
 * Side-effect helpers extracted from [PlayerScreen] for local subtitle discovery,
 * video loading with auto-resume, periodic position saving, and sleep timer expiry.
 */
@Composable
internal fun PlayerLocalSubtitleScanEffect(
    context: Context,
    selectedVideo: VideoStream?,
    mediaState: MediaSessionState,
    repository: MediaSessionRepository,
    targetLangCode: String,
    chosenSubId: String?,
    scannedLocalSubVideos: MutableSet<String>,
    onPickSubId: (String) -> Unit,
) {
    LaunchedEffect(selectedVideo?.id) {
        val video = selectedVideo ?: return@LaunchedEffect
        val isLocal = video.url.startsWith("content://") || video.url.startsWith("file://")
        if (!isLocal || video.url.contains("/torrent_streams/") || !scannedLocalSubVideos.add(video.id)) return@LaunchedEffect
        val matches = LocalSubtitleMatcher.findForVideo(
            context = context,
            videoUri = Uri.parse(video.url),
            videoTitleHint = video.label,
        )
        if (matches.isNotEmpty()) {
            val existingLabels = mediaState.subtitles.map { it.label }.toSet()
            var firstAddedId: String? = null
            var preferredId: String? = null
            matches.forEach { cand ->
                if (cand.displayLabel !in existingLabels) {
                    val added = repository.addLocalSubtitle(
                        label = cand.displayLabel,
                        format = cand.format,
                        content = cand.content,
                        lang = cand.langCode,
                        autoSelect = false,
                    )
                    if (firstAddedId == null) firstAddedId = added.id
                    if (preferredId == null && cand.langCode != targetLangCode) preferredId = added.id
                }
            }
            val pickId = preferredId ?: firstAddedId
            if (pickId != null && chosenSubId == null && !mediaState.subtitlesDisabledByUser) {
                onPickSubId(pickId)
            }
            Toast.makeText(context, "Found ${matches.size} local subtitle(s)", Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable
internal fun PlayerVideoLoadEffect(
    selectedVideo: VideoStream?,
    mediaState: MediaSessionState,
    playerSnap: PlayerSnapshot,
    playerEngine: PlayerEngine,
    resumeStore: PlaybackResumeStore,
    resumeKey: String,
    chosenVideoId: String?,
    chosenSubId: String?,
    onStopTorrentStream: () -> Unit,
    onSetSubOffsetMs: (Long) -> Unit,
    onPickSubId: (String) -> Unit,
    onSetResumedFromMs: (Long?) -> Unit,
) {
    LaunchedEffect(selectedVideo?.id, selectedVideo?.companionAudioUrl) {
        val video = selectedVideo ?: return@LaunchedEffect
        AiTrace.log(
            "LINK_PLAYER_VIDEO",
            "type=${video.streamType} src=${video.source} action=${if (video.streamType == "torrent") "open_torrent" else "load_engine"}",
        )
        if (video.streamType == "torrent") return@LaunchedEffect
        if (!video.url.startsWith("http://127.0.0.1") && !video.url.contains("/torrent_streams/") &&
            (video.id == chosenVideoId || video.id == mediaState.activeVideoId)
        ) {
            onStopTorrentStream()
        }
        val meta = resumeStore.getMeta(resumeKey)
        val savedPos = if (mediaState.lastPlayingPositionMs > 0L) mediaState.lastPlayingPositionMs else meta.positionMs
        if (savedPos > 0L) onSetSubOffsetMs(meta.subOffsetMs)
        if (chosenSubId == null && !mediaState.subtitlesDisabledByUser && meta.subLang.isNotBlank()) {
            mediaState.subtitles.firstOrNull { it.lang.equals(meta.subLang, ignoreCase = true) }?.id?.let(onPickSubId)
        }
        onSetResumedFromMs(
            if (playerSnap.loadedVideoId != video.id && savedPos > 5_000L && mediaState.lastPlayingPositionMs == 0L) savedPos else null,
        )
        playerEngine.loadVideoIfNeeded(video = video, startPosMs = savedPos, autoPlay = true)
    }
}

@Composable
internal fun PlayerResumeAndSleepEffects(
    context: Context,
    resumeKey: String,
    isPlaying: Boolean,
    playerEngine: PlayerEngine,
    coordinator: PlayerCoordinator,
    resumeStore: PlaybackResumeStore,
    subOffsetMs: Long,
    selectedSubtitle: SubtitleTrack?,
    sleepTimerRemainingSec: Int,
    onSleepTimerTick: (Int) -> Unit,
) {
    LaunchedEffect(resumeKey, isPlaying) {
        if (resumeKey.isBlank()) return@LaunchedEffect
        while (true) {
            delay(5000)
            val snap = playerEngine.snapshot.value
            if (snap.loadedVideoId != null && snap.durationMs >= 60_000L) {
                resumeStore.savePosition(
                    key = resumeKey,
                    positionMs = snap.currentPosMs,
                    durationMs = snap.durationMs,
                    subOffsetMs = subOffsetMs,
                    subLang = selectedSubtitle?.lang.orEmpty(),
                )
            }
        }
    }
    LaunchedEffect(sleepTimerRemainingSec) {
        if (sleepTimerRemainingSec > 0) {
            delay(1000)
            val next = sleepTimerRemainingSec - 1
            onSleepTimerTick(next)
            if (next == 0) {
                AiTrace.traceUiClick("sleep_timer_expire", { coordinator.uiControlSnapshot() }) {
                    coordinator.closeActiveVideo()
                }
                Toast.makeText(context, "Sleep timer finished — playback stopped.", Toast.LENGTH_LONG).show()
            }
        }
    }
}
