package com.substream.browser.player

import android.content.Context
import android.media.AudioDeviceInfo
import android.net.Uri
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.video.VideoRendererEventListener
import com.substream.browser.model.AiTrace
import com.substream.browser.model.VideoStream
import okhttp3.OkHttpClient
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayList

/**
 * AI-NOTE: Headless, audio-only ExoPlayer that decodes audio AHEAD of main video playback
 * (at 20x-100x real-time via [FastSilentAudioSink]) so Whisper.cpp has exact presentationTimeUs
 * timestamps and pre-buffers 10s-45s of subtitles BEFORE the video reaches them.
 * Works on MP4, MKV, HLS, DASH, YouTube (companionAudioUrl), local files, and custom-header streams.
 */
@OptIn(UnstableApi::class)
class WhisperAheadPrefetcher(
    private val context: Context,
    private val httpClient: OkHttpClient,
    private val getMainPositionMs: () -> Long,
    private val isQueueBusy: () -> Boolean,
    private val getWindowSeconds: () -> Int = { 10 },
    private val getMaxLeadMs: () -> Long = { 90_000L },
    private val onPcmWindowReady: (pcm16kMono: ShortArray, windowStartMs: Long, windowDurationMs: Long) -> Unit,
    private val onEndOfStream: () -> Unit = {},
) {
    private var audioPlayer: ExoPlayer? = null
    private var sink: FastSilentAudioSink? = null
    private var activeVideoId: String? = null

    fun start(video: VideoStream, startPosMs: Long) {
        stop()
        activeVideoId = video.id
        val fastSink = FastSilentAudioSink(
            getMainPositionMs = getMainPositionMs,
            isQueueBusy = isQueueBusy,
            windowSeconds = getWindowSeconds().coerceIn(5, 25),
            getMaxLeadMs = getMaxLeadMs,
            onPcmWindowReady = onPcmWindowReady,
            onEndOfStream = onEndOfStream,
        )
        sink = fastSink

        val factory = object : DefaultRenderersFactory(context.applicationContext) {
            override fun buildVideoRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
                enableDecoderFallback: Boolean,
                eventHandler: Handler,
                eventListener: VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long,
                out: ArrayList<Renderer>,
            ) { /* Audio-only prefetcher: skip video decoding */ }

            override fun buildTextRenderers(
                context: Context,
                output: TextOutput,
                outputLooper: android.os.Looper,
                extensionRendererMode: Int,
                out: ArrayList<Renderer>,
            ) { /* skip */ }

            override fun buildMetadataRenderers(
                context: Context,
                output: MetadataOutput,
                outputLooper: android.os.Looper,
                extensionRendererMode: Int,
                out: ArrayList<Renderer>,
            ) { /* skip */ }

            @Suppress("DEPRECATION")
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = fastSink
        }.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

        val headers = buildMap {
            put("Accept", "*/*")
            putAll(video.headers)
        }
        val okHttpFactory = OkHttpDataSource.Factory(httpClient).setDefaultRequestProperties(headers)
        val tsSafeFactory = TsSyncStrippingDataSource.Factory(upstreamFactory = okHttpFactory)
        val isDemuxedAudio = !video.companionAudioUrl.isNullOrBlank()
        val isLoopback = video.url.startsWith("http://127.0.0.1") || video.url.startsWith("http://localhost")
        val cacheFactory = if (!isDemuxedAudio && !isLoopback) {
            com.substream.browser.data.MediaCacheManager.wrapReadOnlyCacheFactory(context.applicationContext, fallbackFactory = null)
        } else null
        val dataSourceFactory = DefaultDataSource.Factory(context.applicationContext, cacheFactory ?: tsSafeFactory)
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)

        // For demuxed YouTube/CMAF streams, only fetch the lightweight audio-only URL!
        val companionAudioUrl = video.companionAudioUrl
        val mediaItem = if (!companionAudioUrl.isNullOrBlank()) {
            MediaItem.fromUri(companionAudioUrl)
        } else {
            buildPrefetchMediaItem(context.applicationContext.cacheDir, video)
        }

        val player = ExoPlayer.Builder(context.applicationContext, factory).build()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_VIDEO, true)
            .build()
        player.addListener(object : androidx.media3.common.Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val msg = "${error.errorCodeName}: ${error.message?.take(140)}"
                AiTrace.log("WHISPER_PREFETCH_ERR", msg)
                AiTrace.log("WHISPER_ERR", "Audio prefetch failed: $msg")
            }
        })
        player.setMediaSource(mediaSourceFactory.createMediaSource(mediaItem))
        player.prepare()
        if (startPosMs > 0L) player.seekTo(startPosMs)
        player.playWhenReady = true
        audioPlayer = player
        AiTrace.log("WHISPER_PREFETCH", "started @${startPosMs}ms stream=${video.streamType} audioOnly=${!video.companionAudioUrl.isNullOrBlank()}")
    }

    fun seekTo(posMs: Long) {
        val p = audioPlayer ?: return
        sink?.resetWindow(expectSeekDiscontinuity = true)
        p.seekTo(posMs.coerceAtLeast(0L))
        p.playWhenReady = true
        AiTrace.log("WHISPER_PREFETCH", "seek @${posMs}ms")
    }

    fun stop() {
        audioPlayer?.let { p ->
            runCatching { p.stop() }
            runCatching { p.release() }
        }
        audioPlayer = null
        sink = null
        activeVideoId = null
    }

    private fun buildPrefetchMediaItem(cacheDir: File, video: VideoStream): MediaItem {
        val synthetic = video.syntheticPlaylistBody
        val uri = if (!synthetic.isNullOrBlank() && video.streamType == "hls") {
            val f = File(cacheDir, "whisper_hls_${video.id.hashCode()}.m3u8")
            runCatching { f.writeText(synthetic) }.onFailure {
                AiTrace.log("WHISPER_PREFETCH_ERR", "playlist write failed: ${it.message}")
            }
            Uri.fromFile(f)
        } else {
            Uri.parse(video.url)
        }
        val b = MediaItem.Builder().setUri(uri)
        when (video.streamType.lowercase()) {
            "hls" -> b.setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8)
            "dash" -> b.setMimeType(androidx.media3.common.MimeTypes.APPLICATION_MPD)
        }
        return b.build()
    }
}

/**
 * Silent, non-blocking Media3 [AudioSink] that consumes decoded PCM immediately (no AudioTrack
 * wall-clock pacing), downsamples to 16 kHz mono into 10-second windows with exact
 * `presentationTimeUs` timestamps, and applies backpressure when ≥45s ahead of main playback.
 */
@OptIn(UnstableApi::class)
private class FastSilentAudioSink(
    private val getMainPositionMs: () -> Long,
    private val isQueueBusy: () -> Boolean,
    private val windowSeconds: Int,
    private val getMaxLeadMs: () -> Long,
    private val onPcmWindowReady: (pcm16kMono: ShortArray, windowStartMs: Long, windowDurationMs: Long) -> Unit,
    private val onEndOfStream: () -> Unit,
) : AudioSink {

    companion object {
        private const val TARGET_RATE = 16_000
        private const val VAD_BLOCK_SAMPLES = 800 // 50ms at 16 kHz
        private const val VAD_PAUSE_BLOCKS = 3    // 150ms natural speech pause
    }

    private val windowSamples = TARGET_RATE * windowSeconds.coerceIn(5, 25)
    private val minSnapSamples = (windowSamples * 0.55).toInt().coerceIn(TARGET_RATE * 3, windowSamples)
    private var listener: AudioSink.Listener? = null
    private var sampleRate = 44_100
    private var channelCount = 2
    private var encoding = C.ENCODING_PCM_16BIT
    private var playbackParams = PlaybackParameters.DEFAULT
    private var audioAttributes = AudioAttributes.DEFAULT
    private var skipSilence = false
    private var ended = false
    private var streamOffsetUs = 0L
    private var currentPosUs = AudioSink.CURRENT_POSITION_NOT_SET
    @Volatile private var awaitingSeekDiscontinuity = false

    private val ringBuffer = ShortArray(windowSamples)
    private val frameRmsScratch = FloatArray((TARGET_RATE * 2) / 512 + 1)
    private val frameSortScratch = FloatArray((TARGET_RATE * 2) / 512 + 1)
    private var ringPos = 0
    private var vadSumSq = 0.0
    private var vadCount = 0
    private var quietBlocks = 0
    private var windowStartMs = -1L
    private var resamplePhase = 0.0
    private var loggedFirstBuffer = false
    private var loggedFirstWindow = false
    private var pausedForLead = false

    fun resetWindow(expectSeekDiscontinuity: Boolean = false) {
        ringPos = 0
        vadSumSq = 0.0
        vadCount = 0
        quietBlocks = 0
        windowStartMs = -1L
        resamplePhase = 0.0
        ended = false
        pausedForLead = false
        awaitingSeekDiscontinuity = expectSeekDiscontinuity
    }

    override fun setListener(listener: AudioSink.Listener) { this.listener = listener }

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) {
        streamOffsetUs = outputStreamOffsetUs
    }

    override fun supportsFormat(format: Format): Boolean =
        format.pcmEncoding == C.ENCODING_PCM_16BIT || format.pcmEncoding == C.ENCODING_PCM_FLOAT

    override fun getFormatSupport(format: Format): Int =
        if (supportsFormat(format)) AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY else AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long = currentPosUs

    @Deprecated("Deprecated in Media3 1.11")
    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        sampleRate = inputFormat.sampleRate.coerceAtLeast(8_000)
        channelCount = inputFormat.channelCount.coerceAtLeast(1)
        encoding = inputFormat.pcmEncoding
        resetWindow()
        AiTrace.log("WHISPER_PREFETCH", "sink configured ${sampleRate}Hz ch=$channelCount enc=$encoding win=${windowSeconds}s")
    }

    override fun play() {}
    override fun pause() {}
    override fun handleDiscontinuity() { resetWindow(expectSeekDiscontinuity = false) }

    // AI-NOTE: Do NOT gate on `playing` here! Media3 calls handleBuffer during STATE_BUFFERING
    // pre-roll BEFORE calling play(); returning false there deadlocks ExoPlayer in STATE_BUFFERING.
    // Also subtract `streamOffsetUs` (Media3 adds 1_000_000_000_000 us renderer offset!).
    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        if (awaitingSeekDiscontinuity) {
            buffer.position(buffer.limit())
            return true
        }
        val ptsMs = ((presentationTimeUs - streamOffsetUs) / 1000L).coerceAtLeast(0L)
        if (!loggedFirstBuffer) {
            loggedFirstBuffer = true
            AiTrace.log("WHISPER_PREFETCH", "first buffer pts=${ptsMs}ms (raw=${presentationTimeUs / 1000L}ms off=${streamOffsetUs / 1000L}ms)")
        }
        // Backpressure with 20s hysteresis: pause at >= maxLead, stay paused until lead drops by 20s
        val maxLeadMs = getMaxLeadMs()
        val leadMs = ptsMs - getMainPositionMs()
        val resumeThresholdMs = (maxLeadMs - (maxLeadMs * 0.30).toLong().coerceIn(5_000L, 25_000L)).coerceAtLeast(maxLeadMs / 2L)
        val shouldPauseForLead = if (pausedForLead) leadMs > resumeThresholdMs else leadMs > maxLeadMs
        if (isQueueBusy() || shouldPauseForLead) {
            if (shouldPauseForLead && !pausedForLead) {
                pausedForLead = true
                AiTrace.log("WHISPER_PREFETCH", "paused at lead=${leadMs / 1000}s")
            }
            return false
        }
        if (pausedForLead) {
            pausedForLead = false
            AiTrace.log("WHISPER_PREFETCH", "resumed @${ptsMs}ms (lead=${leadMs / 1000}s)")
        }

        val isFloat = encoding == C.ENCODING_PCM_FLOAT
        val bytesPerSample = if (isFloat) 4 else 2
        val frameBytes = channelCount * bytesPerSample
        val totalFrames = buffer.remaining() / frameBytes
        if (totalFrames > 0) {
            val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            val basePos = dup.position()
            val step = sampleRate.toDouble() / TARGET_RATE.toDouble()
            if (windowStartMs < 0L) windowStartMs = ptsMs

            var frameIdx = resamplePhase
            while (frameIdx < totalFrames) {
                val f = frameIdx.toInt()
                val offset = basePos + f * frameBytes
                val monoSample = if (isFloat) {
                    var sum = 0f
                    for (ch in 0 until channelCount) sum += dup.getFloat(offset + ch * 4)
                    ((sum / channelCount).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                } else {
                    var sum = 0
                    for (ch in 0 until channelCount) sum += dup.getShort(offset + ch * 2).toInt()
                    (sum / channelCount).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
                ringBuffer[ringPos++] = monoSample
                vadCount++
                var snappedPause = false
                if (ringPos >= minSnapSamples && vadCount >= VAD_BLOCK_SAMPLES * VAD_PAUSE_BLOCKS) {
                    vadCount = 0
                    val tailLen = minOf(ringPos, TARGET_RATE * 2)
                    val base = ringPos - tailLen
                    val frameSize = 512
                    val frames = tailLen / frameSize
                    if (frames >= 6) {
                        val rmsScratch = frameRmsScratch
                        for (fi in 0 until frames) {
                            var sumSq = 0.0
                            val off = base + fi * frameSize
                            for (k in 0 until frameSize) {
                                val s = ringBuffer[off + k].toDouble() / 32768.0
                                sumSq += s * s
                            }
                            rmsScratch[fi] = kotlin.math.sqrt(sumSq / frameSize).toFloat()
                        }
                        System.arraycopy(rmsScratch, 0, frameSortScratch, 0, frames)
                        java.util.Arrays.sort(frameSortScratch, 0, frames)
                        val fl = frameSortScratch[(frames * 0.15).toInt().coerceIn(0, frames - 1)]
                        val th = (fl + 0.25f * (frameSortScratch[frames - 1] - fl)).coerceIn(0.01f, 0.25f)
                        var quietTail = true
                        for (fi in (frames - 5) until frames) {
                            if (rmsScratch[fi] > th) { quietTail = false; break }
                        }
                        snappedPause = quietTail
                    }
                }
                if (ringPos >= windowSamples || snappedPause) {
                    val copy = ringBuffer.copyOf(ringPos)
                    val durMs = (ringPos.toLong() * 1000L) / TARGET_RATE.toLong()
                    val startMs = windowStartMs
                    ringPos = 0
                    quietBlocks = 0
                    vadSumSq = 0.0
                    vadCount = 0
                    val emittedFrameOffsetMs = ((f.toDouble() / sampleRate.toDouble()) * 1000.0).toLong()
                    windowStartMs = ptsMs + emittedFrameOffsetMs
                    if (!loggedFirstWindow) {
                        loggedFirstWindow = true
                        AiTrace.log("WHISPER_PREFETCH", "first ${durMs / 1000}s window (snap=$snappedPause) @${startMs}ms (main=${getMainPositionMs()}ms)")
                    }
                    onPcmWindowReady(copy, startMs, durMs)
                }
                frameIdx += step
            }
            resamplePhase = frameIdx - totalFrames
            val durationUs = (totalFrames.toLong() * 1_000_000L) / sampleRate.toLong()
            currentPosUs = presentationTimeUs + durationUs
        }

        buffer.position(buffer.limit())
        return true
    }

    override fun playToEndOfStream() {
        if (ringPos >= TARGET_RATE) {
            val copy = ringBuffer.copyOf(ringPos)
            val durMs = (ringPos.toLong() * 1000L) / TARGET_RATE.toLong()
            val startMs = windowStartMs.coerceAtLeast(0L)
            ringPos = 0
            onPcmWindowReady(copy, startMs, durMs)
        }
        ended = true
        onEndOfStream()
    }

    override fun isEnded(): Boolean = ended
    override fun hasPendingData(): Boolean = false
    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) { playbackParams = playbackParameters }
    override fun getPlaybackParameters(): PlaybackParameters = playbackParams
    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) { skipSilence = skipSilenceEnabled }
    override fun getSkipSilenceEnabled(): Boolean = skipSilence
    override fun setAudioAttributes(audioAttributes: AudioAttributes) { this.audioAttributes = audioAttributes }
    override fun getAudioAttributes(): AudioAttributes = audioAttributes
    override fun setAudioSessionId(audioSessionId: Int) {}
    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) {}
    override fun setPreferredDevice(audioDeviceInfo: AudioDeviceInfo?) {}
    override fun getAudioTrackBufferSizeUs(): Long = 0L
    override fun enableTunnelingV21() {}
    override fun disableTunneling() {}
    override fun setVolume(volume: Float) {}

    override fun flush() {
        resetWindow()
        currentPosUs = AudioSink.CURRENT_POSITION_NOT_SET
    }

    override fun reset() {
        flush()
    }
}
