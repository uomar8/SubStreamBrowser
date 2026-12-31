package com.substream.browser.browser

import android.content.Context
import android.util.Log
import com.substream.browser.data.MediaSessionRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.util.UUID

data class AdGuardState(
    val isInstalled: Boolean = false,
    val isEnabled: Boolean = false,
    val isBusy: Boolean = false,
    val statusText: String = "Not installed (tap switch to install from Mozilla Add-ons)",
)

data class FirefoxAddonState(
    val key: String,
    val name: String,
    val idHint: String,
    val xpiUrl: String,
    val description: String,
    val isInstalled: Boolean = false,
    val isEnabled: Boolean = false,
    val isBusy: Boolean = false,
    val statusText: String = "Not installed (tap switch to install)",
)

data class BrowserTab(
    val id: String,
    val session: GeckoSession,
    val url: String = "",
    val title: String = "New Tab",
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isLoading: Boolean = false,
    val progress: Int = 0,
    val openedBySite: Boolean = false,
    val isPrivate: Boolean = false,
    val isContainer: Boolean = false,
)

/**
 * Manages the process-wide [GeckoRuntime], multi-tab [GeckoSession]s, page load progress,
 * built-in media-extractor WebExtension, curated Firefox Add-ons (AdGuard, uBlock Origin,
 * Dark Reader, SponsorBlock), Find-in-Page, Burner Container Tabs, Reader Mode & Element Zapper,
 * and Cloudflare-safe Firefox runtime settings.
 */
class GeckoBrowserManager(
    context: Context,
    private val repository: MediaSessionRepository,
    var onPageVisited: (title: String, url: String) -> Unit = { _, _ -> },
    var onActiveTabClosed: () -> Unit = {},
    var onTorrentLinkClicked: (String) -> Unit = {},
) {
    companion object {
        private const val TAG = "GeckoBrowserManager"
        private const val EXT_URI = "resource://android/assets/extensions/media_extractor/"
        private const val EXT_ID = "media-extractor@substream.browser"
        private const val NATIVE_APP_ID = "substream_media"
        private const val ADGUARD_XPI_URL =
            "https://addons.mozilla.org/firefox/downloads/latest/adguard-adblocker/latest.xpi"
        private const val ADGUARD_ID_HINT = "adguard"

        val defaultCuratedAddons = listOf(
            FirefoxAddonState(
                key = "adguard",
                name = "AdGuard AdBlocker",
                idHint = "adguard",
                xpiUrl = "https://addons.mozilla.org/firefox/downloads/latest/adguard-adblocker/latest.xpi",
                description = "Blocks ads, popups & trackers cleanly",
            ),
            FirefoxAddonState(
                key = "ublock",
                name = "uBlock Origin",
                idHint = "ublock",
                xpiUrl = "https://addons.mozilla.org/firefox/downloads/latest/ublock-origin/latest.xpi",
                description = "Lightweight wide-spectrum content blocker",
            ),
            FirefoxAddonState(
                key = "darkreader",
                name = "Dark Reader",
                idHint = "darkreader",
                xpiUrl = "https://addons.mozilla.org/firefox/downloads/latest/darkreader/latest.xpi",
                description = "Force dark theme on bright websites",
            ),
            FirefoxAddonState(
                key = "sponsorblock",
                name = "SponsorBlock",
                idHint = "sponsorblock",
                xpiUrl = "https://addons.mozilla.org/firefox/downloads/latest/sponsorblock/latest.xpi",
                description = "Skip sponsor segments on YouTube",
            ),
        )

        @Volatile
        private var sharedRuntime: GeckoRuntime? = null

        @Volatile
        private var sharedNativePort: WebExtension.Port? = null

        @Volatile
        private var activeRepository: MediaSessionRepository? = null
    }

    val runtime: GeckoRuntime = sharedRuntime ?: synchronized(this) {
        val cbSettings = ContentBlocking.Settings.Builder()
            .antiTracking(ContentBlocking.AntiTracking.DEFAULT)
            .safeBrowsing(ContentBlocking.SafeBrowsing.DEFAULT)
            .cookieBehavior(ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS)
            .build()

        sharedRuntime ?: GeckoRuntime.create(
            context.applicationContext,
            GeckoRuntimeSettings.Builder()
                .contentBlocking(cbSettings)
                .consoleOutput(com.substream.browser.BuildConfig.DEBUG)
                .build(),
        ).also { sharedRuntime = it }
    }

    private val _tabs = MutableStateFlow<List<BrowserTab>>(emptyList())
    val tabs: StateFlow<List<BrowserTab>> = _tabs.asStateFlow()
    private val _blockedPopups = MutableStateFlow<List<BlockedPopupEvent>>(emptyList())
    val blockedPopups: StateFlow<List<BlockedPopupEvent>> = _blockedPopups.asStateFlow()
    private fun recordBlockedPopup(tabId: String, url: String, kind: String) { _blockedPopups.update { (listOf(BlockedPopupEvent("${System.nanoTime()}", tabId, url, kind)) + it).take(100) } }
    fun clearBlockedPopups(tabId: String) { _blockedPopups.update { list -> list.filterNot { it.tabId == tabId } } }

    private val _activeTabId = MutableStateFlow("")
    val activeTabId: StateFlow<String> = _activeTabId.asStateFlow()

    private val _adguardState = MutableStateFlow(AdGuardState())
    val adguardState: StateFlow<AdGuardState> = _adguardState.asStateFlow()

    private val _addonStates = MutableStateFlow(defaultCuratedAddons)
    val addonStates: StateFlow<List<FirefoxAddonState>> = _addonStates.asStateFlow()

    @Volatile private var trackingProtection: Boolean = true
    @Volatile private var desktopMode: Boolean = false
    @Volatile private var autoBlockSitePopups: Boolean = false
    @Volatile private var blockExternalAppLaunches: Boolean = true
    @Volatile private var blockJsDialogs: Boolean = false
    @Volatile private var popupAllowedDomains: Set<String> = emptySet()
    @Volatile private var requireTouchToPlayVideo: Boolean = false
    @Volatile private var searchQueryTemplate: String = "https://www.google.com/search?q=%s"
    @Volatile private var adguardExtension: WebExtension? = null
    @Volatile private var installedAddons: Map<String, WebExtension> = emptyMap()
    @Volatile private var adguardInstallRequested: Boolean = false
    private val pendingAddonHints: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    @Volatile private var hasLoadedInitialUrl: Boolean = false

    private var nativePort: WebExtension.Port?
        get() = sharedNativePort
        set(value) { sharedNativePort = value }

    val activeTab: BrowserTab
        get() = _tabs.value.firstOrNull { it.id == _activeTabId.value }
            ?: _tabs.value.firstOrNull()
            ?: createNewTab(initialUrl = null, select = true)

    private val addonRefreshGen = com.substream.browser.model.SessionGeneration()

    init {
        activeRepository = repository
        configurePromptDelegate()
        installMediaExtractorExtension()
        refreshAdGuardStatus()
        createNewTab(initialUrl = null, select = true)
    }

    fun createNewTab(
        initialUrl: String? = null,
        select: Boolean = true,
        openSession: Boolean = true,
        openedBySite: Boolean = false,
        isPrivate: Boolean = false,
        isContainer: Boolean = false,
    ): BrowserTab {
        val tabId = UUID.randomUUID().toString()
        val settingsBuilder = GeckoSessionSettings.Builder()
            .usePrivateMode(isPrivate)
            .useTrackingProtection(trackingProtection)
            .userAgentMode(
                if (desktopMode) GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                else GeckoSessionSettings.USER_AGENT_MODE_MOBILE,
            )
        if (isContainer) {
            settingsBuilder.contextId("burner_$tabId")
        }
        val session = GeckoSession(settingsBuilder.build())
        wireSessionDelegates(tabId, session)
        if (openSession) {
            session.open(runtime)
        }

        val tab = BrowserTab(
            id = tabId,
            session = session,
            openedBySite = openedBySite,
            isPrivate = isPrivate,
            isContainer = isContainer,
        )
        _tabs.update { it + tab }
        if (select) {
            _activeTabId.value = tabId
            repository.switchActiveTab(tabId, initialUrl.orEmpty(), tab.title)
            hibernateInactiveTabs(tabId)
        } else {
            // Keep background tabs suspended to save RAM & battery
            runCatching { session.setActive(false) }
        }
        if (!initialUrl.isNullOrBlank()) {
            loadUrlInTab(tabId, initialUrl)
        }
        return tab
    }

    fun switchRelativeTab(delta: Int): Boolean {
        val list = _tabs.value
        if (list.size < 2) return false
        val idx = list.indexOfFirst { it.id == _activeTabId.value }.takeIf { it >= 0 } ?: 0
        val nextIdx = (idx + delta).mod(list.size)
        selectTab(list[nextIdx].id)
        return true
    }

    fun toggleReaderMode() = GeckoTabActions.toggleReaderMode(activeTab.session)

    fun toggleElementZapper() = GeckoTabActions.toggleElementZapper(activeTab.session)

    private fun hibernateInactiveTabs(activeId: String) {
        val tabs = _tabs.value
        val keepOpenIds = (tabs.filter { it.id != activeId }.takeLast(2).map { it.id } + activeId).toSet()
        tabs.forEach { tab ->
            if (tab.id !in keepOpenIds && tab.session.isOpen && tab.url.startsWith("http")) runCatching { tab.session.close() }
            else if (tab.session.isOpen) runCatching { tab.session.setActive(tab.id == activeId) }
        }
    }

    fun setBrowserForeground(inForeground: Boolean) = _tabs.value.forEach { tab -> if (tab.session.isOpen) runCatching { tab.session.setActive(inForeground && tab.id == _activeTabId.value) } }

    fun selectTab(tabId: String) {
        val target = _tabs.value.firstOrNull { it.id == tabId } ?: return
        if (!target.session.isOpen) {
            runCatching {
                target.session.open(runtime)
                if (target.url.isNotBlank()) target.session.loadUri(target.url)
            }
        }
        _activeTabId.value = target.id
        repository.switchActiveTab(target.id, target.url, target.title)
        hibernateInactiveTabs(target.id)
        if (target.url.isNotBlank()) {
            repository.onPageUrlChanged(target.url, target.title)
        }
        try { nativePort?.postMessage(JSONObject().put("type", "RESCAN_DOM")) } catch (e: Exception) {
            if (com.substream.browser.model.AiTrace.debugEnabled) com.substream.browser.model.AiTrace.log("EXT_RESCAN_ERR", "${e.javaClass.simpleName}: ${e.message?.take(60)}")
        }
    }

    fun closeTab(tabId: String, fallbackHomeUrl: String) {
        val currentList = _tabs.value
        val toClose = currentList.firstOrNull { it.id == tabId } ?: return
        val wasActive = _activeTabId.value == tabId
        val remaining = currentList.filterNot { it.id == tabId }
        repository.removeTab(tabId)

        if (remaining.isEmpty()) {
            val fresh = createNewTab(initialUrl = fallbackHomeUrl, select = true)
            _tabs.value = listOf(fresh)
            _activeTabId.value = fresh.id
        } else {
            _tabs.value = remaining
            if (wasActive) {
                selectTab(remaining.last().id)
            }
        }
        if (wasActive) {
            onActiveTabClosed()
        }
        runCatching { toClose.session.close() }
    }

    fun closeSiteOpenedTabs(fallbackHomeUrl: String): Int {
        val currentList = _tabs.value
        val toClose = currentList.filter { it.openedBySite }
        if (toClose.isEmpty()) return 0
        toClose.forEach { repository.removeTab(it.id) }
        val remaining = currentList.filterNot { it.openedBySite }
        if (remaining.isEmpty()) {
            val fresh = createNewTab(initialUrl = fallbackHomeUrl, select = true)
            _tabs.value = listOf(fresh)
            _activeTabId.value = fresh.id
        } else {
            _tabs.value = remaining
            if (remaining.none { it.id == _activeTabId.value }) {
                selectTab(remaining.last().id)
            }
        }
        toClose.forEach { runCatching { it.session.close() } }
        return toClose.size
    }

    fun closeAllTabs(fallbackHomeUrl: String) {
        val previousTabs = _tabs.value
        val fresh = createNewTab(initialUrl = fallbackHomeUrl, select = true)
        previousTabs.forEach { repository.removeTab(it.id) }
        _tabs.value = listOf(fresh)
        _activeTabId.value = fresh.id
        repository.clearDetections()
        onActiveTabClosed()
        previousTabs.forEach { runCatching { it.session.close() } }
    }

    private fun wireSessionDelegates(tabId: String, session: GeckoSession) {
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                s: GeckoSession,
                url: String?,
                perms: MutableList<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                if (url.isNullOrBlank()) return
                val prevUrl = _tabs.value.firstOrNull { it.id == tabId }?.url
                if (GeckoTabLifecycle.isSameDocumentNavigation(prevUrl, url)) { updateTab(tabId) { it.copy(url = url) }; return }
                val prevHost = runCatching { android.net.Uri.parse(prevUrl.orEmpty()).host }.getOrNull()
                val newHost = runCatching { android.net.Uri.parse(url).host }.getOrNull()
                if (prevHost != null && newHost != null && !prevHost.equals(newHost, true)) clearBlockedPopups(tabId)
                updateTab(tabId) { it.copy(url = url) }
                if (_activeTabId.value == tabId) repository.onPageUrlChanged(url)
            }

            override fun onCanGoBack(s: GeckoSession, canGoBack: Boolean) { updateTab(tabId) { it.copy(canGoBack = canGoBack) } }

            override fun onCanGoForward(s: GeckoSession, canGoForward: Boolean) { updateTab(tabId) { it.copy(canGoForward = canGoForward) } }

            override fun onLoadRequest(s: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> {
                val uri = request.uri
                if (uri.startsWith("magnet:", true) || uri.substringBefore('?').substringBefore('#').endsWith(".torrent", true)) {
                    com.substream.browser.model.AiTrace.log("LINK_TORRENT_CLICK", if (uri.startsWith("magnet:", true)) "magnet" else "torrent_url")
                    onTorrentLinkClicked(uri); return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                if (blockExternalAppLaunches && BrowserShield.isExternalAppLaunch(uri)) {
                    recordBlockedPopup(tabId, uri, "External App"); repository.logDebug("GECKO: Blocked external app redirect"); return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                return GeckoResult.fromValue(AllowOrDeny.ALLOW)
            }

            override fun onNewSession(s: GeckoSession, uri: String): GeckoResult<GeckoSession> {
                val curUrl = _tabs.value.firstOrNull { it.id == tabId }?.url.orEmpty()
                if (autoBlockSitePopups && !BrowserShield.isPopupAllowed(curUrl, popupAllowedDomains)) {
                    recordBlockedPopup(tabId, uri, "Site Popup"); repository.logDebug("GECKO: Blocked site popup tab"); return GeckoResult.fromValue(null)
                }
                val newTab = createNewTab(initialUrl = null, select = false, openSession = false, openedBySite = true)
                return GeckoResult.fromValue(newTab.session)
            }
        }
        session.promptDelegate = GeckoPromptShield.createPromptDelegate { blockJsDialogs }
        session.permissionDelegate = GeckoPromptShield.createPermissionDelegate { requireTouchToPlayVideo }

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(s: GeckoSession, title: String?) {
                val clean = title?.trim().orEmpty()
                if (clean.isNotEmpty()) {
                    updateTab(tabId) { it.copy(title = clean) }
                    val tab = _tabs.value.firstOrNull { it.id == tabId }
                    if (_activeTabId.value == tabId && tab != null) {
                        repository.onPageUrlChanged(tab.url, clean)
                    }
                }
            }
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(s: GeckoSession, url: String) {
                updateTab(tabId) { it.copy(url = url, isLoading = true, progress = 10) }
            }

            override fun onProgressChange(s: GeckoSession, progress: Int) {
                updateTab(tabId) { it.copy(progress = progress.coerceIn(0, 100), isLoading = progress < 100) }
            }

            override fun onPageStop(s: GeckoSession, success: Boolean) {
                updateTab(tabId) { it.copy(isLoading = false, progress = 100) }
                val tab = _tabs.value.firstOrNull { it.id == tabId }
                if (success && tab != null && !tab.isPrivate && tab.url.startsWith("http")) {
                    onPageVisited(tab.title, tab.url)
                }
                if (success && _activeTabId.value == tabId) rescanPageMedia()
            }
        }
    }

    private fun updateTab(tabId: String, transform: (BrowserTab) -> BrowserTab) {
        _tabs.update { list -> list.map { if (it.id == tabId) transform(it) else it } }
    }

    private fun configurePromptDelegate() {
        runtime.webExtensionController.promptDelegate = GeckoPromptShield.createExtensionPromptDelegate(
            getRequestedAddonHints = { pendingAddonHints.toList() },
            isAdguardRequested = { adguardInstallRequested },
            adguardIdHint = ADGUARD_ID_HINT,
            curatedAddons = defaultCuratedAddons,
        )
    }

    private fun installMediaExtractorExtension() {
        val portDelegate = object : WebExtension.PortDelegate {
            override fun onPortMessage(message: Any, port: WebExtension.Port) {
                if (message is JSONObject) {
                    (activeRepository ?: repository).handleExtensionMessage(message)
                }
            }

            override fun onDisconnect(port: WebExtension.Port) {
                if (nativePort == port) nativePort = null
            }
        }

        val messageDelegate = object : WebExtension.MessageDelegate {
            override fun onMessage(
                nativeApp: String,
                message: Any,
                sender: WebExtension.MessageSender,
            ): GeckoResult<Any>? {
                if (message is JSONObject) {
                    (activeRepository ?: repository).handleExtensionMessage(message)
                }
                return null
            }

            override fun onConnect(port: WebExtension.Port) {
                nativePort?.takeIf { it !== port }?.let { prev -> runCatching { prev.setDelegate(null); prev.disconnect() } }
                nativePort = port; port.setDelegate(portDelegate)
                (activeRepository ?: repository).logDebug("GECKO: Bidirectional native port connected.")
            }
        }
        runtime.webExtensionController.ensureBuiltIn(EXT_URI, EXT_ID).accept(
            { extension ->
                if (extension != null) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        if (activeRepository === repository) extension.setMessageDelegate(messageDelegate, NATIVE_APP_ID)
                    }
                    Log.i(TAG, "Built-in media_extractor WebExtension installed and wired.")
                }
            },
            { error -> Log.e(TAG, "Failed to install media_extractor WebExtension", error) },
        )
    }

    fun refreshAdGuardStatus() {
        val myGen = addonRefreshGen.next()
        runtime.webExtensionController.list().accept(
            { list ->
                if (!addonRefreshGen.isCurrent(myGen)) return@accept
                val all = list.orEmpty()
                val map = mutableMapOf<String, WebExtension>()
                val updatedAddons = defaultCuratedAddons.map { def ->
                    val found = all.firstOrNull { ext ->
                        ext.id.contains(def.idHint, ignoreCase = true) ||
                            (ext.metaData.name?.contains(def.idHint, ignoreCase = true) == true)
                    }
                    if (found != null) {
                        map[def.key] = found
                        val enabled = found.metaData.enabled
                        def.copy(
                            isInstalled = true,
                            isEnabled = enabled,
                            isBusy = false,
                            statusText = if (enabled) "Enabled (v${found.metaData.version})" else "Installed · Disabled (v${found.metaData.version})",
                        )
                    } else {
                        def.copy(isInstalled = false, isEnabled = false, isBusy = false)
                    }
                }
                installedAddons = map
                _addonStates.value = updatedAddons

                val adguard = map["adguard"]
                adguardExtension = adguard
                val adState = updatedAddons.firstOrNull { it.key == "adguard" }
                _adguardState.value = if (adState != null && adState.isInstalled) {
                    AdGuardState(
                        isInstalled = true,
                        isEnabled = adState.isEnabled,
                        isBusy = false,
                        statusText = adState.statusText,
                    )
                } else {
                    AdGuardState()
                }
            },
            { err -> Log.w(TAG, "Could not list extensions", err) },
        )
    }

    fun toggleAddon(key: String, enabled: Boolean) {
        val def = defaultCuratedAddons.firstOrNull { it.key == key } ?: return
        val existing = installedAddons[key]
        if (existing == null) {
            if (!enabled) return
            pendingAddonHints.add(def.idHint)
            if (key == "adguard") adguardInstallRequested = true
            _addonStates.update { list ->
                list.map {
                    if (it.key == key) it.copy(isBusy = true, statusText = "Downloading ${def.name} from Mozilla Add-ons...")
                    else it
                }
            }
            repository.logDebug("AMO: Installing ${def.name}...")
            runtime.webExtensionController.install(def.xpiUrl).accept(
                { ext ->
                    pendingAddonHints.remove(def.idHint)
                    if (key == "adguard") adguardInstallRequested = false
                    repository.logDebug("AMO: Installed ${ext?.id} v${ext?.metaData?.version}")
                    refreshAdGuardStatus()
                },
                { err ->
                    pendingAddonHints.remove(def.idHint)
                    if (key == "adguard") adguardInstallRequested = false
                    repository.logDebug("AMO: Install failed (${def.name}): ${err?.message}")
                    _addonStates.update { list ->
                        list.map {
                            if (it.key == key) it.copy(isBusy = false, statusText = "Install failed: ${err?.message ?: "error"}")
                            else it
                        }
                    }
                },
            )
            return
        }

        _addonStates.update { list ->
            list.map {
                if (it.key == key) it.copy(isBusy = true, statusText = if (enabled) "Enabling..." else "Disabling...")
                else it
            }
        }
        val call = if (enabled) {
            runtime.webExtensionController.enable(existing, WebExtensionController.EnableSource.USER)
        } else {
            runtime.webExtensionController.disable(existing, WebExtensionController.EnableSource.USER)
        }
        call.accept(
            {
                repository.logDebug("AMO: ${def.name} ${if (enabled) "enabled" else "disabled"}")
                refreshAdGuardStatus()
            },
            { err ->
                repository.logDebug("AMO: Toggle failed (${def.name}): ${err?.message}")
                refreshAdGuardStatus()
            },
        )
    }

    fun setAdGuardEnabled(enabled: Boolean) {
        toggleAddon("adguard", enabled)
    }

    fun findInPage(query: String, backward: Boolean = false, onResult: (current: Int, total: Int) -> Unit) =
        GeckoTabActions.findInPage(activeTab.session, query, backward, onResult)

    fun clearFindInPage() = GeckoTabActions.clearFindInPage(activeTab.session)

    fun ensureInitialLoad(url: String) {
        if (hasLoadedInitialUrl) return
        hasLoadedInitialUrl = true
        loadUrl(url)
    }

    fun loadUrl(rawInput: String) {
        loadUrlInTab(activeTab.id, rawInput)
    }

    fun openInNewTab(rawInput: String) {
        createNewTab(initialUrl = rawInput, select = true)
    }

    private fun loadUrlInTab(tabId: String, rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return
        val url = when {
            trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true) -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> String.format(searchQueryTemplate, java.net.URLEncoder.encode(trimmed, "UTF-8"))
        }
        hasLoadedInitialUrl = true
        val target = _tabs.value.firstOrNull { it.id == tabId } ?: activeTab
        runCatching { target.session.loadUri(url) }
    }

    fun setSearchEngine(queryUrlTemplate: String) {
        if (queryUrlTemplate.contains("%s")) {
            searchQueryTemplate = queryUrlTemplate
        }
    }

    fun goBack() { runCatching { activeTab.session.goBack() } }
    fun goForward() { runCatching { activeTab.session.goForward() } }
    fun reload() { runCatching { activeTab.session.reload() } }
    fun stopLoading() { runCatching { activeTab.session.stop() } }

    fun pauseBrowserMedia() {
        try {
            nativePort?.postMessage(JSONObject().put("type", "PAUSE_ALL_VIDEOS"))
        } catch (e: Exception) {
            Log.w(TAG, "Could not post PAUSE_ALL_VIDEOS", e)
        }
    }

    fun rescanPageMedia() {
        repository.triggerRescan(); repository.logDebug("GECKO: Rescan requested (port=${nativePort != null}, preserving webRequest).")
        try { nativePort?.postMessage(JSONObject().put("type", "RESCAN_DOM")) } catch (e: Exception) { Log.w(TAG, "Could not post RESCAN_DOM", e) }
    }

    fun setTrackingProtectionEnabled(enabled: Boolean) {
        trackingProtection = enabled
        _tabs.value.forEach { it.session.settings.useTrackingProtection = enabled }
    }

    fun setShieldConfig(
        blockPopups: Boolean,
        blockExternalApps: Boolean,
        blockJsDialogs: Boolean,
        popupAllowlist: Set<String>,
        requireTouchToPlay: Boolean,
    ) {
        autoBlockSitePopups = blockPopups; blockExternalAppLaunches = blockExternalApps
        this.blockJsDialogs = blockJsDialogs; popupAllowedDomains = popupAllowlist; requireTouchToPlayVideo = requireTouchToPlay
    }

    fun setHttpsOnlyMode(enabled: Boolean) {
        runCatching {
            runtime.settings.allowInsecureConnections = if (enabled) {
                GeckoRuntimeSettings.HTTPS_ONLY
            } else {
                GeckoRuntimeSettings.ALLOW_ALL
            }
        }
    }

    fun setDesktopMode(desktop: Boolean) {
        val changed = desktopMode != desktop
        desktopMode = desktop
        val mode = if (desktop) {
            GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
        } else {
            GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        }
        _tabs.value.forEach { it.session.settings.userAgentMode = mode }
        if (changed && hasLoadedInitialUrl) {
            activeTab.session.reload()
        }
    }

    fun closeAllSessions() {
        _tabs.value.forEach { runCatching { it.session.close() } }
    }
}
