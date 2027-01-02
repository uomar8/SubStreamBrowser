package com.substream.browser

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.drawable.Icon as AndroidIcon
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.zIndex
import com.substream.browser.downloads.DownloadsScreen
import com.substream.browser.ui.components.GlobalProgressChip
import com.substream.browser.ui.components.MainBottomBar
import com.substream.browser.ui.components.MainNavigationRail
import com.substream.browser.ui.components.MiniPlayerBar
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.substream.browser.browser.BrowserScreen
import com.substream.browser.browser.GeckoBrowserManager
import com.substream.browser.data.AppSettings
import com.substream.browser.data.MediaSessionRepository
import com.substream.browser.data.SettingsRepository
import com.substream.browser.library.LibraryScreen
import com.substream.browser.player.PlayerScreen
import com.substream.browser.settings.SettingsScreen
import com.substream.browser.subtitle.KeylessGoogleTranslator
import com.substream.browser.subtitle.SubtitleLoader
import com.substream.browser.subtitle.YoutubeExtractor
import com.substream.browser.ui.theme.SubStreamTheme
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class MainActivity : ComponentActivity() {

    companion object {
        private const val ACTION_PIP_CONTROL = MainActivityHelpers.ACTION_PIP_CONTROL
        private const val EXTRA_PIP_CMD = MainActivityHelpers.EXTRA_PIP_CMD
        private const val CMD_REWIND = MainActivityHelpers.CMD_REWIND
        private const val CMD_PLAY_PAUSE = MainActivityHelpers.CMD_PLAY_PAUSE
        private const val CMD_FORWARD = MainActivityHelpers.CMD_FORWARD
    }

    private val container: com.substream.browser.AppContainer
        get() = (application as com.substream.browser.SubStreamApp).container

    private val repository: MediaSessionRepository get() = container.repository
    private val settingsRepository: SettingsRepository get() = container.settingsRepository
    private val resumeStore: com.substream.browser.data.PlaybackResumeStore get() = container.resumeStore
    private lateinit var browserManager: GeckoBrowserManager
    private val playerEngine: com.substream.browser.player.PlayerEngine get() = container.playerEngine
    private val translator: KeylessGoogleTranslator get() = container.translator
    private val youtubeExtractor: YoutubeExtractor get() = container.youtubeExtractor
    private val downloadManager: com.substream.browser.data.OfflineDownloadManager get() = container.downloadManager
    private val tvCastManager: com.substream.browser.player.TvCastManager get() = container.tvCastManager
    private val aiModelManager: com.substream.browser.ai.AiModelManager get() = container.aiModelManager
    private val playerCoordinator: com.substream.browser.player.PlayerCoordinator get() = container.playerCoordinator

    private var inPipState = mutableStateOf(false)
    private var pipReceiverRegistered = false
    private var switchToTab: ((Int) -> Unit)? = null

    private val pipControlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_PIP_CONTROL) return
            when (intent.getIntExtra(EXTRA_PIP_CMD, 0)) {
                CMD_REWIND -> playerEngine.seekRelative(-10_000L)
                CMD_PLAY_PAUSE -> com.substream.browser.model.AiTrace.traceUiClick("pip_play", { playerCoordinator.uiControlSnapshot() }) {
                    playerCoordinator.togglePlayPause()
                }
                CMD_FORWARD -> playerEngine.seekRelative(10_000L)
            }
        }
    }

    private fun buildPipParams(isPlaying: Boolean, autoEnter: Boolean): PictureInPictureParams =
        MainActivityHelpers.buildPipParams(this, isPlaying, autoEnter)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.substream.browser.data.CrashRecorder.consumeStartupCrashIfPresent(this)?.let { crash ->
            if (com.substream.browser.ui.components.CrashRecoveryUi.show(this, crash)) return
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    android.Manifest.permission.POST_NOTIFICATIONS,
                ) != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                androidx.core.app.ActivityCompat.requestPermissions(
                    this,
                    arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                    1001,
                )
            }
        }

        ContextCompat.registerReceiver(
            this,
            pipControlReceiver,
            IntentFilter(ACTION_PIP_CONTROL),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        pipReceiverRegistered = true

        browserManager = container.browserManager.apply {
            onPageVisited = { title, url ->
                lifecycleScope.launch {
                    settingsRepository.recordHistory(title, url)
                }
            }
            onActiveTabClosed = {
                playerEngine.stopPlaybackAndBuffering()
                container.torrentStreamManager.stopActiveSession()
            }
            onTorrentLinkClicked = { uri ->
                startTorrentStream(uri)
            }
        }
        val initialIntent = intent; com.substream.browser.browser.GeckoPromptShield.attachActivity(this)

        setContent {
            val loadedSettings by settingsRepository.settings.collectAsStateWithLifecycle(initialValue = null)
            val settings = loadedSettings ?: AppSettings()
            var pendingInitialIntent by remember { mutableStateOf<Intent?>(initialIntent) }
            SubStreamTheme(
                amoledBlack = settings.amoledBlackTheme,
                dynamicColor = settings.dynamicColorTheme,
            ) {
                val mediaState by repository.state.collectAsStateWithLifecycle()
                val adguardState by browserManager.adguardState.collectAsStateWithLifecycle()
                val addonStates by browserManager.addonStates.collectAsStateWithLifecycle()
                val playerSnap by playerEngine.snapshot.collectAsStateWithLifecycle()
                val tabs by browserManager.tabs.collectAsStateWithLifecycle()
                val activeTabId by browserManager.activeTabId.collectAsStateWithLifecycle()
                val activeTab = remember(tabs, activeTabId) {
                    tabs.firstOrNull { it.id == activeTabId } ?: browserManager.activeTab
                }

                var selectedTab by remember { mutableIntStateOf(0) }
                var isFullscreen by remember { mutableStateOf(false) }
                val isInPipMode by inPipState

                // Keep PiP RemoteActions (-10s, Play/Pause, +10s) & Android 12+ Auto-PiP synced
                LaunchedEffect(playerSnap.isPlaying, selectedTab, isInPipMode) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S || isInPipMode) {
                        runCatching {
                            setPictureInPictureParams(
                                buildPipParams(
                                    isPlaying = playerSnap.isPlaying,
                                    autoEnter = playerSnap.isPlaying && selectedTab == 2,
                                ),
                            )
                        }
                    }
                }
                LaunchedEffect(selectedTab, isFullscreen) {
                    browserManager.setBrowserForeground(selectedTab == 0 && !isFullscreen)
                }
                // Keep background buffering notification updated even when on Browser/Settings tab
                LaunchedEffect(playerEngine) {
                    switchToTab = { tab -> selectedTab = tab; if (tab == 2) browserManager.pauseBrowserMedia() }
                    com.substream.browser.data.CrashRecorder.markStartupHealthy()
                }

                // Automatically extract direct YouTube streams via InnerTube when user opens, reloads, or rescans a YouTube video
                val ytVideoId = remember(activeTab.url) {
                    YoutubeExtractor.extractVideoId(activeTab.url)
                }
                LaunchedEffect(ytVideoId, mediaState.rescanNonce) {
                    val vid = ytVideoId ?: return@LaunchedEffect
                    repository.pruneForYoutubeVideo(vid)
                    val result = youtubeExtractor.extract(vid)
                    repository.mergeExtractedMedia(result.videos, result.subtitles, result.diagnostic)
                }

                AppSettingsBinder(
                    loaded = loadedSettings != null,
                    settings = settings,
                    activeTabUrl = activeTab.url,
                    browserManager = browserManager,
                    repository = repository,
                    playerEngine = playerEngine,
                    playerCoordinator = playerCoordinator,
                    aiModelManager = aiModelManager,
                    onDisableAiEngines = { container.unloadAllAiEngines() },
                    onPrewarmLlm = {
                        if (container.isMediaEnhancementInitialized()) container.mediaEnhancementManager.setAiFeaturesEnabled(true)
                        container.localLlmTranslator.triggerPrewarm()
                    },
                )

                LaunchedEffect(loadedSettings != null) {
                    if (loadedSettings != null) {
                        pendingInitialIntent?.let { pending ->
                            pendingInitialIntent = null
                            handleIncomingIntent(pending)
                        }
                    }
                }

                val isTabletWidth = LocalConfiguration.current.screenWidthDp >= 600
                LaunchedEffect(isFullscreen) {
                    val controller = WindowCompat.getInsetsController(window, window.decorView)
                    if (isFullscreen) {
                        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        controller.hide(WindowInsetsCompat.Type.systemBars())
                        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    } else {
                        controller.show(WindowInsetsCompat.Type.systemBars())
                        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    }
                }
                val keepScreenOn = playerSnap.isPlaying && (selectedTab == 2 || isFullscreen)
                LaunchedEffect(keepScreenOn) {
                    if (keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                DisposableEffect(Unit) { onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } }

                // System Back button:
                // 1) Exit fullscreen -> 2) Go back one page in Browser -> 3) Return to Browser tab
                val interceptBack = isFullscreen || selectedTab != 0 || activeTab.canGoBack
                BackHandler(enabled = interceptBack) {
                    when {
                        isFullscreen -> isFullscreen = false
                        selectedTab == 0 && activeTab.canGoBack -> browserManager.goBack()
                        selectedTab != 0 -> selectedTab = 0
                    }
                }

                fun openPlayerTab() {
                    com.substream.browser.model.AiTrace.log("LINK_TO_PLAYER", "tab videos=${mediaState.videos.size} subs=${mediaState.subtitles.size}")
                    browserManager.pauseBrowserMedia(); selectedTab = 2
                }

                fun enterPip() {
                    runCatching {
                        enterPictureInPictureMode(
                            buildPipParams(
                                isPlaying = playerEngine.snapshot.value.isPlaying,
                                autoEnter = false,
                            ),
                        )
                    }
                }

                val hideChrome = isFullscreen || isInPipMode
                val scope = rememberCoroutineScope()
                val downloads by downloadManager.downloads.collectAsStateWithLifecycle(); val aiModels by aiModelManager.states.collectAsStateWithLifecycle()
                val torrentState by container.torrentStreamManager.active.collectAsStateWithLifecycle()
                var showCommandPalette by remember { mutableStateOf(false) }
                val activeVideoDl = downloads.firstOrNull { it.isDownloading && it.id !in settings.vaultDownloadIds }
                val activeAiDl = aiModels.firstOrNull { it.isDownloading }
                val globalDlLabel = activeVideoDl?.let { "Downloading: ${it.title}" }
                    ?: activeAiDl?.let { "Downloading AI: ${it.spec.name}" }
                val globalDlProgress = activeVideoDl?.progress ?: activeAiDl?.progress ?: 0f

                if (loadedSettings != null && settings.lastSeenVersion != BuildConfig.VERSION_NAME) {
                    com.substream.browser.ui.components.WhatsNewDialog(
                        versionName = BuildConfig.VERSION_NAME,
                        isFirstRun = settings.lastSeenVersion.isBlank(),
                        onDismiss = { scope.launch { settingsRepository.setLastSeenVersion(BuildConfig.VERSION_NAME) } },
                    )
                }
                if (showCommandPalette) {
                    val paletteCmds = remember(settings.bookmarks, settings.history) {
                        buildList {
                            add(com.substream.browser.ui.components.PaletteCommand("tab_browser", "Browser", "Open web browser", "Tab") { selectedTab = 0 })
                            add(com.substream.browser.ui.components.PaletteCommand("tab_picker", "Picker", "Video Pick, Downloads, File Select", "Tab") { selectedTab = 1 })
                            add(com.substream.browser.ui.components.PaletteCommand("tab_player", "Player", "Open video player", "Tab") { openPlayerTab() })
                            add(com.substream.browser.ui.components.PaletteCommand("tab_library", "Library", "Bookmarks, History, Vault", "Tab") { selectedTab = 3 })
                            add(com.substream.browser.ui.components.PaletteCommand("tab_settings", "Settings", "Subtitles, AI Models, Appearance", "Tab") { selectedTab = 4 })
                            settings.bookmarks.take(8).forEachIndexed { i, bm ->
                                add(com.substream.browser.ui.components.PaletteCommand("bm_$i", bm.title, bm.url, "Bookmark") { browserManager.loadUrl(bm.url); selectedTab = 0 })
                            }
                            settings.history.take(8).forEachIndexed { i, h ->
                                add(com.substream.browser.ui.components.PaletteCommand("hist_$i", h.title, h.url, "History") { browserManager.loadUrl(h.url); selectedTab = 0 })
                            }
                        }
                    }
                    com.substream.browser.ui.components.CommandPaletteDialog(commands = paletteCmds, onDismiss = { showCommandPalette = false })
                }

                fun playLocalMedia(videoUri: String, title: String, subFilePath: String?) {
                    val ext = title.substringAfterLast('.', "mp4").lowercase()
                    repository.addManualVideo(videoUri, title, ext)
                    if (!subFilePath.isNullOrBlank()) {
                        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching {
                                val subText = File(subFilePath).readText()
                                if (subText.isNotBlank()) repository.addLocalSubtitle("$title.vtt", "vtt", subText)
                            }
                        }
                    }
                    browserManager.pauseBrowserMedia()
                    selectedTab = 2
                }

                val activeDlCount = downloads.count { it.isDownloading } + aiModels.count { it.isDownloading }
                val detectedVideoCount = mediaState.videos.count { !it.url.startsWith("http://127.0.0.1") }
                val showMiniPlayer = selectedTab != 2 && playerSnap.loadedVideoId != null
                fun navTo(nextTab: Int) {
                    if (nextTab != selectedTab) {
                        val names = arrayOf("BROWSER", "PICKER", "PLAYER", "LIBRARY", "SETTINGS")
                        val fromName = names.getOrElse(selectedTab) { "$selectedTab" }
                        val toName = names.getOrElse(nextTab) { "$nextTab" }
                        com.substream.browser.model.AiTrace.recordEvent("UI", "NAV", kv = "from=$fromName to=$toName")
                        selectedTab = nextTab
                    }
                }
                Row(modifier = Modifier.fillMaxSize()) {
                    MainActivityHelpers.StartupCachePromptDialog()
                    if (isTabletWidth && !hideChrome) {
                        MainNavigationRail(
                            selectedTab = selectedTab,
                            onSelectTab = { navTo(it) },
                            onOpenPlayer = { com.substream.browser.model.AiTrace.recordEvent("UI", "NAV", kv = "from=$selectedTab to=PLAYER"); openPlayerTab() },
                            detectedVideoCount = detectedVideoCount,
                            activeDownloadCount = activeDlCount,
                        )
                    }
                    Scaffold(
                        modifier = Modifier.weight(1f).fillMaxSize(),
                        bottomBar = {
                            if (!hideChrome) {
                                if (isTabletWidth) {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        GlobalProgressChip(
                                            label = globalDlLabel,
                                            progress = globalDlProgress,
                                            onClick = { navTo(if (activeVideoDl != null) 1 else 4) },
                                        )
                                        MiniPlayerBar(
                                            visible = showMiniPlayer,
                                            title = playerSnap.loadedVideoTitle ?: "Active Video",
                                            isPlaying = playerSnap.isPlaying,
                                            isBuffering = playerSnap.isBuffering,
                                            currentPosMs = playerSnap.currentPosMs,
                                            durationMs = playerSnap.durationMs,
                                            bufferedAheadMs = playerSnap.bufferedAheadMs,
                                            onOpenPlayer = { com.substream.browser.model.AiTrace.traceUiClick("mini_expand", { playerCoordinator.uiControlSnapshot(showMiniPlayer) }) { openPlayerTab() } },
                                            onTogglePlayPause = { com.substream.browser.model.AiTrace.traceUiClick("mini_play", { playerCoordinator.uiControlSnapshot(showMiniPlayer) }) { playerCoordinator.togglePlayPause() } },
                                            onStop = { com.substream.browser.model.AiTrace.traceUiClick("mini_close", { playerCoordinator.uiControlSnapshot(selectedTab != 2 && playerEngine.snapshot.value.loadedVideoId != null) }) { playerCoordinator.closeActiveVideo(stopTorrent = { container.torrentStreamManager.stopActiveSession() }) } },
                                        )
                                    }
                                } else {
                                    MainBottomBar(
                                        selectedTab = selectedTab,
                                        onSelectTab = { navTo(it) },
                                        onOpenPlayer = { com.substream.browser.model.AiTrace.traceUiClick("mini_expand", { playerCoordinator.uiControlSnapshot(showMiniPlayer) }) { openPlayerTab() } },
                                        detectedVideoCount = detectedVideoCount,
                                        activeDownloadCount = activeDlCount,
                                        globalDlLabel = globalDlLabel,
                                        globalDlProgress = globalDlProgress,
                                        onClickGlobalDl = { navTo(if (activeVideoDl != null) 1 else 4) },
                                        showMiniPlayer = showMiniPlayer,
                                        miniTitle = playerSnap.loadedVideoTitle ?: "Active Video",
                                        miniIsPlaying = playerSnap.isPlaying,
                                        miniIsBuffering = playerSnap.isBuffering,
                                        miniPosMs = playerSnap.currentPosMs,
                                        miniDurationMs = playerSnap.durationMs,
                                        miniBufferedAheadMs = playerSnap.bufferedAheadMs,
                                        onTogglePlayPause = { com.substream.browser.model.AiTrace.traceUiClick("mini_play", { playerCoordinator.uiControlSnapshot(showMiniPlayer) }) { playerCoordinator.togglePlayPause() } },
                                        onStopPlayer = { com.substream.browser.model.AiTrace.traceUiClick("mini_close", { playerCoordinator.uiControlSnapshot(selectedTab != 2 && playerEngine.snapshot.value.loadedVideoId != null) }) { playerCoordinator.closeActiveVideo(stopTorrent = { container.torrentStreamManager.stopActiveSession() }) } },
                                    )
                                }
                            }
                        },
                    ) { innerPadding ->
                    androidx.compose.foundation.layout.Box(modifier = Modifier.fillMaxSize()) {
                        val isBrowserTab = selectedTab == 0; LaunchedEffect(isBrowserTab, activeTab.id) { runCatching { activeTab.session.setActive(isBrowserTab) } }
                        BrowserScreen(
                            browserManager = browserManager,
                            settings = settings,
                            settingsRepository = settingsRepository,
                            modifier = Modifier
                                .padding(innerPadding)
                                .consumeWindowInsets(innerPadding)
                                .then(if (isBrowserTab) Modifier else Modifier.alpha(0f).zIndex(-1f).clearAndSetSemantics {}.focusProperties { canFocus = false }),
                            detectedVideoCount = mediaState.videos.size,
                            detectedSubCount = mediaState.subtitles.size, isBrowserTab = isBrowserTab,
                            onOpenPlayer = { openPlayerTab() },
                        )
                    when (selectedTab) {
                        0 -> Unit
                        1 -> DownloadsScreen(
                            mediaState = mediaState,
                            settings = settings,
                            settingsRepository = settingsRepository,
                            repository = repository,
                            downloadManager = downloadManager,
                            aiModelManager = aiModelManager,
                            torrentState = torrentState,
                            onRescanPage = { browserManager.rescanPageMedia() },
                            onOpenPlayer = { openPlayerTab() },
                            onStartTorrentStream = { uri -> startTorrentStream(uri) },
                            onStopTorrentStream = { stopActiveTorrent() }, onSelectTorrentFile = { idx -> container.torrentStreamManager.selectVideoFile(idx) },
                            onPlayLocalMedia = { videoUri, title, subPath -> playLocalMedia(videoUri, title, subPath) },
                            modifier = Modifier.padding(innerPadding).consumeWindowInsets(innerPadding),
                        )
                        2 -> PlayerScreen(
                            mediaState = mediaState,
                            settings = settings,
                            settingsRepository = settingsRepository,
                            repository = repository,
                            playerEngine = playerEngine,
                            coordinator = playerCoordinator,
                            resumeStore = resumeStore,
                            downloadManager = downloadManager,
                            tvCastManager = tvCastManager,
                            translator = translator,
                            isFullscreen = isFullscreen,
                            isInPipMode = isInPipMode,
                            onToggleFullscreen = { isFullscreen = it },
                            onEnterPip = { enterPip() },
                            onOpenUrlInBrowser = { url ->
                                browserManager.openInNewTab(url)
                                selectedTab = 0
                            },
                            onStartTorrentStream = { uri -> startTorrentStream(uri) }, torrentState = torrentState, onStopTorrentStream = { stopActiveTorrent() },
                            modifier = if (hideChrome) Modifier.fillMaxSize() else Modifier.padding(innerPadding).consumeWindowInsets(innerPadding),
                        )
                        3 -> LibraryScreen(
                            settings = settings,
                            settingsRepository = settingsRepository,
                            downloadManager = downloadManager,
                            onOpenUrl = { url ->
                                browserManager.loadUrl(url)
                                selectedTab = 0
                            },
                            onOpenInNewTab = { url ->
                                browserManager.openInNewTab(url)
                                selectedTab = 0
                            },
                            onPlayLocalMedia = { videoUri, title, subPath -> playLocalMedia(videoUri, title, subPath) },
                            onOpenCommandPalette = { showCommandPalette = true },
                            modifier = Modifier.padding(innerPadding).consumeWindowInsets(innerPadding),
                        )
                        else -> SettingsScreen(
                            settings = settings,
                            settingsRepository = settingsRepository,
                            mediaState = mediaState,
                            mediaRepository = repository,
                            translator = translator,
                            aiModelManager = aiModelManager,
                            adguardState = adguardState,
                            addonStates = addonStates,
                            onToggleAdGuard = { browserManager.setAdGuardEnabled(it) },
                            onToggleAddon = { key, enabled -> browserManager.toggleAddon(key, enabled) },
                            videoDebugStats = playerSnap.debugStats,
                            modifier = Modifier.padding(innerPadding).consumeWindowInsets(innerPadding),
                        )
                    }
                    }
                }
                }
            }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPipState.value = isInPictureInPictureMode
        if (!isInPictureInPictureMode && lifecycle.currentState == androidx.lifecycle.Lifecycle.State.CREATED && container.isPlayerEngineInitialized()) playerEngine.exoPlayer.pause()
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handleIncomingIntent(intent) }

    private fun handleIncomingIntent(intent: Intent?) {
        val uri = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.data ?: return
        val url = uri.toString()
        if (uri.scheme == "content" && (intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0) runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val mime = intent.type ?: runCatching { contentResolver.getType(uri) }.getOrNull()
        val path = (uri.path ?: url.substringBefore('?').substringBefore('#')).lowercase()
        val isTorrent = url.startsWith("magnet:", true) || path.endsWith(".torrent") || mime.equals("application/x-bittorrent", true)
        val isVideo = mime?.startsWith("video/", true) == true || listOf(".mp4", ".mkv", ".webm", ".avi", ".mov", ".m4v", ".ts").any { path.endsWith(it) }
        when {
            isTorrent -> startTorrentStream(url)
            isVideo -> { repository.addManualVideo(url, uri.lastPathSegment ?: "External Video"); if (::browserManager.isInitialized) browserManager.pauseBrowserMedia(); switchToTab?.invoke(2) }
            (url.startsWith("http://", true) || url.startsWith("https://", true)) && ::browserManager.isInitialized -> browserManager.loadUrl(url)
        }
    }

    private fun stopActiveTorrent() {
        val loadedUrl = repository.state.value.activeVideoId?.let { id ->
            repository.state.value.videos.firstOrNull { it.id == id }?.url
        }
        if (loadedUrl?.startsWith("http://127.0.0.1") == true || loadedUrl?.contains("/torrent_streams/") == true) {
            playerEngine.stopPlaybackAndBuffering()
        }
        container.torrentStreamManager.stopActiveSession()
    }

    private fun startTorrentStream(uriOrMagnet: String) {
        playerEngine.stopPlaybackAndBuffering(); switchToTab?.invoke(1)
        container.torrentStreamManager.openStream(
            uriOrMagnet = uriOrMagnet,
            contentResolver = contentResolver,
            repository = repository,
            onPrimaryReady = { runOnUiThread { switchToTab?.invoke(2) } },
        ) { msg ->
            runOnUiThread { android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show() }
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isInPictureInPictureMode && !isChangingConfigurations && container.isPlayerEngineInitialized() && playerEngine.exoPlayer.playWhenReady) playerEngine.exoPlayer.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (pipReceiverRegistered) { runCatching { unregisterReceiver(pipControlReceiver) }; pipReceiverRegistered = false }
        if (::browserManager.isInitialized && !isChangingConfigurations) browserManager.closeAllSessions()
        if (isFinishing && !isChangingConfigurations) com.substream.browser.data.StorageHygiene.clearRuntimeCachesAsync(applicationContext)
        if (::browserManager.isInitialized) browserManager.apply { onPageVisited = { _, _ -> }; onActiveTabClosed = {}; onTorrentLinkClicked = {} }
        // PlayerEngine is process-scoped: never release() it here (relaunch would reuse a dead ExoPlayer).
        if (!isChangingConfigurations && isFinishing && container.isPlayerEngineInitialized()) playerEngine.stopPlaybackAndBuffering()
    }
}
