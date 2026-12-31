package com.substream.browser.browser

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BlockedPopupEvent(
    val id: String,
    val tabId: String,
    val url: String,
    val kind: String,
    val timestampMs: Long = System.currentTimeMillis(),
)

@Composable
fun BlockedPopupsBadgeButton(
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(36.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
    ) {
        Icon(
            imageVector = Icons.Default.Shield,
            contentDescription = "Blocked Popups ($count)",
            tint = if (count > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 2.dp, end = 1.dp)
                .clip(CircleShape)
                .background(if (count > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 4.dp, vertical = 0.5.dp),
        ) {
            Text(
                text = if (count > 99) "99+" else "$count",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = if (count > 0) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun BlockedPopupsDialog(
    popups: List<BlockedPopupEvent>,
    currentPageUrl: String,
    popupAllowedDomains: Set<String>,
    onToggleAllowDomain: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val host = runCatching { Uri.parse(currentPageUrl).host?.lowercase().orEmpty() }.getOrDefault("")
    val isAllowed = host.isNotBlank() && BrowserShield.isPopupAllowed(currentPageUrl, popupAllowedDomains)
    val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Blocked Popups (${popups.size})") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (host.isNotBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (isAllowed) "Popups allowed on $host" else "Popups blocked on $host",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextButton(onClick = { onToggleAllowDomain(host) }) {
                            Text(if (isAllowed) "Block" else "Allow")
                        }
                    }
                    HorizontalDivider()
                }
                if (popups.isEmpty()) {
                    Text(
                        "No popups or external redirects blocked on this tab yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(popups, key = { it.id }) { item ->
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            "${item.kind} · ${timeFmt.format(Date(item.timestampMs))}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            item.url.ifBlank { "(blank popup)" },
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (item.url.startsWith("http://", true) || item.url.startsWith("https://", true)) {
                                        IconButton(
                                            onClick = {
                                                onOpenUrl(item.url)
                                                onDismiss()
                                                Toast.makeText(context, "Opened in new tab", Toast.LENGTH_SHORT).show()
                                            },
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Open in new tab", modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = {
            if (popups.isNotEmpty()) {
                TextButton(onClick = onClear) { Text("Clear") }
            }
        },
    )
}
