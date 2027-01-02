package com.substream.browser.player

import android.app.ActivityManager
import android.content.Context
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.MediaSession
import com.substream.browser.data.LogSanitizer
import com.substream.browser.data.MediaSessionRepository
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.VideoStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import java.io.File
import java.util.Locale

enum class EqPreset(val label: String) {
    FLAT("Flat"),
    VOICE("Voice"),
    BASS("Bass+"),
    NIGHT("Night"),
}

data class VideoDebugStats(
    val resolution: String = "—",
    val fps: String = "—",
    val droppedFrames: Int = 0,
    val renderedFrames: Int = 0,
    val videoCodec: String = "—",
    val videoDecoder: String = "—",
    val audioCodec: String = "—",
    val audioDecoder: String = "—",
    val colorInfo: String = "—",
    val bitrateKbps: Int = 0,
    val cpuPercent: Int = 0,
    val appRamMb: Int = 0,
    val availRamMb: Int = 0,
    val timeToFirstFrameMs: Long = 0L,
    val rebufferCount: Int = 0,
    val totalRebufferMs: Long = 0L,
    val renderedFps: Int = 0,
    val framesChanging: Boolean = false,
)

data class PlayerSnapshot(
    val loadedVideoId: String? = null,
    val loadedVideoTitle: String? = null,
    val loadedSubtitleKey: String? = null,
    val cues: List<SubtitleCue> = emptyList(),
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val currentPosMs: Long = 0L,
    val bufferedPosMs: Long = 0L,
    val durationMs: Long = 0L,
    val currentTracks: Tracks = Tracks.EMPTY,
    val liveEmbeddedCue: String? = null,
    val lastErrorMessage: String? = null,
    val audioBoostPercent: Int = 100, // 100 = normal, up to 200
    val eqPreset: EqPreset = EqPreset.FLAT,
    val preferSoftwareDecoder: Boolean = false,
    val skipSilence: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val fallbackSuggestionVideoId: String? = null,
    val debugStats: VideoDebugStats = VideoDebugStats(),
) {
    val bufferedAheadMs: Long
        get() = (bufferedPosMs - currentPosMs).coerceAtLeast(0L)
}

/**
 * Activity-scoped persistent Media3 ExoPlayer controller.
 *
 * Key capabilities:
 * - Survives tab switches (Browser <-> Player <-> Library <-> Settings) so buffering & translated cues never reset.
 * - Aggressive VOD & live-edge buffering (60s min / 180s max ahead + 30s back-buffer).
 * - Keeps buffering in the background & with screen off via [BackgroundBufferService].
 * - Jellyfin FFmpeg audio decoder enabled (AC-3, E-AC-3, DTS, TrueHD, WMA, ALAC for .mkv/.avi).
 * - Optional Software Video Decoder preference (for 10-bit HEVC/AV1 GPU-glitch fallback).
 * - Resilient segment retry policy + auto-fallback to next stream on HTTP 401/403/404.
 * - Audio Boost ([LoudnessEnhancer]), Audio Equalizer presets ([Equalizer]), Skip Silence, and pitch-preserved 0.25x-4.0x speed.
 * - Real-time Video Stability Telemetry (FPS, dropped frames, load time, rebuffers, codecs, HW/SW GPU decoder, color space, CPU/RAM).
 */
@OptIn(UnstableApi::class)
class PlayerEngine(
    context: Context,
    private val httpClient: OkHttpClient,
    private val repository: MediaSessionRepository,
) {
    private val appContext = context.applicationContext

    private val _snapshot = MutableStateFlow(PlayerSnapshot())
    val snapshot: StateFlow<PlayerSnapshot> = _snapshot.asStateFlow()

    private val failedVideoIds = LinkedHashSet<String>()
    private var hasReachedReadyForCurrentVideo = false
    private val audioEffects = PlayerAudioEffects()
    private val debugTelemetry = PlayerDebugTelemetry(appContext)
    @Volatile private var preferSoftwareVideoDecoder: Boolean = false
    private var lastNotifUpdateMs = 0L
    private val progressHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val progressTick: Runnable = Runnable { pollProgress(); syncProgressTicker() }
    private fun syncProgressTicker() { progressHandler.removeCallbacks(progressTick); if (exoPlayer.isPlaying) progressHandler.postDelayed(progressTick, 100L) else if (exoPlayer.playbackState == Player.STATE_BUFFERING) progressHandler.postDelayed(progressTick, 250L) }
    private var loadStartWallMs = 0L
    private var timeToFirstFrameMs = 0L
    private var rebufferStartWallMs = 0L
    private var rebufferCount = 0
    private var totalRebufferMs = 0L
    @Volatile private var activeVideoDecoderName: String = "—"
    @Volatile private var activeAudioDecoderName: String = "—"

    @Volatile private var dynamicMaxBufferSec: Int = 180
    @Volatile private var dynamicBackBufferSec: Int = 30
    @Volatile private var dynamicResumeThresholdSec: Int = 5
    @Volatile private var mediaCacheLimitMb: Int = -1
    @Volatile private var released = false
    @Volatile private var loadedCompanionAudioUrl: String? = null
    private val bandwidthMeter = androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.Builder(appContext).build()

    fun bandwidthEstimateBps(): Long = bandwidthMeter.bitrateEstimate
    fun videoBitrateBps(): Long = exoPlayer.videoFormat?.bitrate?.toLong()?.coerceAtLeast(0L) ?: 0L
    fun setDynamicMaxBufferSec(sec: Int) = updateBufferConfig(sec, (sec * 0.25f).toInt().coerceIn(5, 180), dynamicResumeThresholdSec)
    fun updateBufferConfig(frontSec: Int, backSec: Int, resumeSec: Int = dynamicResumeThresholdSec) {
        dynamicMaxBufferSec = frontSec.coerceIn(30, 600); dynamicBackBufferSec = backSec.coerceIn(5, 180); dynamicResumeThresholdSec = resumeSec.coerceIn(1, 30)
    }

    private val baseLoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(60_000, 600_000, 2_500, 5_000)
        .setBackBuffer(30_000, true)
        .setPrioritizeTimeOverSizeThresholds(true)
        .build()
    private val loadControl = DynamicLoadControl(baseLoadControl, { dynamicBackBufferSec }, { dynamicResumeThresholdSec }) { dynamicMaxBufferSec }

    // Hardware decoders first (or software-first when user enables SW fallback), plus Jellyfin FFmpeg audio decoder
    private val codecSelector = MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
        val infos = MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
        if (preferSoftwareVideoDecoder && mimeType.startsWith("video/")) infos.sortedByDescending { it.softwareOnly } else infos
    }

    @Volatile var ocrEnabled: Boolean = false
    @Volatile var onBitmapSubtitleCue: ((android.graphics.Bitmap) -> Unit)? = null
    fun setLiveEmbeddedCue(text: String?) { _snapshot.update { it.copy(liveEmbeddedCue = text) } }

    private val renderersFactory = object : DefaultRenderersFactory(appContext) {
        // AI-NOTE: setEnableAudioTrackPlaybackParams is deprecated in Media3 but still required here; the build fails on new warnings.
        @Suppress("DEPRECATION")
        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean,
        ): androidx.media3.exoplayer.audio.AudioSink {
            return androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .build()
        }
    }
        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        .setMediaCodecSelector(codecSelector)

    val exoPlayer: ExoPlayer = ExoPlayer.Builder(appContext, renderersFactory)
        .setLoadControl(loadControl)
        .setBandwidthMeter(bandwidthMeter)
        .setAudioAttributes(androidx.media3.common.AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .build()
        .apply { setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC) }

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(playing: Boolean) {
            _snapshot.update { it.copy(isPlaying = playing) }
            pollProgress(); syncProgressTicker(); updateForegroundNotification(force = true)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val buffering = playbackState == Player.STATE_BUFFERING
            val now = SystemClock.elapsedRealtime()
            if (buffering && hasReachedReadyForCurrentVideo && rebufferStartWallMs == 0L) {
                rebufferStartWallMs = now
            } else if (!buffering && rebufferStartWallMs > 0L) {
                val dur = (now - rebufferStartWallMs).coerceAtLeast(0L)
                if (dur >= 50L) { rebufferCount++; totalRebufferMs += dur }
                rebufferStartWallMs = 0L
            }
            _snapshot.update { it.copy(isBuffering = buffering) }
            if (playbackState == Player.STATE_READY) {
                if (!hasReachedReadyForCurrentVideo && loadStartWallMs > 0L) {
                    timeToFirstFrameMs = (now - loadStartWallMs).coerceAtLeast(0L)
                }
                val size = exoPlayer.videoSize
                val msg = "${size.width}x${size.height} dur=${exoPlayer.duration}ms load=${timeToFirstFrameMs}ms"
                if (!hasReachedReadyForCurrentVideo) { val z = size.width == 0 || size.height == 0; if (z) com.substream.browser.model.AiTrace.log("PLAYER_READY_ERR", msg) else { repository.logDebug("PLAYER_READY: $msg"); com.substream.browser.model.AiTrace.recordEvent("EX", "PLAYER_READY", durMs = timeToFirstFrameMs, kv = msg); com.substream.browser.data.RuntimeHealthTracker.logMilestone("after_player_ready", appContext) } } else repository.logDebug("PLAYER_RESUME: pos=${exoPlayer.currentPosition / 1000}s rebuf=${rebufferCount}x/${totalRebufferMs}ms")
                hasReachedReadyForCurrentVideo = true
                applyAudioBoost(_snapshot.value.audioBoostPercent)
                applyEqPreset(_snapshot.value.eqPreset)
                updateForegroundNotification(force = true)
            } else if (playbackState == Player.STATE_ENDED) {
                // Release CPU/Wi-Fi WakeLocks once video finishes
                BackgroundBufferService.stop(appContext)
            }
            pollProgress(); syncProgressTicker()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) { pollProgress() }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId > 0) { applyAudioBoost(_snapshot.value.audioBoostPercent); applyEqPreset(_snapshot.value.eqPreset) }
        }

        override fun onTracksChanged(tracks: Tracks) {
            _snapshot.update { it.copy(currentTracks = tracks) }
        }

        override fun onCues(cueGroup: CueGroup) {
            val text = cueGroup.cues.mapNotNull { it.text?.toString()?.trim() }.filter { it.isNotEmpty() }.joinToString("\n").ifBlank { null }
            if (text != null) { _snapshot.update { it.copy(liveEmbeddedCue = text) }; return }
            val bmp = if (ocrEnabled) cueGroup.cues.firstOrNull { it.bitmap != null }?.bitmap else null
            if (bmp != null) onBitmapSubtitleCue?.invoke(bmp) else _snapshot.update { it.copy(liveEmbeddedCue = null) }
        }

        override fun onPlayerError(error: PlaybackException) {
            val cause = error.cause
            val httpCode = (cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
            val detail = (cause?.message ?: error.message)?.take(140)
            val msg = "Playback error (${error.errorCodeName})" +
                (if (httpCode != null) " HTTP $httpCode" else "") +
                ": ${cause?.javaClass?.simpleName ?: "Unknown"}" +
                (if (!detail.isNullOrBlank()) " - $detail" else "")
            com.substream.browser.model.AiTrace.lastPlayerError = LogSanitizer.redactUrls(msg)
            repository.logDebug("PLAYER_ERR: $msg")

            // Only auto-fallback on INITIAL load failure (never switch streams mid-playback while seeking!)
            val currentId = _snapshot.value.loadedVideoId
            var fallbackId: String? = null
            if (!hasReachedReadyForCurrentVideo && currentId != null && httpCode in listOf(401, 403, 404)) {
                failedVideoIds.add(currentId)
                val nextVideo = repository.state.value.videos.firstOrNull { v ->
                    !v.isBlob && v.id != currentId && v.id !in failedVideoIds
                }
                if (nextVideo != null) {
                    fallbackId = nextVideo.id
                    repository.logDebug("AUTO_FALLBACK: Initial HTTP $httpCode -> switching to next stream (${nextVideo.streamType})")
                }
            }

            if (fallbackId == null) BackgroundBufferService.stop(appContext)
            _snapshot.update { it.copy(isBuffering = false, lastErrorMessage = LogSanitizer.redactUrls(msg), fallbackSuggestionVideoId = fallbackId) }
        }
    }

    private val analyticsListener = object : AnalyticsListener {
        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            val hwTag = if (decoderName.contains("android", ignoreCase = true) ||
                decoderName.contains("google", ignoreCase = true) ||
                decoderName.contains("sw", ignoreCase = true)
            ) "SW" else "HW/GPU"
            activeVideoDecoderName = "$decoderName ($hwTag)"
        }

        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            activeAudioDecoderName = decoderName
        }
    }

    private val castBridge = CastPlaybackBridge(appContext, exoPlayer)
    val isRemoteCasting: StateFlow<Boolean> = castBridge.isRemoteCasting
    private var mediaSession: MediaSession? = null
    fun activeMediaSession(): MediaSession? = mediaSession
    private var eventLogger: androidx.media3.exoplayer.util.EventLogger? = null
    @Volatile private var showDebugHud: Boolean = false
    fun setEventLoggerEnabled(enabled: Boolean) {
        showDebugHud = enabled
        if (enabled && eventLogger == null) eventLogger = androidx.media3.exoplayer.util.EventLogger("SubStreamMedia3").also { exoPlayer.addAnalyticsListener(it) }
        else if (!enabled && eventLogger != null) { eventLogger?.let { exoPlayer.removeAnalyticsListener(it) }; eventLogger = null }
    }

    init {
        exoPlayer.addListener(listener)
        exoPlayer.addAnalyticsListener(analyticsListener)
        mediaSession = runCatching {
            MediaSession.Builder(appContext, castBridge.activePlayer).setId("substream_session_${System.identityHashCode(this)}").build()
        }.getOrNull()
        BackgroundBufferService.onStopRequested = { stopPlaybackAndBuffering() }
    }

    fun loadVideoIfNeeded(video: VideoStream, startPosMs: Long, autoPlay: Boolean = true) {
        if (_snapshot.value.loadedVideoId == video.id && loadedCompanionAudioUrl == video.companionAudioUrl) return
        loadVideo(video, startPosMs, autoPlay)
    }

    private fun isLoopbackUrl(url: String): Boolean = runCatching {
        val h = java.net.URI(url).host?.lowercase() ?: return false
        h in setOf("127.0.0.1", "localhost", "::1", "[::1]")
    }.getOrDefault(false)

    fun loadVideo(video: VideoStream, startPosMs: Long = 0L, autoPlay: Boolean = true) {
        com.substream.browser.model.AiTrace.checkResurrection("PLAYER_LOAD", "autoPlay=$autoPlay")
        loadedCompanionAudioUrl = video.companionAudioUrl
        val isLoopback = isLoopbackUrl(video.url)
        if (!isLoopback) com.substream.browser.model.AiTrace.nextSessionId()
        com.substream.browser.model.AiTrace.resetSession(); repository.logDebug("PLAYER_LOAD: ${video.streamType} ${video.url} sepAudio=${video.companionAudioUrl != null}")
        hasReachedReadyForCurrentVideo = false
        loadStartWallMs = SystemClock.elapsedRealtime()
        timeToFirstFrameMs = 0L
        rebufferStartWallMs = 0L
        rebufferCount = 0
        totalRebufferMs = 0L
        activeVideoDecoderName = "—"; activeAudioDecoderName = "—"
        debugTelemetry.resetBaselines()
        if (failedVideoIds.size > 64) failedVideoIds.clear()
        val displayTitle = repository.state.value.pageTitle.takeIf { it.isNotBlank() }
            ?: video.label.takeIf { it.isNotBlank() }
            ?: "Video Stream"
        _snapshot.update {
            it.copy(
                loadedVideoId = video.id,
                loadedVideoTitle = displayTitle,
                lastErrorMessage = null,
                fallbackSuggestionVideoId = null,
                isBuffering = true,
                debugStats = VideoDebugStats(),
            )
        }

        runCatching {
            val headers = buildMap {
                put("Accept", "*/*")
                putAll(video.headers)
            }
            val okHttpFactory = OkHttpDataSource.Factory(httpClient)
                .setDefaultRequestProperties(headers)
            val isLocalProxy = isLoopbackUrl(video.url) || video.streamType == "torrent"
            var loggedStrip = false
            var loggedUnknown = false
            val tsSafeHttpFactory = if (isLocalProxy) okHttpFactory else TsSyncStrippingDataSource.Factory(
                upstreamFactory = okHttpFactory,
                onHeaderStripped = { if (!loggedStrip) { loggedStrip = true; repository.logDebug("TS_FIX: Stripped ${it}B prefix") } },
                onUnknownSegmentHeader = { if (!loggedUnknown) { loggedUnknown = true; repository.logDebug("SEG_HEAD: $it") } },
            )
            val useDiskCache = !isLocalProxy && mediaCacheLimitMb != 0 && video.streamType != "rtsp" &&
                !video.url.startsWith("file://") && !video.url.startsWith("content://")
            val cachedHttpFactory = if (useDiskCache) {
                com.substream.browser.data.MediaCacheManager.wrapDataSourceFactory(appContext, tsSafeHttpFactory, mediaCacheLimitMb)
            } else tsSafeHttpFactory
            val dataSourceFactory = DefaultDataSource.Factory(appContext, cachedHttpFactory)
            val resilientPolicy = object : DefaultLoadErrorHandlingPolicy(12) {
                override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                    val ex = loadErrorInfo.exception
                    val httpCode = (ex as? HttpDataSource.InvalidResponseCodeException)?.responseCode
                    // On initial load, fail fast on 401/403/404 so auto-fallback kicks in immediately;
                    // once already playing, back off smoothly on CDN rate-limit 401/403/429/503 so buffering recovers!
                    if (httpCode == 503 && isLocalProxy && loadErrorInfo.errorCount <= 20) {
                        return 500L
                    }
                    if (httpCode in listOf(401, 403, 404, 429, 503)) {
                        return if (!hasReachedReadyForCurrentVideo && httpCode in listOf(401, 403, 404)) {
                            C.TIME_UNSET
                        } else if (loadErrorInfo.errorCount <= 12) {
                            minOf(1_500L * loadErrorInfo.errorCount, 15_000L)
                        } else {
                            C.TIME_UNSET
                        }
                    }
                    // Allow 1 fast retry on transient malformed segment parse glitches
                    if (ex is ParserException && loadErrorInfo.errorCount <= 1) return 400L
                    return minOf(500L * loadErrorInfo.errorCount, 5_000L)
                }
            }
            val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
                .setLoadErrorHandlingPolicy(resilientPolicy)

            val mediaItem = buildMediaItem(appContext.cacheDir, video)
            val audioUrl = video.companionAudioUrl
            if (!audioUrl.isNullOrBlank()) {
                val videoSrc = mediaSourceFactory.createMediaSource(mediaItem)
                val audioSrc = mediaSourceFactory.createMediaSource(MediaItem.fromUri(audioUrl))
                exoPlayer.setMediaSource(MergingMediaSource(videoSrc, audioSrc))
            } else {
                exoPlayer.setMediaSource(mediaSourceFactory.createMediaSource(mediaItem))
            }
            exoPlayer.prepare()
            if (startPosMs > 0L) {
                exoPlayer.seekTo(startPosMs)
            }
            exoPlayer.playWhenReady = autoPlay
            updateForegroundNotification(force = true)
        }.onFailure { err ->
            BackgroundBufferService.stop(appContext)
            val msg = "Player load error: ${err.message}"
            repository.logDebug("PLAYER_ERR: $msg")
            _snapshot.update { it.copy(lastErrorMessage = LogSanitizer.redactUrls(msg), isBuffering = false) }
        }
    }

    fun pollProgress() {
        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
        val buf = exoPlayer.bufferedPosition.coerceAtLeast(pos)
        val dur = exoPlayer.duration.coerceAtLeast(0L)
        val cur = _snapshot.value
        val nowWall = SystemClock.elapsedRealtime()
        val sampledStats = if ((showDebugHud || com.substream.browser.model.AiTrace.debugEnabled) && debugTelemetry.shouldSample(nowWall)) {
            debugTelemetry.sample(
                exoPlayer = exoPlayer,
                prev = cur.debugStats,
                nowWallMs = nowWall,
                activeVideoDecoderName = activeVideoDecoderName,
                activeAudioDecoderName = activeAudioDecoderName,
                timeToFirstFrameMs = timeToFirstFrameMs,
                rebufferCount = rebufferCount,
                totalRebufferMs = totalRebufferMs,
            )
        } else {
            cur.debugStats
        }
        if (pos != cur.currentPosMs || buf != cur.bufferedPosMs || dur != cur.durationMs || sampledStats != cur.debugStats) {
            _snapshot.update {
                it.copy(
                    currentPosMs = pos,
                    bufferedPosMs = buf,
                    durationMs = dur,
                    debugStats = sampledStats,
                )
            }
        }
        if (cur.loadedVideoId != null) {
            updateForegroundNotification(force = false)
        }
    }

    fun clearFallbackSuggestion() {
        _snapshot.update { it.copy(fallbackSuggestionVideoId = null) }
    }

    fun setLoadedSubtitles(key: String?, cues: List<SubtitleCue>) {
        if (key != null && !key.startsWith("whisper") && cues.isNotEmpty()) {
            com.substream.browser.model.AiTrace.recordOriginalSubtitleQa(cues)
        }
        _snapshot.update { it.copy(loadedSubtitleKey = key, cues = cues) }
        castBridge.syncSubtitles(cues)
    }

    fun updateCues(cues: List<SubtitleCue>) {
        _snapshot.update { it.copy(cues = cues) }
        castBridge.syncSubtitles(cues)
    }

    fun setCastSubtitleMeta(mode: com.substream.browser.model.SubtitleDisplayMode, langCode: String) =
        castBridge.setSubtitleMeta(mode, langCode)

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.25f, 4.0f)
        exoPlayer.playbackParameters = PlaybackParameters(clamped, 1.0f)
        _snapshot.update { it.copy(playbackSpeed = clamped) }
    }

    fun setSkipSilence(enabled: Boolean) {
        exoPlayer.skipSilenceEnabled = enabled
        _snapshot.update { it.copy(skipSilence = enabled) }
    }

    fun setAudioBoostPercent(percent: Int) {
        val clamped = percent.coerceIn(100, 200)
        _snapshot.update { it.copy(audioBoostPercent = clamped) }
        applyAudioBoost(clamped)
    }

    private fun applyAudioBoost(percent: Int) = audioEffects.applyAudioBoost(exoPlayer.audioSessionId, percent)

    fun setMediaCacheLimitMb(limitMb: Int) { mediaCacheLimitMb = limitMb }
    fun setPreferSoftwareDecoder(enabled: Boolean) {
        val changed = preferSoftwareVideoDecoder != enabled
        preferSoftwareVideoDecoder = enabled
        _snapshot.update { it.copy(preferSoftwareDecoder = enabled) }
        if (changed && exoPlayer.playbackState != Player.STATE_IDLE && _snapshot.value.loadedVideoId != null) {
            val pos = exoPlayer.currentPosition.coerceAtLeast(0L); val pwr = exoPlayer.playWhenReady
            exoPlayer.stop(); exoPlayer.prepare(); if (pos > 0L) exoPlayer.seekTo(pos); exoPlayer.playWhenReady = pwr
        }
    }
    fun setEqPreset(preset: EqPreset) { _snapshot.update { it.copy(eqPreset = preset) }; applyEqPreset(preset) }
    private fun applyEqPreset(preset: EqPreset) = audioEffects.applyEqPreset(exoPlayer.audioSessionId, preset)
    fun setAudioOnlyMode(enabled: Boolean) { exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, enabled).build() }

    fun togglePlayPause(reloadFallback: (() -> Boolean)? = null) = runCatching {
        val p = castBridge.activePlayer
        when {
            p.playbackState == Player.STATE_ENDED -> {
                p.seekTo(0L)
                p.play()
            }
            p.playWhenReady -> p.pause()
            p.playbackState == Player.STATE_IDLE && p.mediaItemCount > 0 -> {
                p.prepare()
                p.play()
            }
            p.playbackState == Player.STATE_IDLE && p.mediaItemCount == 0 -> {
                if (reloadFallback?.invoke() != true) p.play()
            }
            else -> p.play()
        }
    }.let { }

    fun seekRelative(deltaMs: Long) = runCatching {
        val p = castBridge.activePlayer
        val dur = p.duration
        val target = (p.currentPosition + deltaMs).let { pos -> if (dur > 0L) pos.coerceIn(0L, dur) else pos.coerceAtLeast(0L) }
        p.seekTo(target)
    }.let { }

    fun stopPlaybackAndBuffering() {
        runCatching { val p = castBridge.activePlayer; p.playWhenReady = false; p.stop(); p.clearMediaItems() }
        _snapshot.update { it.copy(loadedVideoId = null, loadedVideoTitle = null, isPlaying = false, isBuffering = false, currentPosMs = 0L, bufferedPosMs = 0L, durationMs = 0L) }
        BackgroundBufferService.stop(appContext)
    }

    fun release() {
        if (released) return; released = true
        progressHandler.removeCallbacks(progressTick)
        BackgroundBufferService.onStopRequested = null
        BackgroundBufferService.stop(appContext)
        audioEffects.release()
        runCatching { mediaSession?.release() }; mediaSession = null
        castBridge.release()
        setEventLoggerEnabled(false)
        exoPlayer.removeAnalyticsListener(analyticsListener)
        exoPlayer.removeListener(listener)
        exoPlayer.release()
    }

    private fun updateForegroundNotification(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotifUpdateMs < 4000L) return
        lastNotifUpdateMs = now
        val snap = _snapshot.value
        if (snap.loadedVideoId == null) return
        val aheadSec = (snap.bufferedAheadMs / 1000L).coerceAtLeast(0L)
        val stateLabel = when { snap.isPlaying -> "Playing"; snap.isBuffering -> "Buffering"; else -> "Paused (pre-buffering)" }
        val bufLabel = if (aheadSec >= 60L) "+${aheadSec / 60}m ${aheadSec % 60}s buffered" else "+${aheadSec}s buffered"
        BackgroundBufferService.startOrUpdate(appContext, "$stateLabel · $bufLabel")
    }

    private fun buildMediaItem(cacheDir: File, video: VideoStream): MediaItem {
        val liveConfig = MediaItem.LiveConfiguration.Builder()
            .setTargetOffsetMs(10_000L)
            .setMinOffsetMs(4_000L)
            .setMaxOffsetMs(30_000L)
            .build()

        val title = repository.state.value.pageTitle.takeIf { it.isNotBlank() }
            ?: video.label.takeIf { it.isNotBlank() }
            ?: "Video Stream"
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist("SubStream Browser")
            .build()

        val synthetic = video.syntheticPlaylistBody
        if (!synthetic.isNullOrBlank() && video.streamType == "hls") {
            val targetName = "synthetic_master_${video.id.hashCode()}.m3u8"
            runCatching {
                cacheDir.listFiles()?.forEach { f ->
                    if (f.name.startsWith("synthetic_master_") && f.name != targetName) {
                        f.delete()
                    }
                }
            }
            val file = File(cacheDir, targetName)
            file.writeText(synthetic)
            return MediaItem.Builder()
                .setUri(Uri.fromFile(file))
                .setMimeType(MimeTypes.APPLICATION_M3U8)
                .setLiveConfiguration(liveConfig)
                .setMediaMetadata(metadata)
                .build()
        }
        val builder = MediaItem.Builder()
            .setUri(video.url)
            .setLiveConfiguration(liveConfig)
            .setMediaMetadata(metadata)
        when (video.streamType) {
            "hls" -> builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            "dash" -> builder.setMimeType(MimeTypes.APPLICATION_MPD)
            "rtsp" -> builder.setMimeType(MimeTypes.APPLICATION_RTSP)
        }
        return builder.build()
    }
}
