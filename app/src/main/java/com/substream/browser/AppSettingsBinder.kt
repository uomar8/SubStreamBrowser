package com.substream.browser

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.substream.browser.ai.AiModelManager
import com.substream.browser.browser.GeckoBrowserManager
import com.substream.browser.data.AppSettings
import com.substream.browser.data.MediaSessionRepository
import com.substream.browser.model.AiTrace
import com.substream.browser.player.PlayerCoordinator
import com.substream.browser.player.PlayerEngine

/**
 * Side-effect binder syncing persisted [AppSettings] and AI tuning config
 * into GeckoView, Media3 [PlayerEngine], [PlayerCoordinator], and [AiModelManager].
 */
@Composable
fun AppSettingsBinder(
    loaded: Boolean,
    settings: AppSettings,
    activeTabUrl: String,
    browserManager: GeckoBrowserManager,
    repository: MediaSessionRepository,
    playerEngine: PlayerEngine,
    playerCoordinator: PlayerCoordinator,
    aiModelManager: AiModelManager,
    onDisableAiEngines: () -> Unit,
    onPrewarmLlm: () -> Unit,
) {
    LaunchedEffect(loaded, settings.trackingProtectionEnabled) {
        if (!loaded) return@LaunchedEffect
        browserManager.setTrackingProtectionEnabled(settings.trackingProtectionEnabled)
        repository.logDebug("SETTINGS_SYNC: trackingProtection=${settings.trackingProtectionEnabled}")
    }

    LaunchedEffect(
        loaded,
        settings.autoBlockSitePopups,
        settings.blockExternalAppLaunches,
        settings.blockJsDialogs,
        settings.popupAllowedDomains,
        settings.requireTouchToPlayVideo,
        settings.clearVideosOnUrlChange,
        settings.disableMpegDash,
    ) {
        if (!loaded) return@LaunchedEffect
        browserManager.setShieldConfig(
            blockPopups = settings.autoBlockSitePopups,
            blockExternalApps = settings.blockExternalAppLaunches,
            blockJsDialogs = settings.blockJsDialogs,
            popupAllowlist = settings.popupAllowedDomains,
            requireTouchToPlay = settings.requireTouchToPlayVideo,
        )
        repository.clearVideosOnUrlChange = settings.clearVideosOnUrlChange
        repository.disableMpegDash = settings.disableMpegDash
    }

    LaunchedEffect(loaded, settings.httpsOnlyMode) {
        if (!loaded) return@LaunchedEffect
        browserManager.setHttpsOnlyMode(settings.httpsOnlyMode)
        repository.logDebug("SETTINGS_SYNC: httpsOnly=${settings.httpsOnlyMode}")
    }

    LaunchedEffect(loaded, settings.desktopMode, activeTabUrl, settings.domainPreferences) {
        if (!loaded) return@LaunchedEffect
        val host = runCatching { Uri.parse(activeTabUrl).host?.lowercase().orEmpty() }.getOrDefault("")
        val domainPref = settings.domainPreferences[host]
        browserManager.setDesktopMode(domainPref?.desktopMode ?: settings.desktopMode)
    }

    LaunchedEffect(
        loaded,
        settings.preferSoftwareDecoder,
        settings.mediaCacheLimitMb,
        settings.autoBufferMode,
        settings.bufferTargetSec,
    ) {
        if (!loaded) return@LaunchedEffect
        playerEngine.setPreferSoftwareDecoder(settings.preferSoftwareDecoder)
        playerEngine.setMediaCacheLimitMb(settings.mediaCacheLimitMb)
        if (!settings.autoBufferMode) playerEngine.setDynamicMaxBufferSec(settings.bufferTargetSec)
        repository.logDebug("SETTINGS_SYNC: swDecoder=${settings.preferSoftwareDecoder} cache=${settings.mediaCacheLimitMb}MB")
    }

    LaunchedEffect(loaded, settings.showVideoDebugStats) {
        if (!loaded) return@LaunchedEffect
        AiTrace.debugEnabled = settings.showVideoDebugStats
        playerEngine.setEventLoggerEnabled(settings.showVideoDebugStats)
        repository.logDebug("SETTINGS_SYNC: debugHud=${settings.showVideoDebugStats}")
    }

    val selectedLlmId by aiModelManager.selectedLlmId.collectAsStateWithLifecycle()
    val modelStates by aiModelManager.states.collectAsStateWithLifecycle()
    val downloadedCount = modelStates.count { it.isDownloaded }
    val aiTuningCfg by aiModelManager.tuning.config.collectAsStateWithLifecycle()

    LaunchedEffect(loaded, settings.aiFeaturesEnabled, settings.bitmapSubtitleOcrEnabled) {
        if (!loaded) return@LaunchedEffect
        val ocrOn = settings.aiFeaturesEnabled && settings.bitmapSubtitleOcrEnabled
        playerEngine.ocrEnabled = ocrOn
        playerEngine.onBitmapSubtitleCue = if (ocrOn) ({ playerCoordinator.onBitmapCue(it) }) else null
        playerCoordinator.aiFeaturesEnabled = settings.aiFeaturesEnabled
        playerCoordinator.setOcrEnabled(ocrOn)
        if (!settings.aiFeaturesEnabled) onDisableAiEngines()
    }

    LaunchedEffect(
        settings.aiFeaturesEnabled,
        selectedLlmId,
        downloadedCount,
        aiTuningCfg.llmBackend,
        aiTuningCfg.gpuPrewarmReady,
        aiTuningCfg.llmMaxTokens,
    ) {
        if (settings.aiFeaturesEnabled && aiTuningCfg.gpuPrewarmReady) onPrewarmLlm()
    }

    LaunchedEffect(loaded, settings.searchEngine) {
        if (!loaded) return@LaunchedEffect
        browserManager.setSearchEngine(settings.searchEngine.queryUrlTemplate)
    }
}
