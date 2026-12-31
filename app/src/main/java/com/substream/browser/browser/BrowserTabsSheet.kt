package com.substream.browser.browser

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.substream.browser.data.AppSettings
import com.substream.browser.data.SettingsRepository
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BrowserTabsSheet(
    tabs: List<BrowserTab>,
    activeTab: BrowserTab,
    browserManager: GeckoBrowserManager,
    settings: AppSettings,
    settingsRepository: SettingsRepository,
    onOpenFindInPage: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val siteTabCount = tabs.count { it.openedBySite }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Open Tabs (${tabs.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = {
                        browserManager.createNewTab(initialUrl = "https://duckduckgo.com", select = true, isPrivate = true)
                        onDismiss()
                    }) { Text("Private") }
                    OutlinedButton(onClick = {
                        browserManager.createNewTab(initialUrl = settings.homeUrl, select = true, isContainer = true)
                        onDismiss()
                        Toast.makeText(context, "Opened Burner Container tab (isolated cookies)", Toast.LENGTH_SHORT).show()
                    }) { Text("Burner") }
                    Button(onClick = {
                        browserManager.createNewTab(initialUrl = settings.homeUrl, select = true)
                        onDismiss()
                    }) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Text("New")
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { onDismiss(); browserManager.toggleReaderMode() }, modifier = Modifier.weight(1f)) { Text("Reader") }
                OutlinedButton(onClick = { onDismiss(); browserManager.toggleElementZapper() }, modifier = Modifier.weight(1f)) { Text("Zapper") }
                OutlinedButton(onClick = { onDismiss(); onOpenFindInPage() }, modifier = Modifier.weight(1f)) { Text("Find") }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val activeHost = remember(activeTab.url) { runCatching { Uri.parse(activeTab.url).host.orEmpty() }.getOrDefault("") }
                if (activeHost.isNotBlank()) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                settingsRepository.saveDomainPreference(
                                    host = activeHost,
                                    desktopMode = settings.desktopMode,
                                    targetLangCode = settings.defaultTargetLangCode,
                                )
                            }
                            Toast.makeText(
                                context,
                                "Saved Desktop=${if (settings.desktopMode) "ON" else "OFF"} & Lang=${settings.defaultTargetLangCode} for $activeHost",
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("Pin Site Prefs", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                OutlinedButton(
                    onClick = { browserManager.closeAllTabs(settings.homeUrl); onDismiss() },
                    modifier = Modifier.weight(1f),
                ) { Text("Close All") }
            }
            if (siteTabCount > 0) {
                OutlinedButton(
                    onClick = {
                        val closed = browserManager.closeSiteOpenedTabs(settings.homeUrl)
                        Toast.makeText(context, "Closed $closed site-opened tab(s)", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Close Site Popups ($siteTabCount)") }
            }

            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                items(tabs, key = { it.id }, contentType = { "tab" }) { tab ->
                    val isActive = tab.id == activeTab.id
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = when {
                                tab.isPrivate && isActive -> Color(0xFF3B1F54)
                                tab.isPrivate -> Color(0xFF261736)
                                tab.isContainer && isActive -> Color(0xFF115E59)
                                tab.isContainer -> Color(0xFF134E4A)
                                isActive -> MaterialTheme.colorScheme.primaryContainer
                                else -> MaterialTheme.colorScheme.surfaceVariant
                            },
                        ),
                        modifier = Modifier.fillMaxWidth().clickable { browserManager.selectTab(tab.id); onDismiss() },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                val prefix = when {
                                    tab.isPrivate -> "[Private] "
                                    tab.openedBySite -> "[Site Tab] "
                                    else -> ""
                                }
                                Text(
                                    text = "$prefix${tab.title.ifBlank { "New Tab" }}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = tab.url.ifBlank { "about:blank" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(onClick = { browserManager.closeTab(tab.id, settings.homeUrl) }) {
                                Icon(Icons.Default.Close, contentDescription = "Close Tab")
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}
