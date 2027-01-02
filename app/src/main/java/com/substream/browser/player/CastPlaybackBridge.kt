package com.substream.browser.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.cast.Cast
import androidx.media3.cast.CastParams
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.cast.MediaItemConverter
import androidx.media3.cast.RemoteCastPlayer
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaTrack
import com.google.android.gms.cast.TextTrackStyle
import com.google.android.gms.cast.framework.CastContext
import com.substream.browser.model.AiTrace
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.SubtitleDisplayMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Wraps the local [ExoPlayer] in a Media3 [CastPlayer] for seamless local <-> Google Cast
 * Output Switcher handoff, and serves active translated/original cues as CORS-enabled WebVTT
 * converted into real Google Cast [MediaTrack] items (since [DefaultMediaItemConverter] ignores
 * [MediaItem.LocalConfiguration.subtitleConfigurations]).
 */
@OptIn(UnstableApi::class)
class CastPlaybackBridge(
    context: Context,
    private val localPlayer: ExoPlayer,
) {
    private val appContext = context.applicationContext
    private val released = AtomicBoolean(false)
    private val subtitleServer = LanSubtitleServer()
    private val _isRemoteCasting = MutableStateFlow(false)
    val isRemoteCasting: StateFlow<Boolean> = _isRemoteCasting.asStateFlow()

    @Volatile private var lastCues: List<SubtitleCue> = emptyList()
    @Volatile private var lastDisplayMode: SubtitleDisplayMode = SubtitleDisplayMode.TRANSLATED_ONLY
    @Volatile private var lastLangCode: String = "en"
    @Volatile private var lastSubtitleSignature: Int = 0
    @Volatile private var lastAttachedTrackId: Long? = null

    private val subtitleConverter = object : MediaItemConverter {
        private val delegate = DefaultMediaItemConverter()

        override fun toMediaItem(item: MediaQueueItem): MediaItem = delegate.toMediaItem(item)

        override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem {
            val baseItem = delegate.toMediaQueueItem(mediaItem)
            val subs = mediaItem.localConfiguration?.subtitleConfigurations.orEmpty()
            val baseInfo = baseItem.media
            if (subs.isEmpty() || baseInfo == null) return baseItem
            val tracks = subs.mapIndexed { idx, sub ->
                MediaTrack.Builder((idx + 1).toLong(), MediaTrack.TYPE_TEXT)
                    .setSubtype(MediaTrack.SUBTYPE_SUBTITLES)
                    .setContentId(sub.uri.toString())
                    .setContentType(sub.mimeType ?: MimeTypes.TEXT_VTT)
                    .setLanguage(sub.language ?: lastLangCode)
                    .setName(sub.label ?: "Subtitles")
                    .build()
            }
            val updatedInfo = MediaInfo.Builder(baseInfo.contentId)
                .setStreamType(baseInfo.streamType)
                .setContentType(baseInfo.contentType)
                .apply {
                    baseInfo.metadata?.let { setMetadata(it) }
                    baseInfo.customData?.let { setCustomData(it) }
                    baseInfo.entity?.let { setEntity(it) }
                    if (baseInfo.streamDuration >= 0L) setStreamDuration(baseInfo.streamDuration)
                }
                .setMediaTracks(tracks)
                .build()
            val activeIds = longArrayOf(1L)
            lastAttachedTrackId = 1L
            AiTrace.log("CAST_SUB", "converter tracks=${tracks.size} lang=${tracks.first().language}")
            return MediaQueueItem.Builder(updatedInfo)
                .setActiveTrackIds(activeIds)
                .setAutoplay(baseItem.autoplay)
                .setStartTime(baseItem.startTime)
                .apply { baseItem.customData?.let { setCustomData(it) } }
                .build()
        }
    }

    private val castPlayer: CastPlayer? = if (castInitialized.get()) {
        runCatching {
            val remotePlayer = RemoteCastPlayer.Builder(appContext)
                .setMediaItemConverter(subtitleConverter)
                .build()
            CastPlayer.Builder(appContext)
                .setLocalPlayer(localPlayer)
                .setRemotePlayer(remotePlayer)
                .build()
        }.onFailure { err ->
            AiTrace.log("CAST_ERR", "CastPlayer init failed: ${err.javaClass.simpleName}: ${err.message?.take(80)}")
        }.getOrNull()
    } else null

    val activePlayer: Player = castPlayer ?: localPlayer

    private fun activateRemoteTextTrackIfNeeded() {
        val tid = lastAttachedTrackId ?: return
        runCatching {
            val client = CastContext.getSharedInstance(appContext).sessionManager.currentCastSession?.remoteMediaClient ?: return
            client.setTextTrackStyle(TextTrackStyle.fromSystemSettings(appContext))
            client.setActiveMediaTracks(longArrayOf(tid))
        }.onFailure { err ->
            AiTrace.log("CAST_ERR", "activate track failed: ${err.javaClass.simpleName}: ${err.message?.take(80)}")
        }
    }

    private val deviceListener = object : Player.Listener {
        override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) {
            val remote = deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE
            if (_isRemoteCasting.value != remote) {
                _isRemoteCasting.value = remote
                lastSubtitleSignature = 0
                lastAttachedTrackId = null
                AiTrace.log("CAST_ROUTE", if (remote) "REMOTE" else "LOCAL")
                if (remote) {
                    pushSubtitlesToCastIfNeeded(force = true)
                } else {
                    subtitleServer.close()
                }
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (_isRemoteCasting.value && mediaItem != null) {
                pushSubtitlesToCastIfNeeded(force = false)
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (_isRemoteCasting.value && playbackState == Player.STATE_READY) {
                pushSubtitlesToCastIfNeeded(force = false)
                activateRemoteTextTrackIfNeeded()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (_isRemoteCasting.value) {
                AiTrace.log("CAST_SYNC", "playing=$isPlaying posMs=${activePlayer.currentPosition}")
                pushSubtitlesToCastIfNeeded(force = false)
                if (isPlaying) activateRemoteTextTrackIfNeeded()
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (_isRemoteCasting.value && reason == Player.DISCONTINUITY_REASON_SEEK) {
                AiTrace.log("CAST_SYNC", "seek ${oldPosition.positionMs}->${newPosition.positionMs}ms")
            }
        }
    }

    private val captioningManager: android.view.accessibility.CaptioningManager? =
        appContext.getSystemService(Context.CAPTIONING_SERVICE) as? android.view.accessibility.CaptioningManager

    private val captionChangeListener = object : android.view.accessibility.CaptioningManager.CaptioningChangeListener() {
        override fun onEnabledChanged(enabled: Boolean) = pushTextTrackStyleIfCasting()
        override fun onFontScaleChanged(fontScale: Float) = pushTextTrackStyleIfCasting()
        override fun onUserStyleChanged(userStyle: android.view.accessibility.CaptioningManager.CaptionStyle) =
            pushTextTrackStyleIfCasting()
    }

    private fun pushTextTrackStyleIfCasting() {
        if (!_isRemoteCasting.value || released.get()) return
        runCatching {
            val client = CastContext.getSharedInstance(appContext).sessionManager.currentCastSession?.remoteMediaClient ?: return
            client.setTextTrackStyle(TextTrackStyle.fromSystemSettings(appContext))
        }
    }

    init {
        activePlayer.addListener(deviceListener)
        runCatching { captioningManager?.addCaptioningChangeListener(captionChangeListener) }
    }

    /** Updates subtitle display mode and BCP-47 language used when attaching tracks to Cast. */
    fun setSubtitleMeta(displayMode: SubtitleDisplayMode, langCode: String) {
        val changed = lastDisplayMode != displayMode || lastLangCode != langCode
        lastDisplayMode = displayMode
        lastLangCode = langCode
        if (changed && _isRemoteCasting.value) {
            pushSubtitlesToCastIfNeeded(force = true)
        }
    }

    /** Updates active cues for Google Cast; attaches a LAN WebVTT track when casting remotely. */
    fun syncSubtitles(
        cues: List<SubtitleCue>,
        displayMode: SubtitleDisplayMode = lastDisplayMode,
        langCode: String = lastLangCode,
    ) {
        lastCues = cues
        lastDisplayMode = displayMode
        lastLangCode = langCode
        if (_isRemoteCasting.value) {
            pushSubtitlesToCastIfNeeded(force = false)
        }
    }

    private fun pushSubtitlesToCastIfNeeded(force: Boolean) {
        val cp = castPlayer ?: run {
            AiTrace.log("CAST_SUB_SKIP", "reason=no_cast_player")
            return
        }
        if (!_isRemoteCasting.value || released.get()) return
        val cues = lastCues
        val mode = lastDisplayMode
        if (cues.isEmpty()) {
            AiTrace.log("CAST_SUB_SKIP", "reason=no_cues")
            return
        }
        if (mode == SubtitleDisplayMode.OFF) {
            AiTrace.log("CAST_SUB_SKIP", "reason=mode_off")
            return
        }
        val sig = (cues.size * 31 + cues.count { !it.translatedText.isNullOrBlank() }) * 31 + mode.ordinal * 7 + lastLangCode.hashCode()
        if (!force && sig == lastSubtitleSignature) return
        val currentItem = cp.currentMediaItem ?: run {
            AiTrace.log("CAST_SUB_SKIP", "reason=no_media_item cues=${cues.size}")
            return
        }
        val subUrl = subtitleServer.publish(cues, mode) ?: run {
            AiTrace.log("CAST_SUB_SKIP", "reason=publish_failed cues=${cues.size}")
            return
        }
        val posMs = cp.currentPosition.coerceAtLeast(0L)
        val wasPlaying = cp.playWhenReady
        val subCfg = MediaItem.SubtitleConfiguration.Builder(Uri.parse(subUrl))
            .setMimeType(MimeTypes.TEXT_VTT)
            .setLanguage(lastLangCode)
            .setLabel(if (mode == SubtitleDisplayMode.ORIGINAL_ONLY) "Original" else "Translated")
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
        val updated = currentItem.buildUpon()
            .setSubtitleConfigurations(listOf(subCfg))
            .build()
        lastSubtitleSignature = sig
        runCatching {
            cp.setMediaItem(updated, posMs)
            cp.prepare()
            cp.playWhenReady = wasPlaying
            AiTrace.log("CAST_SUB", "attached vtt cues=${cues.size} mode=${mode.name} lang=$lastLangCode")
        }.onFailure { err ->
            lastSubtitleSignature = 0
            AiTrace.log("CAST_ERR", "sub attach failed: ${err.javaClass.simpleName}: ${err.message?.take(80)}")
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        runCatching { captioningManager?.removeCaptioningChangeListener(captionChangeListener) }
        activePlayer.removeListener(deviceListener)
        subtitleServer.close()
        runCatching { castPlayer?.release() }
    }

    companion object {
        private val castInitialized = AtomicBoolean(false)

        val isCastAvailable: Boolean
            get() = castInitialized.get()

        /** Initializes Media3 Cast singleton on the main thread in Application.onCreate(). */
        fun initializeCast(context: Context) {
            if (castInitialized.get()) return
            runCatching {
                val params = CastParams.Builder()
                    .setRemoteToLocalEnabled(true)
                    .setShowSystemOutputSwitcherOnCastButtonClick(true)
                    .build()
                Cast.getSingletonInstance(context.applicationContext).initialize(params)
                castInitialized.set(true)
                AiTrace.log("CAST_INIT", "media3-cast initialized (OutputSwitcher=on)")
            }.onFailure { err ->
                castInitialized.set(false)
                AiTrace.log("CAST_INIT", "unavailable: ${err.javaClass.simpleName}: ${err.message?.take(80)}")
            }
        }
    }
}
