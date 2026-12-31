package com.substream.browser.player

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.provider.OpenableColumns
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import com.substream.browser.data.AppSettings
import com.substream.browser.data.MediaSessionRepository
import com.substream.browser.data.PlaybackResumeStore
import com.substream.browser.data.SettingsRepository
import com.substream.browser.model.MediaSessionState
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.SubtitleDisplayMode
import com.substream.browser.model.TargetLanguage
import com.substream.browser.settings.SubtitleStyleControls
import com.substream.browser.subtitle.KeylessGoogleTranslator
import com.substream.browser.subtitle.SubtitleCleaner
import com.substream.browser.subtitle.SubtitleExporter
import com.substream.browser.subtitle.SubtitleLoader
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.URLEncoder
import java.util.Locale

// AI-NOTE: Main Player tab composable (state + gesture + layout wiring). Dialogs/sheets/slider live in
// PlayerModalDialogs.kt, PlayerToolsSheet.kt, PlayerQualitySheet.kt, PlayerTimeline.kt, PlayerModels.kt.
// Invariants: SURFACE_TYPE_TEXTURE_VIEW + VideoScaleMode.FIT default; never seek ExoPlayer from slider drag.


@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun PlayerScreen(
    mediaState: MediaSessionState,
    settings: AppSettings,
    settingsRepository: SettingsRepository,
    repository: MediaSessionRepository,
    playerEngine: PlayerEngine,
    coordinator: PlayerCoordinator,
    resumeStore: PlaybackResumeStore,
    downloadManager: com.substream.browser.data.OfflineDownloadManager,
    tvCastManager: TvCastManager,
    translator: KeylessGoogleTranslator,
    isFullscreen: Boolean,
    isInPipMode: Boolean,
    onToggleFullscreen: (Boolean) -> Unit,
    onEnterPip: () -> Unit,
    onOpenUrlInBrowser: (String) -> Unit,
    onStartTorrentStream: (String) -> Unit = {},
    onStopTorrentStream: () -> Unit = {},
    torrentState: com.substream.browser.data.TorrentSessionState? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val playerSnap by playerEngine.snapshot.collectAsStateWithLifecycle()
    val exoPlayer = playerEngine.exoPlayer

    var chosenVideoId by rememberSaveable { mutableStateOf<String?>(null) }
    var chosenSubId by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(mediaState.activeVideoId) {
        val active = mediaState.activeVideoId
        if (active != null && active != chosenVideoId) chosenVideoId = active
    }
    val repoSelectedSubId = remember(mediaState.subtitles) {
        mediaState.subtitles.firstOrNull { it.isSelected }?.id
    }
    LaunchedEffect(repoSelectedSubId) {
        if (repoSelectedSubId != null && repoSelectedSubId != chosenSubId) chosenSubId = repoSelectedSubId
    }

    val selectedVideo = remember(mediaState.videos, chosenVideoId, playerSnap.loadedVideoId) {
        mediaState.videos.firstOrNull { it.id == chosenVideoId }
            ?: mediaState.videos.firstOrNull { it.id == playerSnap.loadedVideoId }
            ?: mediaState.bestVideo
    }
    val selectedSubtitle = remember(mediaState.subtitles, mediaState.selectedSubtitleId, mediaState.subtitlesDisabledByUser, chosenSubId) {
        if (mediaState.subtitlesDisabledByUser) null
        else (mediaState.subtitles.firstOrNull { it.id == chosenSubId } ?: mediaState.bestSubtitle)
    }

    val pageHost = remember(mediaState.currentUrl) {
        runCatching { android.net.Uri.parse(mediaState.currentUrl).host?.lowercase().orEmpty() }.getOrDefault("")
    }
    var targetLangCode by rememberSaveable(settings.defaultTargetLangCode, pageHost) {
        mutableStateOf(settings.domainPreferences[pageHost]?.targetLangCode ?: settings.defaultTargetLangCode)
    }
    val targetLang = remember(targetLangCode) {
        TargetLanguage.supported.firstOrNull { it.code == targetLangCode } ?: TargetLanguage.supported.first()
    }
    var displayMode by remember(settings.defaultDisplayMode) {
        mutableStateOf(settings.defaultDisplayMode)
    }

    val cues = playerSnap.cues
    var liveEmbeddedTranslated by remember { mutableStateOf<String?>(null) }
    val coordState by coordinator.uiState.collectAsStateWithLifecycle()
    val pipelineStatus by coordinator.pipelineStatus.collectAsStateWithLifecycle()
    val isTranslating = coordState.isTranslating
    val translateProgress = coordState.translateProgress
    val statusMessage = coordState.statusMessage
    val asrEnabled = coordState.asrEnabled
    val asrPartialText = coordState.asrPartialText
    val asrPartialTranslated = coordState.asrPartialTranslated

    val isPlaying = playerSnap.isPlaying
    val isBuffering = playerSnap.isBuffering
    val progress = remember(playerSnap.currentPosMs, playerSnap.bufferedPosMs, playerSnap.bufferedAheadMs, playerSnap.durationMs) {
        PlayerProgressState.from(playerSnap)
    }
    val currentPosMs = progress.currentPosMs
    val bufferedPosMs = progress.bufferedPosMs
    val bufferedAheadMs = progress.bufferedAheadMs
    val durationMs = progress.durationMs
    val currentTracks = playerSnap.currentTracks
    val playbackSpeed = playerSnap.playbackSpeed
    val liveEmbeddedCue = playerSnap.liveEmbeddedCue
    var subOffsetMs by rememberSaveable { mutableLongStateOf(0L) }

    var isScreenLocked by remember { mutableStateOf(false) }
    var nightModeEnabled by rememberSaveable { mutableStateOf(false) }
    var quickBarExpanded by rememberSaveable { mutableStateOf(false) }
    var abStartMs by rememberSaveable { mutableStateOf<Long?>(null) }; var abEndMs by rememberSaveable { mutableStateOf<Long?>(null) }
    var fastSeekEnabled by rememberSaveable { mutableStateOf(true) }; var isAudioMuted by rememberSaveable { mutableStateOf(false) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { (context as? Activity)?.window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = -1f } } } }
    LaunchedEffect(currentPosMs, abStartMs, abEndMs) {
        val a = abStartMs; val b = abEndMs
        if (a != null && b != null && b > a + 500L && currentPosMs >= b) exoPlayer.seekTo(a)
    }
    var sleepTimerRemainingSec by rememberSaveable { mutableIntStateOf(0) }
    var showToolsSheet by remember { mutableStateOf(false) }
    var showCastDialog by remember { mutableStateOf(false) }
    var isScanningCast by remember { mutableStateOf(false) }
    var castDevices by remember { mutableStateOf<List<TvCastDevice>>(emptyList()) }
    var activeCastStatus by remember { mutableStateOf<String?>(null) }
    var showDirectUrlDialog by remember { mutableStateOf(false) }
    var directUrlDraft by remember { mutableStateOf("") }
    var videoZoom by remember { mutableFloatStateOf(1f) }
    var subtitleSearchQuery by rememberSaveable { mutableStateOf("") }
    var playerSubTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Controls, 1 = Subtitles
    var autoFollowCue by rememberSaveable { mutableStateOf(true) }
    var ttsEnabled by rememberSaveable { mutableStateOf(false) }
    var bookmarkedCueIndices by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var showBookmarkedOnly by remember { mutableStateOf(false) }
    var editingCue by remember { mutableStateOf<SubtitleCue?>(null) }
    var editOrigDraft by remember { mutableStateOf("") }
    var editTransDraft by remember { mutableStateOf("") }
    var lookupCueText by remember { mutableStateOf<String?>(null) }
    var selectedLookupWord by remember { mutableStateOf<String?>(null) }
    var lookupWordTranslation by remember { mutableStateOf<String?>(null) }

    val asrPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            coordinator.setAsrEnabled(true)
        } else {
            Toast.makeText(context, "Microphone permission is needed for Voice-to-Subtitle", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(currentPosMs) { coordinator.onPositionTick(currentPosMs) }
    LaunchedEffect(asrEnabled) {
        playerEngine.whisperAudioTap.setWindowSeconds(coordinator.whisperEngine.tuningConfig().whisperWindowSec)
    }
    LaunchedEffect(asrEnabled, targetLang.code, selectedVideo?.id, settings.translationEngineMode) {
        coordinator.syncAsrSession(
            enabled = asrEnabled,
            video = selectedVideo,
            targetLangCode = targetLang.code,
            engineMode = settings.translationEngineMode,
            glossary = settings.parsedGlossary(),
            onWhisperTrackSelected = { chosenSubId = it },
        )
    }

    val localVideoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val name = queryDisplayName(context, uri) ?: "Local Video"
            if (name.endsWith(".torrent", ignoreCase = true)) {
                onStartTorrentStream(uri.toString())
            } else {
                val ext = name.substringAfterLast('.', "mp4").lowercase()
                val added = repository.addManualVideo(uri.toString(), name, ext)
                chosenVideoId = added.id
                Toast.makeText(context, "Opened $name", Toast.LENGTH_SHORT).show()
            }
        }.onFailure { err ->
            Toast.makeText(context, "Could not open video: ${err.message}", Toast.LENGTH_SHORT).show()
        }
    }

    val localSubLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
            val text = com.substream.browser.subtitle.SubtitleCharsetDecoder.decodeBytes(bytes)
            if (text.isBlank()) error("Empty subtitle file")
            val name = queryDisplayName(context, uri) ?: "local.srt"
            val ext = name.substringAfterLast('.', "vtt").lowercase()
            val added = repository.addLocalSubtitle(label = name, format = ext, content = text)
            chosenSubId = added.id
            Toast.makeText(context, "Loaded $name", Toast.LENGTH_SHORT).show()
        }.onFailure { err ->
            Toast.makeText(context, "Could not load file: ${err.message}", Toast.LENGTH_SHORT).show()
        }
    }

    var showOverlayHud by remember { mutableStateOf(true) }
    var seekFeedback by remember { mutableStateOf<String?>(null) }

    var showVideoMenu by remember { mutableStateOf(false) }
    var showSubMenu by remember { mutableStateOf(false) }
    var showLangMenu by remember { mutableStateOf(false) }
    var showSpeedMenu by remember { mutableStateOf(false) }
    var showExportMenu by remember { mutableStateOf(false) }
    var showStyleSheet by remember { mutableStateOf(false) }
    var showQualitySheet by remember { mutableStateOf(false) }
    var videoScaleMode by remember { mutableStateOf(VideoScaleMode.FIT) }

    var resumedFromMs by remember { mutableStateOf<Long?>(null) }
    val resumeKey = remember(selectedVideo?.id, mediaState.currentUrl) {
        val v = selectedVideo
        when {
            v == null -> ""
            v.url.startsWith("http://127.0.0.1") -> "torrent:${v.url.substringAfterLast('/')}"
            v.source == "local-file" || v.source == "direct-url" -> v.url
            else -> mediaState.currentUrl.ifBlank { v.url }
        }
    }

    // Surface playback errors in status bar
    LaunchedEffect(playerSnap.lastErrorMessage) {
        val err = playerSnap.lastErrorMessage
        if (!err.isNullOrBlank()) {
            coordinator.setStatusMessage(err)
        }
    }

    // Auto-fallback to next detected stream on HTTP 401/403/404
    LaunchedEffect(playerSnap.fallbackSuggestionVideoId) {
        val nextId = playerSnap.fallbackSuggestionVideoId ?: return@LaunchedEffect
        playerEngine.clearFallbackSuggestion()
        chosenVideoId = nextId
        Toast.makeText(context, "Stream failed — auto-switching to next stream...", Toast.LENGTH_SHORT).show()
    }

    // Translate embedded HLS/DASH/CEA-608 cues if no external subtitle is loaded
    LaunchedEffect(liveEmbeddedCue, cues.isEmpty(), targetLang.code) {
        if (cues.isEmpty() && !liveEmbeddedCue.isNullOrBlank()) {
            val raw = runCatching { translator.translateSingleLine(liveEmbeddedCue, targetLang.code) }
                .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; com.substream.browser.model.AiTrace.log("SUB_EMBED_TR_ERR", it.message ?: "failed") }
                .getOrNull()
            liveEmbeddedTranslated = raw?.let { SubtitleCleaner.balanceLines(it) }
        } else {
            liveEmbeddedTranslated = null
        }
    }

    val scannedLocalSubVideos = remember { mutableSetOf<String>() }
    LaunchedEffect(selectedVideo?.id) {
        val video = selectedVideo ?: return@LaunchedEffect
        val isLocal = video.url.startsWith("content://") || video.url.startsWith("file://")
        if (!isLocal || video.url.contains("/torrent_streams/") || !scannedLocalSubVideos.add(video.id)) return@LaunchedEffect
        val matches = com.substream.browser.subtitle.LocalSubtitleMatcher.findForVideo(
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
                    if (preferredId == null && cand.langCode != targetLang.code) {
                        preferredId = added.id
                    }
                }
            }
            val pickId = preferredId ?: firstAddedId
            if (pickId != null && chosenSubId == null && !mediaState.subtitlesDisabledByUser) {
                chosenSubId = pickId
            }
            Toast.makeText(context, "Found ${matches.size} local subtitle(s)", Toast.LENGTH_SHORT).show()
        }
    }

    // Load video into persistent PlayerEngine (with Auto-Resume from saved position!)
    LaunchedEffect(selectedVideo?.id, selectedVideo?.companionAudioUrl) {
        val video = selectedVideo ?: return@LaunchedEffect
        com.substream.browser.model.AiTrace.log(
            "LINK_PLAYER_VIDEO",
            "type=${video.streamType} src=${video.source} action=${if (video.streamType == "torrent") "open_torrent" else "load_engine"}",
        )
        if (video.streamType == "torrent") {
            // Never auto-start a fallback .torrent/.magnet from LaunchedEffect;
            // explicit user clicks start torrents via DownloadsScreen / MainActivity.
            return@LaunchedEffect
        }
        if (!video.url.startsWith("http://127.0.0.1") && !video.url.contains("/torrent_streams/") &&
            (video.id == chosenVideoId || video.id == mediaState.activeVideoId)
        ) {
            onStopTorrentStream()
        }
        val meta = resumeStore.getMeta(resumeKey)
        val savedPos = if (mediaState.lastPlayingPositionMs > 0L) {
            mediaState.lastPlayingPositionMs
        } else {
            meta.positionMs
        }
        if (savedPos > 0L) {
            subOffsetMs = meta.subOffsetMs
        }
        if (chosenSubId == null && !mediaState.subtitlesDisabledByUser && meta.subLang.isNotBlank()) {
            mediaState.subtitles.firstOrNull { it.lang.equals(meta.subLang, ignoreCase = true) }?.id?.let {
                chosenSubId = it
            }
        }
        resumedFromMs = if (playerSnap.loadedVideoId != video.id && savedPos > 5_000L && mediaState.lastPlayingPositionMs == 0L) {
            savedPos
        } else null
        playerEngine.loadVideoIfNeeded(
            video = video,
            startPosMs = savedPos,
            autoPlay = true,
        )
    }

    // Periodically persist playback position for Auto-Resume (every ~5s while playing)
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

    // Adaptive buffer sizing + optional auto-pause while buffering / caching / translating (reactive, with 3s/8s hysteresis)
    var autoPausedByBufferGuard by remember { mutableStateOf(false) }
    PlayerAdaptiveBufferEffect(
        selectedVideo = selectedVideo,
        settings = settings,
        playerEngine = playerEngine,
        coordinator = coordinator,
        onAutoPausedChange = { autoPausedByBufferGuard = it },
        autoPausedByBufferGuard = { autoPausedByBufferGuard },
    )

    // Sleep timer countdown
    LaunchedEffect(sleepTimerRemainingSec) {
        if (sleepTimerRemainingSec > 0) {
            delay(1000)
            val next = sleepTimerRemainingSec - 1
            sleepTimerRemainingSec = next
            if (next == 0) {
                playerEngine.stopPlaybackAndBuffering()
                Toast.makeText(context, "Sleep timer finished — playback stopped.", Toast.LENGTH_LONG).show()
            }
        }
    }

    // Auto-hide HUD in fullscreen after 3.5 seconds while playing
    LaunchedEffect(isFullscreen, showOverlayHud, isPlaying) {
        if (isFullscreen && showOverlayHud && isPlaying) { delay(3500); showOverlayHud = false }
    }

    // Exit screen lock, reset pinch-to-zoom, and restore HUD when leaving fullscreen
    LaunchedEffect(isFullscreen) { if (!isFullscreen) { isScreenLocked = false; videoZoom = 1f; showOverlayHud = true } }
    LaunchedEffect(playerSnap.loadedVideoId) { if (playerSnap.loadedVideoId != null) showOverlayHud = true }

    // Clear double-tap / gesture feedback pill shortly after appearing
    LaunchedEffect(seekFeedback) { if (seekFeedback != null) { delay(800); seekFeedback = null } }

    val subInlineLen = selectedSubtitle?.inlineContent?.length ?: 0
    LaunchedEffect(selectedSubtitle?.id, subInlineLen, settings.cleanSubtitleAds) {
        val track = selectedSubtitle
        val subKey = track?.let { "${it.id}:$subInlineLen:${settings.cleanSubtitleAds}" }
        com.substream.browser.model.AiTrace.log("LINK_PLAYER_SUB", if (track == null) "cleared" else "fmt=${track.format} src=${track.source} lang=${track.lang} inline=${subInlineLen}B")
        coordinator.loadAndTranslateSubtitle(track, subKey, settings.cleanSubtitleAds, settings.autoTranslate, targetLang.code, settings.parsedGlossary(), settings.translationEngineMode)
    }

    val effectiveSubPosMs = (currentPosMs + subOffsetMs).coerceAtLeast(0L)
    val activeCue = remember(cues, effectiveSubPosMs) {
        findActiveCueBinary(cues, effectiveSubPosMs)
    }

    PlayerTtsEffect(
        context = context,
        ttsEnabled = ttsEnabled,
        onTtsEnabledChange = { ttsEnabled = it },
        activeCue = activeCue,
        isPlaying = isPlaying,
        targetLangCode = targetLang.code,
    )

    val expandedVideo = isFullscreen || isInPipMode

    Column(modifier = modifier.fillMaxSize()) {
        // Video Surface + Gestures (tap HUD, double-tap seek ±10s, hold for 2x speed, horizontal scrub, vertical brightness/volume, pinch zoom)
        PlayerSection {
            PlayerVideoSurfaceBox(
                context = context,
                exoPlayer = exoPlayer,
                playerEngine = playerEngine,
                playerSnap = playerSnap,
                settings = settings,
                torrentState = torrentState,
                expandedVideo = expandedVideo,
                isFullscreen = isFullscreen,
                isInPipMode = isInPipMode,
                isScreenLocked = isScreenLocked,
                showOverlayHud = showOverlayHud,
                onToggleHud = { showOverlayHud = !showOverlayHud },
                playbackSpeed = playbackSpeed,
                durationMs = durationMs,
                currentPosMs = currentPosMs,
                bufferedAheadMs = bufferedAheadMs,
                isBuffering = isBuffering,
                videoZoom = videoZoom,
                onVideoZoomChange = { videoZoom = it },
                videoScaleMode = videoScaleMode,
                nightModeEnabled = nightModeEnabled,
                resumedFromMs = resumedFromMs,
                onClearResumedFrom = { resumedFromMs = null },
                onStartFresh = {
                    resumedFromMs = null
                    exoPlayer.seekTo(0L)
                    scope.launch { resumeStore.savePosition(resumeKey, 0L, durationMs) }
                },
                seekFeedback = seekFeedback,
                onSeekFeedback = { seekFeedback = it },
                showSubtitles = asrEnabled || !mediaState.subtitlesDisabledByUser,
                displayMode = displayMode,
                originalSubText = if (asrEnabled && asrPartialText != null) asrPartialText else (activeCue?.text ?: asrPartialText ?: liveEmbeddedCue),
                translatedSubText = if (asrEnabled && asrPartialText != null) asrPartialTranslated else (activeCue?.translatedText ?: asrPartialTranslated ?: liveEmbeddedTranslated),
                isTranslatedRtl = targetLang.isRtl,
                pipelineStatus = pipelineStatus,
                selectedSubtitle = selectedSubtitle,
                cues = cues,
                activeCue = activeCue,
                subOffsetMs = subOffsetMs,
                debugLogs = mediaState.debugLogs,
                onDismissDebugHud = { scope.launch { settingsRepository.setShowVideoDebugStats(false) } },
            ) {
                PlayerOverlayHud(
                    context = context,
                    exoPlayer = exoPlayer,
                    playerEngine = playerEngine,
                    loadedVideoId = playerSnap.loadedVideoId,
                    pageTitle = mediaState.pageTitle,
                    isFullscreen = isFullscreen,
                    isInPipMode = isInPipMode,
                    isScreenLocked = isScreenLocked,
                    onScreenLockedChange = { isScreenLocked = it },
                    showOverlayHud = showOverlayHud,
                    onShowOverlayHudChange = { showOverlayHud = it },
                    quickBarExpanded = quickBarExpanded,
                    onToggleQuickBar = { quickBarExpanded = !quickBarExpanded },
                    abStartMs = abStartMs,
                    abEndMs = abEndMs,
                    onSetAbLoop = { a, b -> abStartMs = a; abEndMs = b },
                    isSwDecoder = playerSnap.preferSoftwareDecoder,
                    onToggleDecoder = {
                        val nextSw = !playerSnap.preferSoftwareDecoder
                        playerEngine.setPreferSoftwareDecoder(nextSw)
                        scope.launch { settingsRepository.setPreferSoftwareDecoder(nextSw) }
                    },
                    nightModeEnabled = nightModeEnabled,
                    onToggleNightMode = { nightModeEnabled = !nightModeEnabled },
                    isAudioMuted = isAudioMuted,
                    onToggleMute = { isAudioMuted = !isAudioMuted; exoPlayer.volume = if (isAudioMuted) 0f else 1f },
                    fastSeekEnabled = fastSeekEnabled,
                    onToggleFastSeek = { fastSeekEnabled = !fastSeekEnabled },
                    videoScaleMode = videoScaleMode,
                    onCycleScaleMode = {
                        val entries = VideoScaleMode.entries
                        videoScaleMode = entries[(videoScaleMode.ordinal + 1) % entries.size]
                        Toast.makeText(context, "Aspect: ${videoScaleMode.label}", Toast.LENGTH_SHORT).show()
                    },
                    showSpeedMenu = showSpeedMenu,
                    onShowSpeedMenuChange = { showSpeedMenu = it },
                    onShowQualitySheet = { showQualitySheet = true },
                    onShowToolsSheet = { showToolsSheet = true },
                    onEnterPip = onEnterPip,
                    onToggleFullscreen = onToggleFullscreen,
                    isPlaying = isPlaying,
                    isBuffering = isBuffering,
                    currentPosMs = currentPosMs,
                    bufferedPosMs = bufferedPosMs,
                    bufferedAheadMs = bufferedAheadMs,
                    durationMs = durationMs,
                    playbackSpeed = playbackSpeed,
                    onSeekFeedback = { seekFeedback = it },
                )
            }
        }

        if (expandedVideo) return@Column

        PipelineStatusBar(status = pipelineStatus, videoAheadMs = bufferedAheadMs, onPlayAnyway = { coordinator.playAnyway() })

        PlayerSection {
        PlayerPortraitControls(
            exoPlayer = exoPlayer,
            playerEngine = playerEngine,
            loadedVideoId = playerSnap.loadedVideoId,
            isPlaying = isPlaying,
            currentPosMs = currentPosMs,
            bufferedPosMs = bufferedPosMs,
            bufferedAheadMs = bufferedAheadMs,
            durationMs = durationMs,
            playbackSpeed = playbackSpeed,
            sleepTimerRemainingSec = sleepTimerRemainingSec,
            onSeekFeedback = { seekFeedback = it },
            onEnterFullscreen = { onToggleFullscreen(true) },
        )

        // 2-Tab Portrait Layout: Controls vs full-height synced Subtitles list
        androidx.compose.material3.PrimaryTabRow(
            selectedTabIndex = playerSubTab,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Tab(
                selected = playerSubTab == 0,
                onClick = { playerSubTab = 0 },
                text = { Text("Controls", maxLines = 1) },
            )
            Tab(
                selected = playerSubTab == 1,
                onClick = { playerSubTab = 1 },
                text = {
                    val countLabel = if (cues.isNotEmpty()) " (${cues.size})" else ""
                    Text("Subtitles$countLabel", maxLines = 1)
                },
            )
        }

        val cueListState = rememberLazyListState()
        val visibleCues = remember(cues, subtitleSearchQuery, showBookmarkedOnly, bookmarkedCueIndices) {
            val base = if (showBookmarkedOnly) cues.filter { it.index in bookmarkedCueIndices } else cues
            val q = subtitleSearchQuery.trim()
            if (q.isEmpty()) base
            else base.filter {
                it.text.contains(q, ignoreCase = true) ||
                    (it.translatedText?.contains(q, ignoreCase = true) == true)
            }
        }
        val focusCueIndex = remember(activeCue, cues, effectiveSubPosMs) {
            activeCue?.index ?: cues.lastOrNull { it.startMs <= effectiveSubPosMs }?.index
        }

        // Auto-center the currently spoken (or most recent) cue in the middle of the 3-cue viewport
        LaunchedEffect(playerSubTab, focusCueIndex, autoFollowCue, subtitleSearchQuery, showBookmarkedOnly) {
            if (playerSubTab == 1 && autoFollowCue && subtitleSearchQuery.isBlank() && !showBookmarkedOnly && focusCueIndex != null) {
                val listPos = visibleCues.indexOfFirst { it.index == focusCueIndex }
                if (listPos >= 0) {
                    cueListState.animateScrollToItem((listPos - 1).coerceAtLeast(0))
                }
            }
        }

        if (playerSubTab == 0) {
            PlayerControlsTab(
                context = context,
                videos = mediaState.videos,
                selectedVideo = selectedVideo,
                onSelectVideo = { id ->
                    chosenVideoId = id
                    repository.selectVideo(id)
                },
                subtitles = mediaState.subtitles,
                selectedSubtitle = selectedSubtitle,
                onSelectSubtitle = { id ->
                    chosenSubId = id
                    repository.selectSubtitle(id)
                },
                onOpenLocalSubtitle = { localSubLauncher.launch(arrayOf("text/*", "application/x-subrip", "*/*")) },
                targetLang = targetLang,
                onSelectTargetLang = { newCode ->
                    targetLangCode = newCode
                    if (pageHost.isNotBlank()) {
                        scope.launch {
                            settingsRepository.saveDomainPreference(
                                pageHost,
                                settings.domainPreferences[pageHost]?.desktopMode,
                                newCode,
                            )
                        }
                    }
                    if ((isTranslating || settings.autoTranslate) && cues.isNotEmpty()) {
                        val newLang = TargetLanguage.supported.firstOrNull { it.code == newCode } ?: TargetLanguage.supported.first()
                        coordinator.retranslateCurrentCues(
                            cues = cues,
                            targetLangCode = newLang.code,
                            sourceLangCode = selectedSubtitle?.lang ?: "auto",
                            trackCacheId = selectedSubtitle?.url,
                            glossary = settings.parsedGlossary(),
                            engineMode = settings.translationEngineMode,
                            targetDisplayName = newLang.displayName,
                        )
                    }
                },
                isTranslating = isTranslating,
                translateProgress = translateProgress,
                statusMessage = statusMessage,
                cues = cues,
                onTranslate = {
                    coordinator.retranslateCurrentCues(
                        cues = cues,
                        targetLangCode = targetLang.code,
                        sourceLangCode = selectedSubtitle?.lang ?: "auto",
                        trackCacheId = selectedSubtitle?.url,
                        glossary = settings.parsedGlossary(),
                        engineMode = settings.translationEngineMode,
                        targetDisplayName = targetLang.displayName,
                    )
                },
                onCancelTranslation = { coordinator.cancelTranslation() },
                pageTitle = mediaState.pageTitle,
                displayMode = displayMode,
                onSelectDisplayMode = { displayMode = it },
                onOpenStyleSheet = { showStyleSheet = true },
                subOffsetMs = subOffsetMs,
                onChangeSubOffset = { subOffsetMs = it },
                onUpdateCues = { playerEngine.updateCues(it) },
                downloadManager = downloadManager,
                settings = settings,
                isGoogleCoolingDown = translator.isCoolingDown(),
                modifier = Modifier.weight(1f),
            )
        } else {
            PlayerSubtitleListTab(
                context = context,
                exoPlayer = exoPlayer,
                cues = cues,
                visibleCues = visibleCues,
                activeCue = activeCue,
                focusCueIndex = focusCueIndex,
                cueListState = cueListState,
                subtitleSearchQuery = subtitleSearchQuery,
                onSearchQueryChange = { subtitleSearchQuery = it },
                bookmarkedCueIndices = bookmarkedCueIndices,
                onToggleBookmark = { idx ->
                    bookmarkedCueIndices = if (idx in bookmarkedCueIndices) bookmarkedCueIndices - idx else bookmarkedCueIndices + idx
                },
                showBookmarkedOnly = showBookmarkedOnly,
                onToggleBookmarkedOnly = { showBookmarkedOnly = !showBookmarkedOnly },
                autoFollowCue = autoFollowCue,
                onToggleAutoFollow = { autoFollowCue = !autoFollowCue },
                targetLangCode = targetLang.code,
                effectiveSubPosMs = effectiveSubPosMs,
                currentPosMs = currentPosMs,
                subOffsetMs = subOffsetMs,
                onSubOffsetChange = { subOffsetMs = it },
                onEditCue = { cue ->
                    autoPausedByBufferGuard = false; coordinator.onUserPaused(); exoPlayer.pause()
                    editingCue = cue; editOrigDraft = cue.text; editTransDraft = cue.translatedText.orEmpty()
                },
                onLookupCue = { text ->
                    autoPausedByBufferGuard = false; coordinator.onUserPaused(); exoPlayer.pause()
                    lookupCueText = text; selectedLookupWord = null; lookupWordTranslation = null
                },
                modifier = Modifier.weight(1f),
            )
        }
        }
    }

    PlayerSection {
        PlayerDialogsHost(
            context = context,
            scope = scope,
            exoPlayer = exoPlayer,
            playerSnap = playerSnap,
            playerEngine = playerEngine,
            coordinator = coordinator,
            repository = repository,
            settings = settings,
            settingsRepository = settingsRepository,
            downloadManager = downloadManager,
            tvCastManager = tvCastManager,
            translator = translator,
            selectedVideo = selectedVideo,
            pageTitle = mediaState.pageTitle,
            cues = cues,
            currentTracks = currentTracks,
            displayMode = displayMode,
            targetLang = targetLang,
            showStyleSheet = showStyleSheet,
            onDismissStyleSheet = { showStyleSheet = false },
            showQualitySheet = showQualitySheet,
            onDismissQualitySheet = { showQualitySheet = false },
            showToolsSheet = showToolsSheet,
            onDismissToolsSheet = { showToolsSheet = false },
            ttsEnabled = ttsEnabled,
            onTtsEnabledChange = { ttsEnabled = it },
            nightModeEnabled = nightModeEnabled,
            onNightModeChange = { nightModeEnabled = it },
            sleepTimerRemainingSec = sleepTimerRemainingSec,
            onSleepTimerChange = { sleepTimerRemainingSec = it },
            asrEnabled = asrEnabled,
            onRequestAsrPermission = { asrPermLauncher.launch(android.Manifest.permission.RECORD_AUDIO) },
            onOpenLocalVideo = { localVideoLauncher.launch(arrayOf("video/*", "application/x-bittorrent")) },
            showCastDialog = showCastDialog,
            onShowCastDialogChange = { showCastDialog = it },
            activeCastStatus = activeCastStatus,
            onActiveCastStatusChange = { activeCastStatus = it },
            isScanningCast = isScanningCast,
            onScanningCastChange = { isScanningCast = it },
            castDevices = castDevices,
            onCastDevicesChange = { castDevices = it },
            editingCue = editingCue,
            onDismissEditCue = { editingCue = null },
            editOrigDraft = editOrigDraft,
            onEditOrigDraftChange = { editOrigDraft = it },
            editTransDraft = editTransDraft,
            onEditTransDraftChange = { editTransDraft = it },
            showDirectUrlDialog = showDirectUrlDialog,
            onShowDirectUrlDialogChange = { showDirectUrlDialog = it },
            directUrlDraft = directUrlDraft,
            onDirectUrlDraftChange = { directUrlDraft = it },
            onSelectVideoId = { chosenVideoId = it },
            onStartTorrentStream = onStartTorrentStream,
            lookupCueText = lookupCueText,
            onDismissLookup = {
                lookupCueText = null
                selectedLookupWord = null
                lookupWordTranslation = null
            },
            selectedLookupWord = selectedLookupWord,
            onSelectedLookupWordChange = { selectedLookupWord = it },
            lookupWordTranslation = lookupWordTranslation,
            onLookupWordTranslationChange = { lookupWordTranslation = it },
            onOpenUrlInBrowser = onOpenUrlInBrowser,
        )
    }
}
