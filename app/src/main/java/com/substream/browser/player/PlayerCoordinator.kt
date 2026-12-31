package com.substream.browser.player

import android.content.Context
import com.substream.browser.data.MediaSessionRepository
import com.substream.browser.data.TranslationEngineMode
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.SubtitleTrack
import com.substream.browser.model.VideoStream
import com.substream.browser.subtitle.KeylessGoogleTranslator
import com.substream.browser.subtitle.LiveVoiceSubtitleEngine
import com.substream.browser.subtitle.SubtitleCleaner
import com.substream.browser.subtitle.SubtitleLoader
import com.substream.browser.subtitle.WhisperSubtitleEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

data class PlayerCoordinatorState(
    val statusMessage: String = "Select a video & subtitle stream.",
    val isTranslating: Boolean = false,
    val translateProgress: Float = 0f,
    val asrEnabled: Boolean = false,
    val asrPartialText: String? = null,
    val asrPartialTranslated: String? = null,
)

/**
 * AI-NOTE: Non-UI controller extracted from PlayerScreen.kt.
 * Lives in process-scoped [AppContainer] so switching bottom tabs (Browser / Library / Settings)
 * never cancels ongoing subtitle translation or Whisper pre-buffering.
 */
class PlayerCoordinator(
    private val context: Context,
    val httpClient: OkHttpClient,
    private val repository: MediaSessionRepository,
    private val playerEngine: PlayerEngine,
    private val subtitleLoader: SubtitleLoader,
    private val translator: KeylessGoogleTranslator,
    val whisperEngine: WhisperSubtitleEngine,
    private val ocrTuningProvider: () -> com.substream.browser.ai.OcrTuningConfig = { com.substream.browser.ai.OcrTuningConfig() },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(PlayerCoordinatorState())
    val uiState: StateFlow<PlayerCoordinatorState> = _uiState.asStateFlow()

    val whisperSession = WhisperSessionController(
        context = context,
        httpClient = httpClient,
        playerEngine = playerEngine,
        exoPlayer = playerEngine.exoPlayer,
        whisperEngine = whisperEngine,
        translator = translator,
        scope = scope,
    )
    val pipelineStatus: StateFlow<PipelineStatus> = whisperSession.pipelineStatus

    private var subtitleJob: Job? = null
    private var translateJob: Job? = null
    private var ocrJob: Job? = null
    private val bitmapOcr = com.substream.browser.subtitle.BitmapSubtitleOcr(ocrTuningProvider)
    private var liveVoiceEngine: LiveVoiceSubtitleEngine? = null
    private var partialClearJob: Job? = null
    private var activeAsrKey: String? = null
    private val translateGen = com.substream.browser.model.SessionGeneration()
    private val subtitleGen = com.substream.browser.model.SessionGeneration()
    private val ocrGen = com.substream.browser.model.SessionGeneration()
    private val asrGen = com.substream.browser.model.SessionGeneration()
    @Volatile var aiFeaturesEnabled: Boolean = true
    @Volatile var ocrEnabled: Boolean = true

    init {
        com.substream.browser.model.AiTrace.coordinatorStatusProvider = { _uiState.value.statusMessage }
    }

    fun onBitmapCue(bitmap: android.graphics.Bitmap) {
        if (!aiFeaturesEnabled || !ocrEnabled) return
        val myGen = ocrGen.next()
        val myVideoId = playerEngine.snapshot.value.loadedVideoId
        ocrJob?.cancel()
        ocrJob = scope.launch {
            val text = bitmapOcr.recognize(bitmap)
            if (ocrGen.isCurrent(myGen) && aiFeaturesEnabled && ocrEnabled &&
                playerEngine.snapshot.value.loadedVideoId == myVideoId
            ) {
                playerEngine.setLiveEmbeddedCue(text)
            }
        }
    }

    fun releaseAiResources() {
        ocrGen.next()
        ocrJob?.cancel(); ocrJob = null
        translateGen.next(); translateJob?.cancel(); translateJob = null
        stopAllAsr()
        bitmapOcr.close()
    }

    fun setStatusMessage(msg: String) {
        _uiState.update { it.copy(statusMessage = msg) }
    }

    fun setAsrEnabled(enabled: Boolean) {
        val effective = enabled && aiFeaturesEnabled
        _uiState.update { it.copy(asrEnabled = effective) }
        if (!effective) stopAllAsr()
    }

    @Volatile var userForcedPlayUntilSeek: Boolean = false
        private set

    fun playAnyway() {
        userForcedPlayUntilSeek = true
        whisperSession.playAnyway()
    }

    fun onUserPaused() {
        whisperSession.cancelAutoResume()
    }

    fun isWhisperInitialBuffering(): Boolean = whisperSession.isWaitingForBuffer()

    fun onPositionTick(currentPosMs: Long) {
        if (aiFeaturesEnabled && _uiState.value.asrEnabled && whisperEngine.isModelAvailable()) {
            if (whisperSession.onPositionTick(currentPosMs)) {
                userForcedPlayUntilSeek = false
            }
        }
    }

    fun syncAsrSession(
        enabled: Boolean,
        video: VideoStream?,
        targetLangCode: String,
        engineMode: TranslationEngineMode,
        glossary: Map<String, String>,
        onWhisperTrackSelected: (String) -> Unit,
    ) {
        if (!enabled || !aiFeaturesEnabled) {
            stopAllAsr()
            return
        }
        val key = "${whisperEngine.isModelAvailable()}|${video?.id}|$targetLangCode|${engineMode.name}"
        if (key == activeAsrKey) return
        stopAllAsr()
        activeAsrKey = key

        if (whisperEngine.isModelAvailable()) {
            val trackId = repository.ensureWhisperSubtitleTrack().id
            onWhisperTrackSelected(trackId)
            whisperSession.start(video, targetLangCode, engineMode, glossary) { st ->
                setStatusMessage(st)
            }
        } else {
            val myAsrGen = asrGen.next()
            val engine = LiveVoiceSubtitleEngine(
                context = context,
                onPartialText = { partial -> onLivePartialText(partial, targetLangCode, myAsrGen) },
                onFinalText = { finalLine ->
                    if (!asrGen.isCurrent(myAsrGen)) return@LiveVoiceSubtitleEngine
                    _uiState.update { it.copy(asrPartialText = null, asrPartialTranslated = null) }
                    val startMs = playerEngine.exoPlayer.currentPosition.coerceAtLeast(0L)
                    val endMs = startMs + 4500L
                    scope.launch {
                        val tr = runCatching { translator.translateSingleLine(finalLine, targetLangCode) }
                            .onFailure { if (it is CancellationException) throw it }
                            .getOrNull()?.let { SubtitleCleaner.balanceLines(it) }
                        if (!asrGen.isCurrent(myAsrGen)) return@launch
                        val currentCues = playerEngine.snapshot.value.cues
                        val merged = (currentCues + SubtitleCue(0, startMs, endMs, finalLine, tr))
                            .sortedBy { it.startMs }
                            .mapIndexed { idx, c -> c.copy(index = idx) }
                        playerEngine.updateCues(merged)
                    }
                },
                onStatusChanged = { st -> if (asrGen.isCurrent(myAsrGen)) setStatusMessage(st) },
            )
            liveVoiceEngine = engine
            engine.start("en-US")
        }
    }

    private fun onLivePartialText(partial: String?, targetLangCode: String, expectedAsrGen: Long) {
        if (!asrGen.isCurrent(expectedAsrGen)) return
        _uiState.update { it.copy(asrPartialText = partial, asrPartialTranslated = null) }
        partialClearJob?.cancel()
        if (partial.isNullOrBlank()) return
        partialClearJob = scope.launch {
            if (partial.length >= 6) {
                val tr = runCatching { translator.translateSingleLine(partial, targetLangCode) }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
                if (asrGen.isCurrent(expectedAsrGen) && _uiState.value.asrPartialText == partial) {
                    _uiState.update { it.copy(asrPartialTranslated = tr) }
                }
            }
            delay(6000L)
            if (asrGen.isCurrent(expectedAsrGen) && _uiState.value.asrPartialText == partial) {
                _uiState.update { it.copy(asrPartialText = null, asrPartialTranslated = null) }
            }
        }
    }

    private fun stopAllAsr() {
        asrGen.next()
        activeAsrKey = null
        whisperSession.stop()
        playerEngine.setWhisperAudioTapEnabled(false)
        liveVoiceEngine?.stop()
        liveVoiceEngine = null
        partialClearJob?.cancel()
        _uiState.update { it.copy(asrPartialText = null, asrPartialTranslated = null) }
    }

    fun loadAndTranslateSubtitle(
        track: SubtitleTrack?,
        subKey: String?,
        cleanSubtitleAds: Boolean,
        autoTranslate: Boolean,
        targetLangCode: String,
        glossary: Map<String, String>,
        engineMode: TranslationEngineMode,
    ) {
        val snap = playerEngine.snapshot.value
        if (track != null && subKey != null && snap.loadedSubtitleKey == subKey && snap.cues.isNotEmpty()) {
            setStatusMessage("Ready: ${snap.cues.size} cues (${track.lang}).")
            return
        }
        val mySubGen = subtitleGen.next()
        subtitleJob?.cancel()
        translateJob?.cancel()
        translateGen.next()
        if (track == null || subKey == null) {
            playerEngine.setLoadedSubtitles(null, emptyList())
            _uiState.update { it.copy(statusMessage = "No subtitle track selected.", isTranslating = false, translateProgress = 0f) }
            return
        }
        if (track.url == "whisper://live") {
            _uiState.update {
                if (it.asrEnabled && whisperEngine.isModelAvailable()) {
                    it.copy(isTranslating = false, translateProgress = 0f)
                } else {
                    it.copy(statusMessage = "Whisper AI (Live) track active — listening...", isTranslating = false, translateProgress = 0f)
                }
            }
            return
        }

        subtitleJob = scope.launch {
            _uiState.update { it.copy(statusMessage = "Loading subtitle: ${track.label}...", isTranslating = false, translateProgress = 0f) }
            val result = runCatching { subtitleLoader.loadCuesWithDiagnostics(track) }
                .getOrElse { err ->
                    if (err is CancellationException) throw err
                    if (!subtitleGen.isCurrent(mySubGen)) return@launch
                    com.substream.browser.model.AiTrace.log("SUB_FETCH_ERR", "fmt=${track.format} ${err.javaClass.simpleName}: ${err.message?.take(100)}")
                    val msg = "Error loading ${track.url}: ${err.message}"
                    repository.setSubtitleDiagnostic(msg)
                    setStatusMessage(msg)
                    return@launch
                }
            if (!subtitleGen.isCurrent(mySubGen)) return@launch
            repository.setSubtitleDiagnostic(result.diagnostic)
            val cleanedCues = SubtitleCleaner.cleanCues(result.cues, removeAds = cleanSubtitleAds)
            val removedCount = (result.cues.size - cleanedCues.size).coerceAtLeast(0)
            playerEngine.setLoadedSubtitles(subKey, cleanedCues)
            if (cleanedCues.isEmpty()) {
                _uiState.update { it.copy(statusMessage = "0 cues parsed. Check Settings → Debug for details.", translateProgress = 0f) }
            } else {
                val cleanedNote = if (removedCount > 0) " · cleaned $removedCount spam" else ""
                _uiState.update { it.copy(statusMessage = "Loaded ${cleanedCues.size} cues (${track.lang})$cleanedNote.", translateProgress = 0f) }
                if (autoTranslate && aiFeaturesEnabled) {
                    val myGen = translateGen.next()
                    translateJob = scope.launch {
                        runTranslation(
                            cues = cleanedCues,
                            targetLangCode = targetLangCode,
                            sourceLangCode = track.lang,
                            trackCacheId = track.url,
                            glossary = glossary,
                            engineMode = engineMode,
                            prefix = "Auto-translated",
                            expectedSubKey = subKey,
                            gen = myGen,
                        )
                    }
                }
            }
        }
    }

    fun cancelTranslation() {
        translateGen.next()
        translateJob?.cancel()
        translateJob = null
        com.substream.browser.model.AiTrace.log("TRANS_CANCEL", "user stopped")
        _uiState.update { it.copy(isTranslating = false, statusMessage = "Translation stopped.") }
    }

    fun retranslateCurrentCues(
        cues: List<SubtitleCue>,
        targetLangCode: String,
        sourceLangCode: String,
        trackCacheId: String?,
        glossary: Map<String, String>,
        engineMode: TranslationEngineMode,
        targetDisplayName: String,
    ) {
        if (cues.isEmpty()) return
        translateJob?.cancel()
        val myGen = translateGen.next()
        val expectedKey = playerEngine.snapshot.value.loadedSubtitleKey
        translateJob = scope.launch {
            setStatusMessage("Translating ${cues.size} cues to $targetDisplayName...")
            runTranslation(
                cues = cues,
                targetLangCode = targetLangCode,
                sourceLangCode = sourceLangCode,
                trackCacheId = trackCacheId,
                glossary = glossary,
                engineMode = engineMode,
                prefix = "Translated",
                expectedSubKey = expectedKey,
                gen = myGen,
            )
        }
    }

    private suspend fun runTranslation(
        cues: List<SubtitleCue>,
        targetLangCode: String,
        sourceLangCode: String,
        trackCacheId: String?,
        glossary: Map<String, String>,
        engineMode: TranslationEngineMode,
        prefix: String,
        expectedSubKey: String?,
        gen: Long,
    ) {
        com.substream.browser.model.AiTrace.log("TRANS_START", "engine=$engineMode cues=${cues.size} to=$targetLangCode")
        _uiState.update { it.copy(isTranslating = true) }
        try {
            translator.translateCues(
                cues = cues,
                targetLang = targetLangCode,
                sourceLang = sourceLangCode,
                priorityTimeMs = playerEngine.snapshot.value.currentPosMs,
                trackCacheId = trackCacheId,
                glossary = glossary,
                engineMode = engineMode,
            ) { done, total, updated ->
                if (translateGen.current() != gen || playerEngine.snapshot.value.loadedSubtitleKey != expectedSubKey) {
                    throw CancellationException("Subtitle track changed")
                }
                playerEngine.updateCues(
                    updated.map { c ->
                        c.copy(translatedText = c.translatedText?.let { SubtitleCleaner.balanceLines(it) })
                    },
                )
                val progress = if (total > 0) done.toFloat() / total else 1f
                _uiState.update { it.copy(translateProgress = progress, statusMessage = "$prefix $done / $total cues") }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            com.substream.browser.model.AiTrace.log("TRANS_ERR", "${err.javaClass.simpleName}: ${err.message?.take(120)}")
            if (translateGen.current() == gen) {
                setStatusMessage("Translation error: ${err.message}")
            }
        } finally {
            if (translateGen.current() == gen) {
                _uiState.update { it.copy(isTranslating = false) }
            }
        }
    }
}
