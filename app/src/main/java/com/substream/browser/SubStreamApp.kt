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

    private val localLlmTranslatorLazy = lazy {
        LocalLlmTranslator(
            context = ctx,
            modelManager = aiModelManager,
            fallbackMlKit = baseTranslator.offlineMlKit,
        )
    }
    val localLlmTranslator: LocalLlmTranslator by localLlmTranslatorLazy

    val translator: KeylessGoogleTranslator by lazy {
        baseTranslator.also { it.localLlm = localLlmTranslator }
    }

    private val whisperEngineLazy = lazy {
        WhisperSubtitleEngine(context = ctx, modelManager = aiModelManager).also { eng ->
            playerEngine.onWhisperAudioWindow = { pcm, startMs ->
                eng.enqueueAudioWindow(pcm, startMs)
            }
        }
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
        )
    }
    val playerCoordinator: PlayerCoordinator by playerCoordinatorLazy

    fun isAiModelManagerInitialized(): Boolean = aiModelManagerLazy.isInitialized()
    fun isPlayerEngineInitialized(): Boolean = playerEngineLazy.isInitialized()
    fun isPlayerCoordinatorInitialized(): Boolean = playerCoordinatorLazy.isInitialized()
    fun isLocalLlmInitialized(): Boolean = localLlmTranslatorLazy.isInitialized()
    fun isWhisperInitialized(): Boolean = whisperEngineLazy.isInitialized()

    fun unloadAllAiEngines() {
        com.substream.browser.model.AiTrace.log("AI_MASTER_OFF", "unloading LLM, Whisper, and OCR")
        if (isLocalLlmInitialized()) localLlmTranslator.close()
        if (isWhisperInitialized()) whisperEngine.release()
        if (isPlayerCoordinatorInitialized()) playerCoordinator.releaseAiResources()
    }
}

class SubStreamApp : Application() {
    private val containerLazy = lazy { AppContainer(this) }
    val container: AppContainer get() = containerLazy.value

    override fun onCreate() {
        super.onCreate()
        CrashRecorder.install(applicationContext)
        CrashRecorder.recordHistoricalNativeOrLmkExit(applicationContext)
        com.substream.browser.data.StorageHygiene.sweepAsync(applicationContext)
        com.substream.browser.ai.DeviceAiProfiler.inspectAsync(applicationContext)
        com.substream.browser.config.DebugPolicies.installStrictModeIfEnabled()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!containerLazy.isInitialized()) return
        @Suppress("DEPRECATION")
        if (level == TRIM_MEMORY_RUNNING_CRITICAL || level == TRIM_MEMORY_COMPLETE) {
            val dlActive = container.isAiModelManagerInitialized() &&
                container.aiModelManager.states.value.any { it.isDownloading }
            val playbackActive = container.isPlayerEngineInitialized() &&
                container.playerEngine.snapshot.value.isPlaying
            val aiPipelineActive = container.isPlayerCoordinatorInitialized() &&
                container.playerCoordinator.pipelineStatus.value.active
            if (!dlActive && !playbackActive && !aiPipelineActive) {
                com.substream.browser.model.AiTrace.log("MEM_TRIM", "level=$level -> unloading idle AI engines")
                if (container.isLocalLlmInitialized()) container.localLlmTranslator.close()
                if (container.isWhisperInitialized()) container.whisperEngine.release()
            }
        }
    }
}
