package com.substream.browser.library

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.substream.browser.data.OfflineDownloadItem
import com.substream.browser.data.OfflineDownloadManager
import com.substream.browser.data.SettingsRepository
import com.substream.browser.ui.components.EmptyState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Type-safe Vault visibility gate: [Locked] holds no vaulted items,
 * guaranteeing vaulted downloads cannot be accidentally rendered before auth.
 */
sealed interface VaultUiState {
    data object Locked : VaultUiState
    data class Unlocked(val items: List<OfflineDownloadItem>) : VaultUiState
}

@Composable
fun LibraryDownloadsVaultTab(
    downloads: List<OfflineDownloadItem>,
    vaultIds: Set<String>,
    searchQuery: String,
    settingsRepository: SettingsRepository,
    downloadManager: OfflineDownloadManager,
    scope: CoroutineScope,
    onPlayLocalMedia: (videoUri: String, title: String, subtitleFilePath: String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var showVault by remember { mutableStateOf(false) }
    var vaultUnlocked by remember { mutableStateOf(false) }

    val vaultAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            vaultUnlocked = true
            showVault = true
        } else {
            Toast.makeText(context, "Vault unlock cancelled", Toast.LENGTH_SHORT).show()
        }
    }

    val publicDownloads = remember(downloads, vaultIds) { downloads.filterNot { it.id in vaultIds } }
    val vaultState: VaultUiState = remember(downloads, vaultIds, vaultUnlocked) {
        if (vaultUnlocked) VaultUiState.Unlocked(downloads.filter { it.id in vaultIds })
        else VaultUiState.Locked
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = !showVault,
                onClick = { showVault = false },
                label = { Text("Downloads (${publicDownloads.size})") },
            )
            FilterChip(
                selected = showVault,
                onClick = {
                    if (vaultState is VaultUiState.Unlocked) {
                        showVault = true
                    } else {
                        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                        @Suppress("DEPRECATION")
                        val intent = km?.createConfirmDeviceCredentialIntent(
                            "Private Vault",
                            "Verify PIN, pattern, or biometrics to view hidden downloads",
                        )
                        if (intent != null) {
                            vaultAuthLauncher.launch(intent)
                        } else {
                            vaultUnlocked = true
                            showVault = true
                            Toast.makeText(context, "No device screen lock set — Vault opened", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                label = {
                    Text(
                        when (vaultState) {
                            is VaultUiState.Unlocked -> "🔓 Vault (${vaultState.items.size})"
                            VaultUiState.Locked -> "🔒 Vault"
                        },
                    )
                },
            )
            if (vaultState is VaultUiState.Unlocked) {
                OutlinedButton(
                    onClick = {
                        vaultUnlocked = false
                        showVault = false
                    },
                ) {
                    Text("Lock")
                }
            }
        }

        val activeList = when {
            showVault && vaultState is VaultUiState.Unlocked -> vaultState.items
            showVault -> emptyList()
            else -> publicDownloads
        }
        val filtered = remember(activeList, searchQuery) {
            val q = searchQuery.trim().lowercase()
            if (q.isEmpty()) activeList
            else activeList.filter { it.title.lowercase().contains(q) }
        }
        if (filtered.isEmpty()) {
            EmptyState(
                icon = if (showVault) Icons.Default.Lock else Icons.Default.Download,
                title = if (showVault) "Private Vault is empty" else "No offline downloads yet",
                message = if (showVault) {
                    "Tap 🔒 on any downloaded video to hide it behind your phone's lock."
                } else {
                    "Open Player → Tools (Tune) → Download Offline (Video + Subtitles)."
                },
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filtered, key = { it.id }, contentType = { "download" }) { dl ->
                    val inVault = dl.id in vaultIds
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !dl.isDownloading && File(dl.videoPath).exists()) {
                                onPlayLocalMedia(
                                    Uri.fromFile(File(dl.videoPath)).toString(),
                                    dl.title,
                                    dl.subtitlePath,
                                )
                            },
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = dl.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val mb = dl.sizeBytes / (1024.0 * 1024.0)
                                    Text(
                                        text = "${dl.statusText} · ${String.format(Locale.US, "%.1f MB", mb)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        scope.launch { settingsRepository.toggleVaultDownload(dl.id) }
                                        Toast.makeText(
                                            context,
                                            if (inVault) "Moved out of Private Vault" else "Locked in Private Vault",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    },
                                ) {
                                    Text(if (inVault) "🔓" else "🔒")
                                }
                                if (!dl.isDownloading && File(dl.videoPath).exists()) {
                                    IconButton(onClick = {
                                        scope.launch(Dispatchers.IO) {
                                            val msg = downloadManager.exportToPublicDownloads(context, dl)
                                                .fold(onSuccess = { "Saved to $it" }, onFailure = { "Export failed: ${it.message}" })
                                            withContext(Dispatchers.Main) {
                                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }) { Icon(Icons.Default.Download, contentDescription = "Save to Public Downloads") }
                                    IconButton(onClick = {
                                        onPlayLocalMedia(Uri.fromFile(File(dl.videoPath)).toString(), dl.title, dl.subtitlePath)
                                    }) { Icon(Icons.Default.PlayArrow, contentDescription = "Play Offline") }
                                }
                                IconButton(onClick = { downloadManager.cancelOrDelete(dl.id) }) {
                                    Icon(Icons.Default.Close, contentDescription = "Delete")
                                }
                            }
                            if (dl.isDownloading) {
                                LinearProgressIndicator(
                                    progress = { dl.progress },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
