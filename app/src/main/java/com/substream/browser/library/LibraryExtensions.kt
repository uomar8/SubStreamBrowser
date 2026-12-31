package com.substream.browser.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.substream.browser.R
import com.substream.browser.data.OfflineDownloadItem
import com.substream.browser.ui.components.SectionHeader
import com.substream.browser.ui.components.minTouchTarget

/**
 * AI-NOTE: Library UX helpers (ROADMAP Tier B7): Continue Watching strip and Sort/Compact toggle.
 * Kept in a separate file so LibraryScreen.kt stays under the 600-line file-size guard.
 */
@Composable
fun LibrarySortAndLayoutRow(
    sortAlpha: Boolean,
    compactMode: Boolean,
    onToggleSort: () -> Unit,
    onToggleCompact: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !sortAlpha,
                onClick = { if (sortAlpha) onToggleSort() },
                label = { Text("Recent") },
                leadingIcon = { Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = null) },
            )
            FilterChip(
                selected = sortAlpha,
                onClick = { if (!sortAlpha) onToggleSort() },
                label = { Text("A–Z") },
            )
        }
        IconButton(
            onClick = onToggleCompact,
            modifier = Modifier.minTouchTarget(),
        ) {
            Icon(
                imageVector = if (compactMode) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                contentDescription = if (compactMode) "Switch to card view" else "Switch to compact view",
            )
        }
    }
}

@Composable
fun ContinueWatchingStrip(
    downloads: List<OfflineDownloadItem>,
    onPlay: (OfflineDownloadItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val playable = downloads.filter { !it.isDownloading && it.progress >= 0.99f }.take(6)
    if (playable.isEmpty()) return

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SectionHeader(title = stringResource(R.string.library_continue_watching))
        val cardWidth = if (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600) 240.dp else 180.dp
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(playable, key = { it.id }, contentType = { "recent" }) { rec ->
                Card(
                    modifier = Modifier
                        .width(cardWidth)
                        .clickable { onPlay(rec) },
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = rec.title,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        LinearProgressIndicator(
                            progress = { 1f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}
