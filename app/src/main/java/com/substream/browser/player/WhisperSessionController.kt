package com.substream.browser.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import com.substream.browser.data.TranslationEngineMode
import com.substream.browser.model.AiTrace
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.VideoStream
import com.substream.browser.subtitle.KeylessGoogleTranslator
import com.substream.browser.subtitle.SubtitleCleaner
import com.substream.browser.subtitle.WhisperSubtitleCache
import com.substream.browser.subtitle.WhisperSubtitleEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File

/**
 * AI-NOTE: Unified coordinator for Video + Whisper ASR + Translation pipeline.
 * - Restores cached Whisper cues from [WhisperSubtitleCache] so rewind/reopen is instant.
 * - Measures real Whisper RTF (`processingMs / chunkMs`) and adapts pre-buffer cushion (10s-25s).
 * - Pipes Whisper batches into a sequential translation queue honoring [TranslationEngineMode].
 * - Exposes [pipelineStatus] for [PipelineStatusBar] and [playAnyway] user override.
 */
class WhisperSessionController(
    context: Context,
    httpClient: OkHttpClient,
    private val playerEngine: PlayerEngine,
    private val exoPlayer: ExoPlayer,
    private val whisperEngine: WhisperSubtitleEngine,
    private val translator: KeylessGoogleTranslator,
    private val scope: CoroutineScope,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val subtitleCache = WhisperSubtitleCache(File(context.applicationContext.filesDir, "whisper_cache"))

    private val _pipelineStatus = MutableStateFlow(PipelineStatus())
    val pipelineStatus: StateFlow<PipelineStatus> = _pipelineStatus.asStateFlow()

    private var active = false
    private var activeVideoKey = ""
    private var activeLangCode = "ar"
    private var coveredStartMs = 0L
    private var coveredEndMs = 0L
    private var translatedEndMs = 0L
    private var measuredRtf = 0f
    private var targetCushionMs = 10_000L
    private var resumeWhenReady = false
    private var waitingForBuffer = false
    private var onStatusCallback: ((String) -> Unit)? = null
    private var lastObservedPosMs = -1L
    private var lastSeekJumpMs = 0L
    private var translateQueue: Channel<List<SubtitleCue>>? = null
    private var translateJob: Job? = null

    private val prefetcher = WhisperAheadPrefetcher(
        context = context,
        httpClient = httpClient,
        getMainPositionMs = { playerEngine.snapshot.value.currentPosMs },
        isQueueBusy = { whisperEngine.pendingCount.get() >= 2 },
        getWindowSeconds = { whisperEngine.tuningConfig().whisperWindowSec },
        getMaxLeadMs = { whisperEngine.tuningConfig().whisperMaxLeadSec * 1000L },
        onPcmWindowReady = { pcm, startMs, durMs ->
            whisperEngine.enqueueAudioWindow(pcm, startMs, durMs)
        },
        onEndOfStream = {
            val myGen = seekGen.get()
            mainHandler.post {
                if (active && seekGen.get() == myGen) finishBufferingAndResume("Whisper finished buffering video")
            }
        },
    )

    private val seekGen = java.util.concurrent.atomic.AtomicLong(0)

    fun start(
        video: VideoStream?,
        targetLangCode: String,
        engineMode: TranslationEngineMode = TranslationEngineMode.AUTO_FALLBACK,
        glossary: Map<String, String> = emptyMap(),
        onStatus: (String) -> Unit,
    ) {
        stop()
        val myGen = seekGen.incrementAndGet()
        if (video == null) {
            onStatus("Load a video first to generate Whisper subtitles.")
            return
        }
        active = true
        activeVideoKey = video.url
        activeLangCode = targetLangCode
        onStatusCallback = onStatus
        val startPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
        lastObservedPosMs = startPosMs
        measuredRtf = 0f
        targetCushionMs = whisperEngine.tuningConfig().whisperPreBufferSec * 1000L

        // 1. Restore cached Whisper cues from disk if available (instant rewind / reopen!)
        val cached = subtitleCache.load(activeVideoKey, targetLangCode)
        val prefetchStartMs = if (cached != null && cached.coveredEndMs > startPosMs) {
            playerEngine.updateCues(cached.cues)
            coveredStartMs = 0L
            coveredEndMs = cached.coveredEndMs
            translatedEndMs = cached.coveredEndMs
            AiTrace.log("WHISPER_CACHE", "restored ${cached.cues.size} cues up to ${cached.coveredEndMs}ms")
            cached.coveredEndMs
        } else {
            coveredStartMs = startPosMs
            coveredEndMs = startPosMs
            translatedEndMs = startPosMs
            startPosMs
        }

        val alreadyBuffered = coveredEndMs >= startPosMs + targetCushionMs
        resumeWhenReady = exoPlayer.isPlaying || exoPlayer.playWhenReady
        waitingForBuffer = !alreadyBuffered
        if (waitingForBuffer && exoPlayer.isPlaying) exoPlayer.pause()
        onStatus(
            if (alreadyBuffered) "Whisper cache loaded (+${(coveredEndMs - startPosMs) / 1000}s ahead)"
            else "Buffering Whisper subtitles ahead (0s / ${targetCushionMs / 1000}s)...",
        )

        playerEngine.setWhisperAudioTapEnabled(false)

        // 2. Start sequential translation queue honoring user's selected engine (Online / ML Kit / Local LLM)
        val queue = Channel<List<SubtitleCue>>(Channel.UNLIMITED)
        translateQueue = queue
        translateJob = scope.launch {
            for (firstBatch in queue) {
                if (!active) break
                val batchGen = seekGen.get()
                val batch = firstBatch.toMutableList()
                while (batch.size < 8) {
                    val extra = queue.tryReceive().getOrNull() ?: break
                    batch.addAll(extra)
                }
                if (batch.size > firstBatch.size) {
                    AiTrace.log("WHISPER_CATCHUP", "merged ${batch.size} cues")
                }
                val curPos = playerEngine.snapshot.value.currentPosMs
                val batchEnd = batch.maxOfOrNull { it.endMs } ?: 0L
                val isUrgentCatchup = engineMode == TranslationEngineMode.LOCAL_LLM_LITERT &&
                    batchEnd > 0L && batchEnd < curPos + 2_000L
                val effectiveMode = if (isUrgentCatchup) TranslationEngineMode.OFFLINE_MLKIT else engineMode
                if (isUrgentCatchup) {
                    AiTrace.log("WHISPER_CATCHUP", "urgent spill ${batch.size} cues -> ML Kit")
                }

                val translatedBatch = runCatching {
                    translator.translateCues(
                        cues = batch,
                        targetLang = targetLangCode,
                        sourceLang = "auto",
                        glossary = glossary,
                        engineMode = effectiveMode,
                    )
                }.getOrElse { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    AiTrace.log("WHISPER_TR_ERR", "${e.javaClass.simpleName}: ${e.message?.take(120)}")
                    batch.map { c ->
                        val tr = runCatching { translator.translateSingleLine(c.text, targetLangCode) }
                            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                            .getOrNull()
                        c.copy(translatedText = tr?.let { SubtitleCleaner.balanceLines(it) })
                    }
                }
                if (!active || seekGen.get() != batchGen) continue
                val existing = playerEngine.snapshot.value.cues
                val minNewStart = translatedBatch.minOfOrNull { it.startMs } ?: Long.MAX_VALUE
                val maxNewEnd = translatedBatch.maxOfOrNull { it.endMs } ?: Long.MIN_VALUE
                val filteredExisting = existing.filter { old ->
                    old.endMs <= minNewStart + 150L || old.startMs >= maxNewEnd - 150L
                }
                val dedupedBatch = translatedBatch.let { list ->
                    val prevText = filteredExisting.lastOrNull()?.text ?: return@let list
                    val first = list.firstOrNull() ?: return@let list
                    val trimmed = com.substream.browser.subtitle.WhisperCueDeduplicator.trimLeadingOverlap(prevText, first.text)
                    if (trimmed.isBlank()) list.drop(1)
                    else if (trimmed != first.text) listOf(first.copy(text = trimmed)) + list.drop(1)
                    else list
                }
                val merged = (filteredExisting + dedupedBatch)
                    .sortedBy { it.startMs }
                    .mapIndexed { idx, c -> c.copy(index = idx) }
                playerEngine.updateCues(merged)
                val maxEnd = translatedBatch.maxOfOrNull { it.endMs } ?: translatedEndMs
                if (maxEnd > translatedEndMs) translatedEndMs = maxEnd
                subtitleCache.save(activeVideoKey, activeLangCode, merged, translatedEndMs)
                publishMetrics()
            }
        }

        whisperEngine.start(
            onCues = { newCues -> queue.trySend(newCues) },
            onStatus = { st -> mainHandler.post { if (active && seekGen.get() == myGen) onStatus(st) } },
            onWindowDone = { windowEndMs, processingMs, durationMs ->
                val doneGen = seekGen.get()
                mainHandler.post {
                    if (!active || seekGen.get() != doneGen) return@post
                    if (processingMs > 0L && durationMs > 0L) {
                        val sampleRtf = processingMs.toFloat() / durationMs.toFloat()
                        measuredRtf = if (measuredRtf == 0f) sampleRtf else (measuredRtf * 0.6f + sampleRtf * 0.4f)
                        val userPreBufMs = whisperEngine.tuningConfig().whisperPreBufferSec * 1000L
                        targetCushionMs = maxOf(userPreBufMs, PipelineMath.recommendedCushionMs(measuredRtf))
                    }
                    if (windowEndMs > coveredEndMs) coveredEndMs = windowEndMs
                    if (playerEngine.snapshot.value.cues.isEmpty()) translatedEndMs = coveredEndMs
                    val curPos = playerEngine.snapshot.value.currentPosMs
                    val aheadSec = ((coveredEndMs - curPos) / 1000L).coerceAtLeast(0L)
                    if (waitingForBuffer) {
                        if (coveredEndMs >= curPos + targetCushionMs) {
                            finishBufferingAndResume("Whisper synced (+${aheadSec}s ahead)")
                        } else {
                            onStatus("Buffering Whisper (+${aheadSec}s / ${targetCushionMs / 1000}s)...")
                        }
                    } else {
                        onStatus("Whisper synced (+${aheadSec}s ahead)")
                    }
                    publishMetrics()
                }
            },
        )
        prefetcher.start(video, prefetchStartMs)
        publishMetrics()
    }

    fun isWaitingForBuffer(): Boolean = waitingForBuffer

    fun cancelAutoResume() {
        resumeWhenReady = false
    }

    /** User tapped "Play anyway" during initial pre-buffer pause. */
    fun playAnyway() {
        if (!active) return
        waitingForBuffer = false
        exoPlayer.play()
        onStatusCallback?.invoke("Playing while Whisper buffers in background...")
        publishMetrics()
    }

    /** Called as playback advances; updates buffer watermarks and handles >4s user seeks. */
    fun onPositionTick(currentPosMs: Long): Boolean {
        if (!active) return false
        val prev = lastObservedPosMs
        publishMetrics()
        if (prev < 0L) {
            lastObservedPosMs = currentPosMs
            return false
        }
        val delta = kotlin.math.abs(currentPosMs - prev)
        val now = System.currentTimeMillis()
        if (delta > 4000L && now - lastSeekJumpMs < 1500L) return false
        lastObservedPosMs = currentPosMs
        if (delta <= 4000L) return false
        if (currentPosMs < coveredStartMs - 2500L || currentPosMs > coveredEndMs + 2500L) {
            seekGen.incrementAndGet()
            while (translateQueue?.tryReceive()?.isSuccess == true) {}
            lastSeekJumpMs = now
            coveredStartMs = currentPosMs
            coveredEndMs = currentPosMs
            translatedEndMs = currentPosMs
            whisperEngine.clearPending()
            prefetcher.seekTo(currentPosMs)
            resumeWhenReady = exoPlayer.isPlaying || exoPlayer.playWhenReady
            waitingForBuffer = true
            if (exoPlayer.isPlaying) exoPlayer.pause()
            onStatusCallback?.invoke("Buffering Whisper subtitles at ${currentPosMs / 1000}s...")
            AiTrace.log("WHISPER_PREFETCH", "re-buffering after seek @${currentPosMs}ms")
            publishMetrics()
            return true
        }
        return false
    }

    private fun finishBufferingAndResume(status: String) {
        if (!waitingForBuffer) return
        waitingForBuffer = false
        onStatusCallback?.invoke(status)
        if (resumeWhenReady && active) exoPlayer.play()
        publishMetrics()
    }

    private fun publishMetrics() {
        val snap = playerEngine.snapshot.value
        val cur = snap.currentPosMs
        val vidAhead = snap.bufferedAheadMs.coerceAtLeast(0L)
        val asrAhead = (coveredEndMs - cur).coerceAtLeast(0L)
        val trAhead = (translatedEndMs - cur).coerceAtLeast(0L)
        _pipelineStatus.value = PipelineStatus(
            active = active,
            videoAheadMs = vidAhead,
            whisperAheadMs = asrAhead,
            translatedAheadMs = trAhead,
            whisperRtf = measuredRtf,
            targetCushionMs = targetCushionMs,
            waitingForBuffer = waitingForBuffer,
            cachedCueCount = snap.cues.size,
            bottleneck = PipelineMath.computeBottleneck(vidAhead, true, asrAhead, true, trAhead),
        )
    }

    fun stop() {
        seekGen.incrementAndGet()
        active = false
        waitingForBuffer = false
        resumeWhenReady = false
        onStatusCallback = null
        translateJob?.cancel()
        translateJob = null
        translateQueue?.close()
        translateQueue = null
        prefetcher.stop()
        whisperEngine.stop()
        _pipelineStatus.value = PipelineStatus(active = false)
    }
}
