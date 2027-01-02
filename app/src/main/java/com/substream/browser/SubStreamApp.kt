package com.substream.browser

import android.app.Application
import com.substream.browser.ai.AiModelManager
import com.substream.browser.data.CrashRecorder
import com.substream.browser.data.MediaSessionRepository
import com.substream.browser.data.OfflineDownloadManager
import com.substream.browser.data.PlaybackResumeStore
import com.substream.browser.data.SettingsRepository
import com.substream.browser.player.PlayerCoordinator
import com.substream.browser.player.PlayerEngine
import com.substream.browser.player.TvCastManager
import com.substream.browser.subtitle.KeylessGoogleTranslator
import com.substream.browser.subtitle.LocalLlmTranslator
import com.substream.browser.subtitle.SubtitleLoader
import com.substream.browser.subtitle.WhisperSubtitleEngine
import com.substream.browser.subtitle.YoutubeExtractor
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * AI-NOTE: Process-scoped dependency container so Activity recreations (foldables, theme/locale/
 * orientation changes) never drop loaded GPU LLM / Whisper models, ExoPlayer buffers, or ongoing
 * subtitle translations.
 */
class AppContainer(app: Application) {
    private val ctx = app.applicationContext

    val repository: MediaSessionRepository by lazy { MediaSessionRepository() }
    val settingsRepository: SettingsRepository by lazy { SettingsRepository(ctx) }
    val resumeStore: PlaybackResumeStore by lazy { PlaybackResumeStore(ctx) }
    val torrentStreamManager: com.substream.browser.data.TorrentStreamManager by lazy {
        com.substream.browser.data.TorrentStreamManager(ctx, httpClient)
    }

    val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(com.substream.browser.data.RedirectHeaderPolicy.interceptor)
            .build()
    }

    private val playerEngineLazy = lazy {
        PlayerEngine(context = ctx, httpClient = httpClient, repository = repository)
    }
    val playerEngine: PlayerEngine by playerEngineLazy

    val subtitleLoader: SubtitleLoader by lazy { SubtitleLoader(httpClient) }
    private val aiModelManagerLazy = lazy {
        AiModelManager(ctx, httpClient).also { mgr ->
            mgr.onLlmModelDeleted = {
                if (isLocalLlmInitialized()) localLlmTranslator.close()
                if (isLlmHolderInitialized()) llmEngineHolder.requestEvictAsync("model_deleted")
                com.substream.browser.model.AiTrace.setLlmState(com.substream.browser.model.AiRunState.IDLE)
            }
        }
    }
    val aiModelManager: AiModelManager by aiModelManagerLazy

    private val baseTranslator: KeylessGoogleTranslator by lazy {
        KeylessGoogleTranslator(
            httpClient = httpClient,
            cacheDir = File(ctx.filesDir, "translation_cache"),
        )
    }

    val localBackendHealth: com.substream.browser.ai.LocalBackendHealth by lazy {
        com.substream.browser.ai.LocalBackendHealth(ctx)
    }

    private val llmEngineHolderLazy = lazy {
        com.substream.browser.subtitle.LlmEngineHolder(
            cacheDir = File(ctx.filesDir, "litert_lm_cache"),
            onMilestone = { label ->
                com.substream.browser.data.RuntimeHealthTracker.logMilestone(label, ctx)
            },
            gpuHealth = localBackendHealth,
            idleTimeoutScaler = { baseMs ->
                val (availMb, lowMem) = com.substream.browser.ai.DeviceAiProfiler.readMemoryInfo(ctx)
                com.substream.browser.player.AdaptiveBudgets.idleEvictTimeoutMs(baseMs, availMb, lowMem)
            },
        )
    }
    val llmEngineHolder: com.substream.browser.subtitle.LlmEngineHolder by llmEngineHolderLazy

    private val localLlmTranslatorLazy = lazy {
        LocalLlmTranslator(
            context = ctx,
            modelManager = aiModelManager,
            fallbackMlKit = baseTranslator.offlineMlKit,
            engineHolder = llmEngineHolder,
        ).also { llm ->
            llm.aiFeaturesEnabledProvider = {
                !isPlayerCoordinatorInitialized() || playerCoordinator.aiFeaturesEnabled
            }
        }
    }
    val localLlmTranslator: LocalLlmTranslator by localLlmTranslatorLazy

    val translator: KeylessGoogleTranslator by lazy {
        baseTranslator.also { it.localLlm = localLlmTranslator }
    }

    private val whisperEngineLazy = lazy {
        WhisperSubtitleEngine(context = ctx, modelManager = aiModelManager)
    }
    val whisperEngine: WhisperSubtitleEngine by whisperEngineLazy

    val youtubeExtractor: YoutubeExtractor by lazy { YoutubeExtractor(httpClient) }
    val downloadManager: OfflineDownloadManager by lazy { OfflineDownloadManager(ctx, httpClient) }
    val tvCastManager: TvCastManager by lazy { TvCastManager(ctx, httpClient) }

    val browserManager: com.substream.browser.browser.GeckoBrowserManager by lazy {
        com.substream.browser.browser.GeckoBrowserManager(
            context = ctx,
            repository = repository,
            onPageVisited = { _, _ -> },
            onActiveTabClosed = {
                if (isPlayerEngineInitialized()) playerEngine.stopPlaybackAndBuffering()
                torrentStreamManager.stopActiveSession()
            },
            onTorrentLinkClicked = {},
        )
    }

    val ocrTuningPrefs: com.substream.browser.ai.OcrTuningPrefs by lazy {
        com.substream.browser.ai.OcrTuningPrefs(ctx)
    }

    @Volatile private var lastDualThermalPollMs = 0L
    @Volatile private var cachedDualHeadroom = 0.3f
    @Volatile private var cachedDualThermalStatus = 0
    @Volatile private var lastDualThermalTier = com.substream.browser.player.ThermalTier.COOL
    private val dualThermalThresholds: com.substream.browser.player.ThermalGovernor.ThermalThresholds by lazy {
        if (android.os.Build.VERSION.SDK_INT >= 35) {
            runCatching {
                val pm = ctx.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
                val map = pm?.thermalHeadroomThresholds
                com.substream.browser.player.ThermalGovernor.ThermalThresholds(
                    light = map?.get(android.os.PowerManager.THERMAL_STATUS_LIGHT) ?: 0.85f,
                    moderate = map?.get(android.os.PowerManager.THERMAL_STATUS_MODERATE) ?: 0.95f,
                    severe = map?.get(android.os.PowerManager.THERMAL_STATUS_SEVERE) ?: 1.00f,
                )
            }.getOrDefault(com.substream.browser.player.ThermalGovernor.ThermalThresholds())
        } else com.substream.browser.player.ThermalGovernor.ThermalThresholds()
    }

    private val directAudioProLazy = lazy {
        val dspGate = com.substream.browser.player.vad.Tier1DspGate()
        val dspBlockSize = com.substream.browser.player.vad.Tier1DspGate.BLOCK_SAMPLES
        val dspBuf = FloatArray(dspBlockSize)
        com.substream.browser.subtitle.DirectAudioProEngine(
            context = ctx,
            modelManager = aiModelManager,
            engineHolder = llmEngineHolder,
            dualLineSrcEnabledProvider = {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastDualThermalPollMs >= 15_000L && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    lastDualThermalPollMs = now
                    val pm = ctx.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
                    cachedDualThermalStatus = runCatching { pm?.currentThermalStatus ?: 0 }.getOrDefault(0)
                    val hr = runCatching { pm?.getThermalHeadroom(30) ?: Float.NaN }.getOrDefault(Float.NaN)
                    if (hr.isFinite() && hr >= 0f) cachedDualHeadroom = hr
                }
                val policy = com.substream.browser.player.ThermalGovernor.evaluateCalibrated(
                    thermalHeadroom = cachedDualHeadroom,
                    thermalStatusCode = cachedDualThermalStatus,
                    thresholds = dualThermalThresholds,
                    previousTier = lastDualThermalTier,
                )
                lastDualThermalTier = policy.tier
                policy.dualLineSrcEnabled
            },
            aiFeaturesEnabledProvider = {
                !isPlayerCoordinatorInitialized() || playerCoordinator.aiFeaturesEnabled
            },
            shouldSkipWindow = { pcm ->
                if (pcm.size < dspBlockSize) false else {
                    var skipBlocks = 0
                    var totalBlocks = 0
                    var off = 0
                    while (off + dspBlockSize <= pcm.size) {
                        for (i in 0 until dspBlockSize) dspBuf[i] = pcm[off + i] / 32768f
                        totalBlocks++
                        if (dspGate.canSkipNeuralVad(dspBuf)) skipBlocks++
                        off += dspBlockSize
                    }
                    totalBlocks > 0 && skipBlocks * 100 >= totalBlocks * 85
                }
            },
        )
    }
    val directAudioProEngine: com.substream.browser.subtitle.DirectAudioProEngine by directAudioProLazy

    private val playerCoordinatorLazy = lazy {
        PlayerCoordinator(
            context = ctx,
            httpClient = httpClient,
            repository = repository,
            playerEngine = playerEngine,
            subtitleLoader = subtitleLoader,
            translator = translator,
            whisperEngine = whisperEngine,
            ocrTuningProvider = { ocrTuningPrefs.config.value },
            directAudioPro = directAudioProEngine,
        )
    }
    val playerCoordinator: PlayerCoordinator by playerCoordinatorLazy

    private val mediaEnhancementLazy = lazy {
        com.substream.browser.ai.MediaEnhancementManager(ctx)
    }
    val mediaEnhancementManager: com.substream.browser.ai.MediaEnhancementManager by mediaEnhancementLazy

    fun isAiModelManagerInitialized(): Boolean = aiModelManagerLazy.isInitialized()
    fun isPlayerEngineInitialized(): Boolean = playerEngineLazy.isInitialized()
    fun isPlayerCoordinatorInitialized(): Boolean = playerCoordinatorLazy.isInitialized()
    fun isLocalLlmInitialized(): Boolean = localLlmTranslatorLazy.isInitialized()
    fun isLlmHolderInitialized(): Boolean = llmEngineHolderLazy.isInitialized()
    fun isWhisperInitialized(): Boolean = whisperEngineLazy.isInitialized()
    fun isDirectAudioProInitialized(): Boolean = directAudioProLazy.isInitialized()
    fun isMediaEnhancementInitialized(): Boolean = mediaEnhancementLazy.isInitialized()

    fun unloadAllAiEngines() {
        com.substream.browser.model.AiTrace.log("AI_MASTER_OFF", "unloading LLM, Direct Audio Pro, Whisper, OCR, and MediaEnhance")
        if (isLocalLlmInitialized()) localLlmTranslator.close()
        if (isDirectAudioProInitialized()) directAudioProEngine.stop()
        if (isLlmHolderInitialized()) llmEngineHolder.requestEvictAsync("ai_master_off")
        if (isWhisperInitialized()) whisperEngine.release()
        if (isPlayerCoordinatorInitialized()) playerCoordinator.releaseAiResources()
        if (isMediaEnhancementInitialized()) mediaEnhancementManager.setAiFeaturesEnabled(false)
    }
}

class SubStreamApp : Application() {
    private val containerLazy = lazy { AppContainer(this) }
    val container: AppContainer get() = containerLazy.value
    fun isContainerInitialized(): Boolean = containerLazy.isInitialized()

    override fun onCreate() {
        super.onCreate()
        CrashRecorder.install(applicationContext)
        com.substream.browser.model.AiTrace.subtitleQaEnabled = CrashRecorder.isSubtitleQaEnabled(applicationContext)
        CrashRecorder.recordHistoricalNativeOrLmkExit(applicationContext)
        com.substream.browser.ai.LocalBackendHealth(applicationContext).recoverIncompleteGpuInit()
        com.substream.browser.data.StorageHygiene.sweepAsync(applicationContext)
        com.substream.browser.ai.DeviceAiProfiler.inspectAsync(applicationContext)
        com.substream.browser.player.CastPlaybackBridge.initializeCast(applicationContext)
        com.substream.browser.config.DebugPolicies.installStrictModeIfEnabled()
        Thread { com.substream.browser.data.RuntimeHealthTracker.logMilestone("app_create", applicationContext) }.apply {
            isDaemon = true
            name = "health-baseline"
            start()
        }
        android.util.Log.i("SubStreamVerify", com.substream.browser.config.VerificationMarkers.TEST_COMPLETE_LINE)
        android.util.Log.i("SubStreamVerify", com.substream.browser.config.VerificationMarkers.DEVICE_DEBUG_BANNER)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!containerLazy.isInitialized()) return
        val dlActive = container.isAiModelManagerInitialized() &&
            container.aiModelManager.states.value.any { it.isDownloading }
        val playbackActive = container.isPlayerEngineInitialized() &&
            container.playerEngine.snapshot.value.isPlaying
        val aiPipelineActive = container.isPlayerCoordinatorInitialized() &&
            container.playerCoordinator.pipelineStatus.value.active
        val shouldEvict = (level >= TRIM_MEMORY_BACKGROUND) ||
            (level == TRIM_MEMORY_UI_HIDDEN && !playbackActive && !aiPipelineActive)
        if (shouldEvict && !dlActive && !playbackActive && !aiPipelineActive) {
            com.substream.browser.model.AiTrace.log("MEM_TRIM", "level=$level -> async evict idle AI engines")
            if (container.isLocalLlmInitialized()) container.localLlmTranslator.close()
            if (container.isDirectAudioProInitialized()) container.directAudioProEngine.stop()
            if (container.isLlmHolderInitialized()) container.llmEngineHolder.requestEvictAsync("trim_$level")
            if (container.isWhisperInitialized()) container.whisperEngine.release()
            if (container.isMediaEnhancementInitialized()) container.mediaEnhancementManager.setAiFeaturesEnabled(false)
        }
    }
}
