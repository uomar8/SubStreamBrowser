package com.substream.browser.player

import android.content.Context
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.substream.browser.data.AppSettings
import com.substream.browser.data.MediaSessionRepository
import com.substream.browser.data.OfflineDownloadManager
import com.substream.browser.data.SettingsRepository
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.SubtitleDisplayMode
import com.substream.browser.model.TargetLanguage
import com.substream.browser.model.VideoStream
import com.substream.browser.settings.SubtitleStyleControls
import com.substream.browser.subtitle.KeylessGoogleTranslator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Hosts player bottom sheets (Subtitle Appearance, Quality, Tools) and modal dialogs
 * (Cast, Cue Editor, Direct URL, Word Lookup). Isolated from PlayerScreen layout tree.
 */
@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerDialogsHost(
    context: Context,
    scope: CoroutineScope,
    exoPlayer: ExoPlayer,
    playerSnap: PlayerSnapshot,
    playerEngine: PlayerEngine,
    coordinator: PlayerCoordinator,
    repository: MediaSessionRepository,
    settings: AppSettings,
    settingsRepository: SettingsRepository,
    downloadManager: OfflineDownloadManager,
    tvCastManager: TvCastManager,
    translator: KeylessGoogleTranslator,
    selectedVideo: VideoStream?,
    pageTitle: String,
    cues: List<SubtitleCue>,
    currentTracks: Tracks,
    displayMode: SubtitleDisplayMode,
    targetLang: TargetLanguage,
    showStyleSheet: Boolean,
    onDismissStyleSheet: () -> Unit,
    showQualitySheet: Boolean,
    onDismissQualitySheet: () -> Unit,
    showToolsSheet: Boolean,
    onDismissToolsSheet: () -> Unit,
    ttsEnabled: Boolean,
    onTtsEnabledChange: (Boolean) -> Unit,
    nightModeEnabled: Boolean,
    onNightModeChange: (Boolean) -> Unit,
    sleepTimerRemainingSec: Int,
    onSleepTimerChange: (Int) -> Unit,
    asrEnabled: Boolean,
    onRequestAsrPermission: () -> Unit,
    onOpenLocalVideo: () -> Unit,
    showCastDialog: Boolean,
    onShowCastDialogChange: (Boolean) -> Unit,
    activeCastStatus: String?,
    onActiveCastStatusChange: (String?) -> Unit,
    isScanningCast: Boolean,
    onScanningCastChange: (Boolean) -> Unit,
    castDevices: List<TvCastDevice>,
    onCastDevicesChange: (List<TvCastDevice>) -> Unit,
    editingCue: SubtitleCue?,
    onDismissEditCue: () -> Unit,
    editOrigDraft: String,
    onEditOrigDraftChange: (String) -> Unit,
    editTransDraft: String,
    onEditTransDraftChange: (String) -> Unit,
    showDirectUrlDialog: Boolean,
    onShowDirectUrlDialogChange: (Boolean) -> Unit,
    directUrlDraft: String,
    onDirectUrlDraftChange: (String) -> Unit,
    onSelectVideoId: (String) -> Unit,
    onStartTorrentStream: (String) -> Unit,
    lookupCueText: String?,
    onDismissLookup: () -> Unit,
    selectedLookupWord: String?,
    onSelectedLookupWordChange: (String?) -> Unit,
    lookupWordTranslation: String?,
    onLookupWordTranslationChange: (String?) -> Unit,
    onOpenUrlInBrowser: (String) -> Unit,
) {
    if (showStyleSheet) {
        AdaptiveSheetContainer(onDismiss = onDismissStyleSheet) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "Subtitle Appearance",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
                SubtitleStyleControls(
                    settings = settings,
                    settingsRepository = settingsRepository,
                    isRtlPreview = targetLang.isRtl,
                    showPreview = true,
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (showQualitySheet) {
        PlayerQualitySheet(
            currentTracks = currentTracks,
            exoPlayer = exoPlayer,
            onDismiss = onDismissQualitySheet,
        )
    }

    if (showToolsSheet) {
        PlayerToolsSheet(
            playerSnap = playerSnap,
            playerEngine = playerEngine,
            settings = settings,
            settingsRepository = settingsRepository,
            whisperEngine = coordinator.whisperEngine,
            selectedVideo = selectedVideo,
            pageTitle = pageTitle,
            cues = cues,
            displayMode = displayMode,
            downloadManager = downloadManager,
            ttsEnabled = ttsEnabled,
            onTtsEnabledChange = onTtsEnabledChange,
            nightModeEnabled = nightModeEnabled,
            onNightModeChange = onNightModeChange,
            sleepTimerRemainingSec = sleepTimerRemainingSec,
            onSleepTimerChange = onSleepTimerChange,
            asrEnabled = asrEnabled,
            onAsrEnabledChange = { coordinator.setAsrEnabled(it) },
            onRequestAsrPermission = onRequestAsrPermission,
            onOpenCast = {
                onDismissToolsSheet()
                onShowCastDialogChange(true)
                scope.launch {
                    onScanningCastChange(true)
                    try {
                        onCastDevicesChange(tvCastManager.discoverDevices())
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Toast.makeText(context, "Cast scan failed: ${e.message}", Toast.LENGTH_SHORT).show()
                    } finally {
                        onScanningCastChange(false)
                    }
                }
            },
            onOpenLocalVideo = {
                onDismissToolsSheet()
                onOpenLocalVideo()
            },
            onOpenDirectUrl = {
                onDismissToolsSheet()
                onDirectUrlDraftChange("")
                onShowDirectUrlDialogChange(true)
            },
            onDismiss = onDismissToolsSheet,
            onCloseActiveVideo = { coordinator.closeActiveVideo() },
            uiSnapshotProvider = { coordinator.uiControlSnapshot() },
        )
    }

    if (showCastDialog || editingCue != null || showDirectUrlDialog || lookupCueText != null) {
        PlayerModalDialogs(
            showCastDialog = showCastDialog,
            onDismissCast = { onShowCastDialogChange(false) },
            activeCastStatus = activeCastStatus,
            onActiveCastStatusChange = onActiveCastStatusChange,
            isScanningCast = isScanningCast,
            onScanningCastChange = onScanningCastChange,
            castDevices = castDevices,
            onCastDevicesChange = onCastDevicesChange,
            selectedVideo = selectedVideo,
            tvCastManager = tvCastManager,
            exoPlayer = exoPlayer,
            editingCue = editingCue,
            onDismissEditCue = onDismissEditCue,
            editOrigDraft = editOrigDraft,
            onEditOrigDraftChange = onEditOrigDraftChange,
            editTransDraft = editTransDraft,
            onEditTransDraftChange = onEditTransDraftChange,
            cues = cues,
            playerEngine = playerEngine,
            showDirectUrlDialog = showDirectUrlDialog,
            onDismissDirectUrl = { onShowDirectUrlDialogChange(false) },
            directUrlDraft = directUrlDraft,
            onDirectUrlDraftChange = onDirectUrlDraftChange,
            httpClient = coordinator.httpClient,
            repository = repository,
            onSelectVideoId = onSelectVideoId,
            onStartTorrentStream = onStartTorrentStream,
            lookupCueText = lookupCueText,
            onDismissLookup = onDismissLookup,
            selectedLookupWord = selectedLookupWord,
            onSelectedLookupWordChange = onSelectedLookupWordChange,
            lookupWordTranslation = lookupWordTranslation,
            onLookupWordTranslationChange = onLookupWordTranslationChange,
            translator = translator,
            targetLang = targetLang,
            customDictionaryUrl = settings.customDictionaryUrl,
            onOpenUrlInBrowser = onOpenUrlInBrowser,
        )
    }
}
