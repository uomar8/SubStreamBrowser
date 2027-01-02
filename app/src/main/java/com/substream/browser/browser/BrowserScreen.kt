package com.substream.browser.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.flow.first
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ManageSearch
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.substream.browser.data.AppSettings
import com.substream.browser.data.SettingsRepository
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoView

private data class OmniboxSuggestion(
    val badge: String,
    val title: String,
    val url: String,
    val tabId: String? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    browserManager: GeckoBrowserManager,
    settings: AppSettings,
    settingsRepository: SettingsRepository,
    modifier: Modifier = Modifier,
    detectedVideoCount: Int = 0,
    detectedSubCount: Int = 0,
    isBrowserTab: Boolean = true,
    onOpenPlayer: () -> Unit = {},
) {
    val context = LocalContext.current; val focusManager = LocalFocusManager.current; val scope = rememberCoroutineScope()

    val tabs by browserManager.tabs.collectAsStateWithLifecycle(); val blockedPopups by browserManager.blockedPopups.collectAsStateWithLifecycle(); var showBlockedPopups by remember { mutableStateOf(false) }
    val activeTabId by browserManager.activeTabId.collectAsStateWithLifecycle()
    val activeTab = remember(tabs, activeTabId) {
        tabs.firstOrNull { it.id == activeTabId } ?: browserManager.activeTab
    }

    var urlInput by remember(activeTab.id) { mutableStateOf(activeTab.url) }
    var isAddressFocused by remember { mutableStateOf(false) }
    LaunchedEffect(activeTab.id, activeTab.url, isAddressFocused) {
        if (!isAddressFocused) urlInput = activeTab.url
    }
    var showTabsSheet by remember { mutableStateOf(false) }
    var showFindInPage by remember { mutableStateOf(false) }
    var findQuery by remember { mutableStateOf("") }
    var findCurrent by remember { mutableIntStateOf(0) }
    var findTotal by remember { mutableIntStateOf(0) }

    val isBookmarked = remember(settings.bookmarks, activeTab.url) {
        settings.bookmarks.any { it.url == activeTab.url.trim() }
    }

    // 100% Local Smart Omnibox suggestions (Open Tabs + Bookmarks + History)
    val omniboxSuggestions = remember(isAddressFocused, urlInput, tabs, settings.bookmarks, settings.history) {
        val q = urlInput.trim()
        if (!isAddressFocused || q.length < 2) {
            emptyList()
        } else {
            buildList {
                tabs.filter {
                    it.id != activeTab.id && (it.title.contains(q, true) || it.url.contains(q, true))
                }.take(2).forEach { t ->
                    add(OmniboxSuggestion("Tab", t.title.ifBlank { t.url }, t.url, tabId = t.id))
                }
                settings.bookmarks.filter {
                    it.title.contains(q, true) || it.url.contains(q, true)
                }.take(3).forEach { b ->
                    if (none { it.url == b.url }) add(OmniboxSuggestion("★", b.title, b.url))
                }
                settings.history.filter {
                    it.title.contains(q, true) || it.url.contains(q, true)
                }.take(3).forEach { h ->
                    if (none { it.url == h.url }) add(OmniboxSuggestion("⏱", h.title, h.url))
                }
            }.take(6)
        }
    }

    LaunchedEffect(Unit) {
        val initialHome = settingsRepository.settings.first().homeUrl
        browserManager.ensureInitialLoad(initialHome)
    }

    BackHandler(enabled = isAddressFocused) {
        focusManager.clearFocus()
    }

    val addressToolbar: @Composable () -> Unit = {
        Surface(tonalElevation = 3.dp) {
            val swipeThresholdPx = with(LocalDensity.current) { 56.dp.toPx() }
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(tabs.size, isAddressFocused, swipeThresholdPx) {
                            if (isAddressFocused || tabs.size < 2) return@pointerInput
                            var totalDrag = 0f
                            detectHorizontalDragGestures(
                                onDragStart = { totalDrag = 0f },
                                onHorizontalDrag = { _, dragAmount -> totalDrag += dragAmount },
                                onDragEnd = {
                                    if (totalDrag > swipeThresholdPx) {
                                        browserManager.switchRelativeTab(-1)
                                    } else if (totalDrag < -swipeThresholdPx) {
                                        browserManager.switchRelativeTab(1)
                                    }
                                },
                            )
                        }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = {
                            if (isAddressFocused) {
                                focusManager.clearFocus()
                            } else {
                                browserManager.goBack()
                            }
                        },
                        enabled = isAddressFocused || activeTab.canGoBack,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }

                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        singleLine = true,
                        shape = RoundedCornerShape(28.dp),
                        placeholder = {
                            Text(
                                text = "Search ${settings.searchEngine.displayName} or type URL",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        trailingIcon = {
                            if (isAddressFocused && urlInput.isNotEmpty()) {
                                IconButton(onClick = { urlInput = "" }, modifier = Modifier.size(36.dp)) {
                                    Icon(Icons.Default.Close, contentDescription = "Clear")
                                }
                            } else if (!isAddressFocused) {
                                val loading = activeTab.isLoading
                                IconButton(onClick = { if (loading) browserManager.stopLoading() else browserManager.reload() }, modifier = Modifier.size(36.dp)) {
                                    Icon(if (loading) Icons.Default.Close else Icons.Default.Refresh, contentDescription = if (loading) "Stop" else "Reload")
                                }
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(
                            onGo = {
                                val target = urlInput.trim()
                                focusManager.clearFocus()
                                if (target.isNotEmpty()) {
                                    browserManager.loadUrl(target)
                                }
                            },
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .onFocusChanged { state ->
                                if (state.isFocused && !isAddressFocused) {
                                    isAddressFocused = true
                                    urlInput = ""
                                } else if (!state.isFocused && isAddressFocused) {
                                    isAddressFocused = false
                                    urlInput = activeTab.url
                                }
                            },
                        textStyle = MaterialTheme.typography.bodyMedium,
                    )

                    // Rescan current page media without refreshing
                    IconButton(
                        onClick = {
                            browserManager.rescanPageMedia()
                            Toast.makeText(context, "Rescanning media (no refresh)...", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ManageSearch,
                            contentDescription = "Rescan Media",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }

                    // Bookmark current page & Blocked Popups badge button
                    IconButton(onClick = { scope.launch { settingsRepository.toggleBookmark(activeTab.title, activeTab.url.ifBlank { urlInput }) } }, modifier = Modifier.size(36.dp)) {
                        Icon(imageVector = if (isBookmarked) Icons.Filled.Star else Icons.Outlined.StarBorder, contentDescription = "Bookmark", tint = if (isBookmarked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val tabBlockedPopups = remember(blockedPopups, activeTab.id) { blockedPopups.filter { it.tabId == activeTab.id } }
                    BlockedPopupsBadgeButton(count = tabBlockedPopups.size, onClick = { showBlockedPopups = true })

                    // Tab Switcher Badge [N]
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .padding(start = 2.dp, end = 6.dp)
                            .size(26.dp)
                            .border(
                                width = 1.8.dp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                shape = RoundedCornerShape(6.dp),
                            )
                            .clickable { showTabsSheet = true },
                    ) {
                        Text(
                            text = "${tabs.size.coerceAtLeast(1)}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }

                // Live Page Loading Progress Bar + Inline Detected Video Chip (Tier B4)
                if (activeTab.isLoading) {
                    LinearProgressIndicator(progress = { (activeTab.progress / 100f).coerceIn(0.05f, 1f) }, modifier = Modifier.fillMaxWidth().height(3.dp))
                }
                DetectedMediaChipBar(detectedVideoCount, detectedSubCount, onOpenPlayer)
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        if (!settings.bottomAddressBar) {
            addressToolbar()
        }

        // Find-in-Page Bar (when toggled from Tab Switcher / Page Tools)
        if (showFindInPage) {
            Surface(tonalElevation = 4.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    OutlinedTextField(
                        value = findQuery,
                        onValueChange = { q ->
                            findQuery = q
                            browserManager.findInPage(q, backward = false) { cur, tot ->
                                findCurrent = cur
                                findTotal = tot
                            }
                        },
                        singleLine = true,
                        placeholder = { Text("Find in page...") },
                        modifier = Modifier.weight(1f),
                        textStyle = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        text = if (findTotal > 0) "$findCurrent/$findTotal" else "0/0",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    IconButton(
                        onClick = {
                            browserManager.findInPage(findQuery, backward = true) { cur, tot ->
                                findCurrent = cur
                                findTotal = tot
                            }
                        },
                    ) {
                        Icon(Icons.Default.KeyboardArrowUp, contentDescription = "Previous Match")
                    }
                    IconButton(
                        onClick = {
                            browserManager.findInPage(findQuery, backward = false) { cur, tot ->
                                findCurrent = cur
                                findTotal = tot
                            }
                        },
                    ) {
                        Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Next Match")
                    }
                    IconButton(
                        onClick = {
                            showFindInPage = false
                            findQuery = ""
                            findCurrent = 0
                            findTotal = 0
                            browserManager.clearFindInPage()
                        },
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close Find")
                    }
                }
            }
        }

        // GeckoView surface bound to the active tab's GeckoSession
        LaunchedEffect(activeTab.session, isBrowserTab) {
            runCatching { activeTab.session.setActive(isBrowserTab) }
        }
        androidx.compose.runtime.DisposableEffect(activeTab.session) {
            onDispose { runCatching { activeTab.session.setActive(false) } }
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                factory = { ctx ->
                    GeckoView(ctx).apply {
                        runCatching { setSession(activeTab.session) }
                    }
                },
                update = { view ->
                    if (view.session != activeTab.session) {
                        runCatching { view.session?.setActive(false) }
                        runCatching { view.releaseSession() }
                        runCatching { view.setSession(activeTab.session); activeTab.session.setActive(isBrowserTab) }
                    }
                },
                onRelease = { view ->
                    runCatching { view.session?.setActive(false) }
                    runCatching { view.releaseSession() }
                },
                modifier = Modifier.fillMaxSize(),
            )

            // Android Chrome-style Focused Address Overlay:
            // Current Page Card (Title, URL, Share, Copy, Pen/Edit) + Smart Omnibox Suggestions
            androidx.compose.animation.AnimatedVisibility(
                visible = isAddressFocused && (activeTab.url.isNotBlank() || omniboxSuggestions.isNotEmpty()),
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(if (settings.bottomAddressBar) Alignment.BottomCenter else Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (activeTab.url.isNotBlank() && urlInput.isBlank()) {
                        Surface(
                            tonalElevation = 8.dp,
                            shadowElevation = 8.dp,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = activeTab.title.ifBlank { "Current Page" },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = activeTab.url,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_SUBJECT, activeTab.title)
                                            putExtra(Intent.EXTRA_TEXT, activeTab.url)
                                        }
                                        context.startActivity(Intent.createChooser(shareIntent, "Share Link"))
                                        focusManager.clearFocus()
                                    },
                                ) {
                                    Icon(Icons.Default.Share, contentDescription = "Share URL")
                                }
                                IconButton(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("URL", activeTab.url))
                                        Toast.makeText(context, "URL copied", Toast.LENGTH_SHORT).show()
                                        focusManager.clearFocus()
                                    },
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy URL")
                                }
                                IconButton(
                                    onClick = {
                                        urlInput = activeTab.url
                                    },
                                ) {
                                    Icon(Icons.Default.Edit, contentDescription = "Edit URL")
                                }
                            }
                        }
                    }

                    if (omniboxSuggestions.isNotEmpty()) {
                        Surface(
                            tonalElevation = 8.dp,
                            shadowElevation = 8.dp,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column {
                                omniboxSuggestions.forEachIndexed { idx, s ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                focusManager.clearFocus()
                                                if (s.tabId != null) {
                                                    browserManager.selectTab(s.tabId)
                                                } else {
                                                    urlInput = s.url
                                                    browserManager.loadUrl(s.url)
                                                }
                                            }
                                            .padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = s.badge,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = s.title,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = s.url,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    if (idx < omniboxSuggestions.lastIndex) {
                                        HorizontalDivider()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (settings.bottomAddressBar) {
            addressToolbar()
        }
    }

    if (showTabsSheet) {
        BrowserTabsSheet(
            tabs = tabs,
            activeTab = activeTab,
            browserManager = browserManager,
            settings = settings,
            settingsRepository = settingsRepository,
            onOpenFindInPage = { showFindInPage = true },
            onDismiss = { showTabsSheet = false },
        )
    }
    if (showBlockedPopups) {
        val tabPopups = remember(blockedPopups, activeTab.id) { blockedPopups.filter { it.tabId == activeTab.id } }
        BlockedPopupsDialog(popups = tabPopups, currentPageUrl = activeTab.url, popupAllowedDomains = settings.popupAllowedDomains, onToggleAllowDomain = { h -> scope.launch { settingsRepository.togglePopupAllowedDomain(h) } }, onOpenUrl = { u -> browserManager.openInNewTab(u) }, onClear = { browserManager.clearBlockedPopups(activeTab.id) }, onDismiss = { showBlockedPopups = false })
    }
}
