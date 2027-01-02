package com.substream.browser.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import com.substream.browser.ai.SubtitleAudioMode
import com.substream.browser.data.TranslationEngineMode
import com.substream.browser.model.AiTrace
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.TargetLanguage
import com.substream.browser.model.VideoStream
import com.substream.browser.subtitle.DirectAudioProEngine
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
 * AI-NOTE: Unified coordinator for Video + Audio AI (Direct Audio Pro OR Two-Stage Whisper + Translation).
 * - Restores cached cues from [WhisperSubtitleCache] so rewind/reopen is instant.
 * - Routes to [DirectAudioProEngine] (Gemma 4 single-pass SRC:/TR:/[SKIP]) when selected and a .litertlm model is downloaded;
 *   falls back cleanly to [WhisperSubtitleEngine] + [KeylessGoogleTranslator] otherwise.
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
    private val directAudioPro: DirectAudioProEngine? = null,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val subtitleCache = WhisperSubtitleCache(File(context.applicationContext.filesDir, "whisper_cache"))

    private val _pipelineStatus = MutableStateFlow(PipelineStatus())
    val pipelineStatus: StateFlow<PipelineStatus> = _pipelineStatus.asStateFlow()

    private val coveredIntervals = CoveredIntervals()
    private var activeIntervalsKey = ""
    private var active = false
    private var useDirectAudio = false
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
    @Volatile private var thermalSleeping = false
    private val powerMgr = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
    private val activityMgr = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
    @Volatile private var lastHeadroomPollMs = 0L
    @Volatile private var cachedHeadroom = 0.3f
    @Volatile private var cachedSlopePerSec = 0.0
    @Volatile private var cachedThermalStatus = 0
    @Volatile private var cachedAvailRamMb = 1024L
    @Volatile private var cachedLowMem = false
    @Volatile private var lastWindowSec = 6.5
    @Volatile private var lastInferMs = 2_500L
    @Volatile private var lastThermalTier = ThermalTier.COOL
    private val thermalThresholds: ThermalGovernor.ThermalThresholds by lazy {
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            runCatching {
                val map = powerMgr?.thermalHeadroomThresholds
                ThermalGovernor.ThermalThresholds(
                    light = map?.get(android.os.PowerManager.THERMAL_STATUS_LIGHT) ?: 0.85f,
                    moderate = map?.get(android.os.PowerManager.THERMAL_STATUS_MODERATE) ?: 0.95f,
                    severe = map?.get(android.os.PowerManager.THERMAL_STATUS_SEVERE) ?: 1.00f,
                )
            }.getOrDefault(ThermalGovernor.ThermalThresholds())
        } else {
            ThermalGovernor.ThermalThresholds()
        }
    }

    private fun evaluateThermalPolicy(): ThermalPolicy {
        val now = android.os.SystemClock.elapsedRealtime()
        val dtSec = (now - lastHeadroomPollMs) / 1000.0
        if (lastHeadroomPollMs == 0L || dtSec >= 15.0) {
            val prevHr = cachedHeadroom
            val prevPoll = lastHeadroomPollMs
            lastHeadroomPollMs = now
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                cachedThermalStatus = runCatching { powerMgr?.currentThermalStatus ?: 0 }.getOrDefault(0)
                val hr = runCatching { powerMgr?.getThermalHeadroom(30) ?: Float.NaN }.getOrDefault(Float.NaN)
                if (hr.isFinite() && hr >= 0f) {
                    if (prevPoll > 0L && dtSec > 1.0) {
                        cachedSlopePerSec = ((hr - prevHr).toDouble() / dtSec).coerceIn(-0.1, 0.1)
                    }
                    cachedHeadroom = hr
                }
            }
            activityMgr?.let { am ->
                val mi = android.app.ActivityManager.MemoryInfo()
                am.getMemoryInfo(mi)
                cachedAvailRamMb = mi.availMem / (1024L * 1024L)
                cachedLowMem = mi.lowMemory
            }
        }
        val policy = ThermalGovernor.evaluateCalibrated(
            thermalHeadroom = cachedHeadroom,
            thermalStatusCode = cachedThermalStatus,
            thresholds = thermalThresholds,
            measuredRtf = measuredRtf.toDouble(),
            previousTier = lastThermalTier,
            isPaused = !playerEngine.snapshot.value.isPlaying,
            lastInferMs = lastInferMs,
            windowSec = lastWindowSec,
            headroomSlopePerSec = cachedSlopePerSec,
            availRamMb = cachedAvailRamMb,
            lowMemory = cachedLowMem,
            maxBufferLeadSec = whisperEngine.tuningConfig().whisperMaxLeadSec.toDouble(),
        )
        lastThermalTier = policy.tier
        return policy
    }

    private val prefetcher = WhisperAheadPrefetcher(
        context = context,
        httpClient = httpClient,
        getMainPositionMs = { playerEngine.snapshot.value.currentPosMs },
        isQueueBusy = {
            val maxPending = ThermalGovernor.maxPendingQueueDepth(cachedAvailRamMb, cachedLowMem, measuredRtf.toDouble())
            val queueFull = if (useDirectAudio && directAudioPro != null) directAudioPro.pendingCount.get() >= maxPending
            else whisperEngine.pendingCount.get() >= maxPending
            val snap = playerEngine.snapshot.value
            val playSec = snap.currentPosMs / 1000.0
            val netSec = (snap.currentPosMs + snap.bufferedAheadMs) / 1000.0
            val policy = evaluateThermalPolicy()
            val maxLeadSec = minOf(whisperEngine.tuningConfig().whisperMaxLeadSec.toDouble(), policy.lookaheadCeilingSec)
            val ceilingSec = ThermalGovernor.targetSubtitleCeilingSec(playSec, maxOf(netSec, playSec + maxLeadSec), maxLeadSec)
            val sleepNow = ThermalGovernor.shouldSleep(coveredEndMs / 1000.0, ceilingSec, thermalSleeping, playSec, minOf(policy.sleepResumeFloorSec, maxLeadSec))
            if (sleepNow != thermalSleeping) {
                thermalSleeping = sleepNow
                if (sleepNow) {
                    AiTrace.audioAiThermalSleeps.incrementAndGet()
                    AiTrace.recordEvent("AUDIO", "THERMAL_SLEEP", kv = "lead=${((coveredEndMs - snap.currentPosMs) / 1000L)}s,ceil=${policy.lookaheadCeilingSec.toInt()}s,floor=${policy.sleepResumeFloorSec.toInt()}s,tier=${policy.tier.name}")
                }
            }
            queueFull || sleepNow
        },
        getWindowSeconds = { whisperEngine.tuningConfig().whisperWindowSec },
        getMaxLeadMs = { whisperEngine.tuningConfig().whisperMaxLeadSec * 1000L },
        onPcmWindowReady = { pcm, startMs, durMs ->
            if (useDirectAudio && directAudioPro != null) directAudioPro.enqueueAudioWindow(pcm, startMs, durMs)
            else whisperEngine.enqueueAudioWindow(pcm, startMs, durMs)
        },
        onEndOfStream = {
            val myGen = seekGen.get()
            mainHandler.post {
                val label = if (useDirectAudio) "Direct Audio Pro" else "Whisper"
                if (active && seekGen.get() == myGen) finishBufferingAndResume("$label finished buffering video")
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
        val tuning = whisperEngine.tuningConfig()
        useDirectAudio = tuning.subtitleAudioMode == SubtitleAudioMode.DIRECT_AUDIO_PRO &&
            directAudioPro?.isModelAvailable() == true
        val modeLabel = if (useDirectAudio) "Direct Audio Pro" else "Whisper"
        val intervalsKey = "${CoveredIntervals.canonicalMediaKey(video.url, exoPlayer.duration.coerceAtLeast(0L))}|${targetLangCode.trim().lowercase()}|${if (useDirectAudio) "DAP" else "WHISPER"}"
        if (intervalsKey != activeIntervalsKey) {
            coveredIntervals.clear()
            activeIntervalsKey = intervalsKey
        }
        activeVideoKey = video.url
        activeLangCode = targetLangCode
        onStatusCallback = onStatus
        val startPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
        lastObservedPosMs = startPosMs
        measuredRtf = 0f
        targetCushionMs = tuning.whisperPreBufferSec * 1000L

        // 1. Restore cached cues from disk ONLY if translatedLang matches targetLang AND translated cues exist
        val cached = subtitleCache.load(activeVideoKey, targetLangCode)
        val normLang = targetLangCode.trim().lowercase()
        val translatedCount = cached?.cues?.count { !it.translatedText.isNullOrBlank() } ?: 0
        val cacheValid = cached != null &&
            cached.coveredEndMs > startPosMs &&
            cached.translatedLang == normLang &&
            translatedCount > 0
        val prefetchStartMs = if (cacheValid) {
            playerEngine.updateCues(cached.cues)
            cached.cues.filter { !it.translatedText.isNullOrBlank() }.take(40).forEach { c ->
                AiTrace.recordAiSubtitleQa(c.startMs, c.endMs, c.text, c.translatedText.orEmpty())
            }
            coveredStartMs = 0L
            coveredEndMs = cached.coveredEndMs
            translatedEndMs = cached.coveredEndMs
            coveredIntervals.markCovered(0L, cached.coveredEndMs)
            AiTrace.log("WHISPER_CACHE", "restored ${cached.cues.size} cues (translated=$translatedCount/${cached.cues.size}) up to ${cached.coveredEndMs}ms lang=${cached.translatedLang}")
            coveredIntervals.contiguousEndFrom(startPosMs)
        } else {
            if (cached != null) {
                AiTrace.log("WHISPER_CACHE", "invalidated legacy/untranslated cache (lang=${cached.translatedLang ?: "legacy"}, target=$normLang, translated=$translatedCount/${cached.cues.size}) -> starting live @$startPosMs ms")
            }
            coveredStartMs = startPosMs
            coveredEndMs = startPosMs
            translatedEndMs = startPosMs
            startPosMs
        }

        val alreadyBuffered = coveredEndMs >= startPosMs + targetCushionMs
        resumeWhenReady = exoPlayer.isPlaying || exoPlayer.playWhenReady
        waitingForBuffer = tuning.zeroStallWaitOnce && !alreadyBuffered
        if (waitingForBuffer && exoPlayer.isPlaying) exoPlayer.pause()
        onStatus(
            when {
                alreadyBuffered -> "$modeLabel ready (cached +${(coveredEndMs - startPosMs) / 1000}s ahead)"
                !tuning.zeroStallWaitOnce -> "Playing while $modeLabel buffers in background..."
                else -> "Buffering $modeLabel subtitles ahead (0s / ${targetCushionMs / 1000}s)..."
            },
        )

        fun onWindowDone(windowEndMs: Long, processingMs: Long, durationMs: Long) {
            val doneGen = seekGen.get()
            mainHandler.post {
                if (!active || seekGen.get() != doneGen) return@post
                if (processingMs != 0L && durationMs > 0L) {
                    coveredIntervals.markCovered((windowEndMs - durationMs).coerceAtLeast(0L), windowEndMs)
                }
                if (processingMs > 0L && durationMs > 0L) {
                    lastWindowSec = durationMs / 1000.0
                    lastInferMs = processingMs
                    val sampleRtf = processingMs.toFloat() / durationMs.toFloat()
                    measuredRtf = if (measuredRtf == 0f) sampleRtf else (measuredRtf * 0.6f + sampleRtf * 0.4f)
                    val userPreBufMs = whisperEngine.tuningConfig().whisperPreBufferSec * 1000L
                    targetCushionMs = maxOf(userPreBufMs, PipelineMath.recommendedCushionMs(measuredRtf))
                }
                if (windowEndMs > coveredEndMs) coveredEndMs = windowEndMs
                if (useDirectAudio && windowEndMs > translatedEndMs) translatedEndMs = windowEndMs
                if (playerEngine.snapshot.value.cues.isEmpty()) translatedEndMs = coveredEndMs
                val curPos = playerEngine.snapshot.value.currentPosMs
                val aheadSec = ((coveredEndMs - curPos) / 1000L).coerceAtLeast(0L)
                if (waitingForBuffer) {
                    if (coveredEndMs >= curPos + targetCushionMs) {
                        finishBufferingAndResume("$modeLabel synced (+${aheadSec}s ahead)")
                    } else {
                        onStatus("Buffering $modeLabel (+${aheadSec}s / ${targetCushionMs / 1000}s)...")
                    }
                } else {
                    onStatus("$modeLabel synced (+${aheadSec}s ahead)")
                }
                publishMetrics()
            }
        }

        if (useDirectAudio && directAudioPro != null) {
            val langDisplay = TargetLanguage.supported.firstOrNull { it.code == targetLangCode }?.displayName ?: targetLangCode
            AiTrace.log("AUDIO_MODE", "Direct Audio Pro active (lang=$langDisplay)")
            directAudioPro.start(
                langDisplayName = langDisplay,
                onCues = { newCues ->
                    val batchGen = seekGen.get()
                    mainHandler.post {
                        if (!active || seekGen.get() != batchGen) return@post
                        mergeAndCacheCues(newCues)
                    }
                },
                onStatus = { st -> mainHandler.post { if (active && seekGen.get() == myGen) onStatus(st) } },
                onWindowDone = ::onWindowDone,
            )
        } else {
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
                    mergeAndCacheCues(translatedBatch)
                }
            }

            whisperEngine.start(
                onCues = { newCues -> queue.trySend(newCues) },
                onStatus = { st -> mainHandler.post { if (active && seekGen.get() == myGen) onStatus(st) } },
                onWindowDone = ::onWindowDone,
            )
        }
        prefetcher.start(video, prefetchStartMs)
        publishMetrics()
    }

    private fun mergeAndCacheCues(newBatch: List<SubtitleCue>) {
        if (newBatch.isEmpty()) return
        val existing = playerEngine.snapshot.value.cues
        val minNewStart = newBatch.minOfOrNull { it.startMs } ?: Long.MAX_VALUE
        val maxNewEnd = newBatch.maxOfOrNull { it.endMs } ?: Long.MIN_VALUE
        val filteredExisting = existing.filter { old ->
            old.endMs <= minNewStart + 150L || old.startMs >= maxNewEnd - 150L
        }
        val dedupedBatch = newBatch.let { list ->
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
        val maxEnd = newBatch.maxOfOrNull { it.endMs } ?: translatedEndMs
        if (maxEnd > translatedEndMs) translatedEndMs = maxEnd
        if (minNewStart < maxNewEnd) coveredIntervals.markCovered(minNewStart, maxNewEnd)
        subtitleCache.save(activeVideoKey, activeLangCode, merged, translatedEndMs)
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
        val label = if (useDirectAudio) "Direct Audio Pro" else "Whisper"
        onStatusCallback?.invoke("Playing while $label buffers in background...")
        publishMetrics()
    }

    /** Called as playback advances; updates buffer watermarks and handles >4s user seeks. */
    fun onPositionTick(currentPosMs: Long): Boolean {
        if (!active) return false
        if (thermalSleeping) {
            val leadSec = ((coveredEndMs - currentPosMs) / 1000.0).coerceAtLeast(0.0)
            val policy = evaluateThermalPolicy()
            val effectiveCeiling = minOf(whisperEngine.tuningConfig().whisperMaxLeadSec.toDouble(), policy.lookaheadCeilingSec)
            if (leadSec <= maxOf(15.0, effectiveCeiling * 0.65)) {
                thermalSleeping = false
                AiTrace.recordEvent("AUDIO", "THERMAL_WAKE", kv = "lead=${leadSec.toInt()}s,ceil=${effectiveCeiling.toInt()}s")
            }
        }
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
        if (coveredIntervals.isCovered(currentPosMs)) {
            AiTrace.log("WHISPER_CACHE", "seek hit covered interval @${currentPosMs}ms -> skip AI")
            return false
        }
        if (currentPosMs < coveredStartMs - 2500L || currentPosMs > coveredEndMs + 2500L) {
            if (thermalSleeping) {
                thermalSleeping = false
                AiTrace.recordEvent("AUDIO", "THERMAL_WAKE", kv = "reason=uncovered_seek,pos=${currentPosMs}ms")
            }
            seekGen.incrementAndGet()
            while (translateQueue?.tryReceive()?.isSuccess == true) {}
            lastSeekJumpMs = now
            val overlapStartMs = (currentPosMs - 500L).coerceAtLeast(0L)
            coveredStartMs = overlapStartMs
            coveredEndMs = overlapStartMs
            translatedEndMs = overlapStartMs
            if (useDirectAudio) directAudioPro?.clearPending() else whisperEngine.clearPending()
            prefetcher.seekTo(overlapStartMs)
            val waitOnce = whisperEngine.tuningConfig().zeroStallWaitOnce
            resumeWhenReady = exoPlayer.isPlaying || exoPlayer.playWhenReady
            waitingForBuffer = waitOnce
            if (waitOnce && exoPlayer.isPlaying) exoPlayer.pause()
            val label = if (useDirectAudio) "Direct Audio Pro" else "Whisper"
            onStatusCallback?.invoke(
                if (waitOnce) "Buffering $label subtitles at ${currentPosMs / 1000}s..."
                else "Syncing $label subtitles at ${currentPosMs / 1000}s...",
            )
            AiTrace.log("WHISPER_PREFETCH", "re-buffering ($label) after seek @${currentPosMs}ms")
            publishMetrics()
            return true
        }
        return false
    }

    private fun finishBufferingAndResume(status: String) {
        if (!waitingForBuffer) return
        waitingForBuffer = false
        onStatusCallback?.invoke(status)
        if (resumeWhenReady && active) {
            AiTrace.checkResurrection("ASR_RESUME", "active=$active")
            exoPlayer.play()
        }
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
        useDirectAudio = false
        waitingForBuffer = false
        resumeWhenReady = false
        onStatusCallback = null
        translateJob?.cancel()
        translateJob = null
        translateQueue?.close()
        translateQueue = null
        prefetcher.stop()
        whisperEngine.stop()
        directAudioPro?.stop()
        _pipelineStatus.value = PipelineStatus(active = false)
    }
}
