package com.substream.browser.player

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import com.substream.browser.model.SubtitleCue
import com.substream.browser.subtitle.SubtitleExporter
import java.util.Locale

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PlayerSubtitleListTab(
    context: Context,
    exoPlayer: ExoPlayer,
    cues: List<SubtitleCue>,
    visibleCues: List<SubtitleCue>,
    activeCue: SubtitleCue?,
    focusCueIndex: Int?,
    cueListState: LazyListState,
    subtitleSearchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    bookmarkedCueIndices: Set<Int>,
    onToggleBookmark: (Int) -> Unit,
    showBookmarkedOnly: Boolean,
    onToggleBookmarkedOnly: () -> Unit,
    autoFollowCue: Boolean,
    onToggleAutoFollow: () -> Unit,
    targetLangCode: String,
    effectiveSubPosMs: Long,
    currentPosMs: Long,
    subOffsetMs: Long,
    onSubOffsetChange: (Long) -> Unit,
    onEditCue: (SubtitleCue) -> Unit,
    onLookupCue: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (cues.isNotEmpty()) {
            OutlinedTextField(
                value = subtitleSearchQuery,
                onValueChange = onSearchQueryChange,
                singleLine = true,
                placeholder = { Text("Search subtitles...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (subtitleSearchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchQueryChange("") }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear Search")
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                textStyle = MaterialTheme.typography.bodySmall,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = false,
                    onClick = {
                        val prev = cues.lastOrNull { it.startMs < (effectiveSubPosMs - 400L) }
                        if (prev != null) exoPlayer.seekTo((prev.startMs - subOffsetMs).coerceAtLeast(0L))
                    },
                    label = { Text("◀ Cue", maxLines = 1, softWrap = false) },
                )
                FilterChip(
                    selected = false,
                    onClick = {
                        val next = cues.firstOrNull { it.startMs > (effectiveSubPosMs + 200L) }
                        if (next != null) exoPlayer.seekTo((next.startMs - subOffsetMs).coerceAtLeast(0L))
                    },
                    label = { Text("Cue ▶", maxLines = 1, softWrap = false) },
                )
                if (bookmarkedCueIndices.isNotEmpty()) {
                    FilterChip(
                        selected = showBookmarkedOnly,
                        onClick = onToggleBookmarkedOnly,
                        label = { Text("★ ${bookmarkedCueIndices.size}", maxLines = 1, softWrap = false) },
                    )
                    FilterChip(
                        selected = false,
                        onClick = {
                            val saved = cues.filter { it.index in bookmarkedCueIndices }
                            runCatching {
                                SubtitleExporter.shareBookmarkedCsv(context, saved, targetLangCode)
                            }.onFailure {
                                Toast.makeText(context, "CSV export failed: ${it.message}", Toast.LENGTH_SHORT).show()
                            }
                        },
                        label = { Text("CSV", maxLines = 1, softWrap = false) },
                    )
                }
                Spacer(Modifier.weight(1f))
                FilterChip(
                    selected = autoFollowCue,
                    onClick = onToggleAutoFollow,
                    label = { Text(if (autoFollowCue) "Follow" else "Manual", maxLines = 1, softWrap = false) },
                )
            }
            Spacer(Modifier.height(4.dp))
        }

        if (visibleCues.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = when {
                        cues.isEmpty() -> "No subtitles loaded yet.\nPick or load a subtitle track in the Controls tab."
                        showBookmarkedOnly -> "No bookmarked lines yet.\nTap ☆ on any subtitle line to save it."
                        else -> "No cues match \"$subtitleSearchQuery\"."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            LazyColumn(
                state = cueListState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(visibleCues, key = { it.index }, contentType = { "cue" }) { cue ->
                    val isCurrent = activeCue?.index == cue.index
                    val isRecent = !isCurrent && focusCueIndex == cue.index
                    val isBookmarked = cue.index in bookmarkedCueIndices
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = when {
                                isCurrent -> Color(0xFF2B2410)
                                isRecent -> MaterialTheme.colorScheme.secondaryContainer
                                else -> MaterialTheme.colorScheme.surfaceContainer
                            },
                        ),
                        border = when {
                            isCurrent -> BorderStroke(2.dp, Color(0xFFFACC15))
                            isRecent -> BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                            else -> null
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = {
                                    exoPlayer.seekTo((cue.startMs - subOffsetMs).coerceAtLeast(0L))
                                    exoPlayer.play()
                                },
                                onLongClick = {
                                    val newOffset = (cue.startMs - currentPosMs).coerceIn(-60_000L, 60_000L)
                                    onSubOffsetChange(newOffset)
                                    val sign = if (newOffset > 0) "+" else ""
                                    Toast.makeText(
                                        context,
                                        "Synced to cue (${sign}${String.format(Locale.US, "%.2f", newOffset / 1000.0)}s)",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                },
                            ),
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (isCurrent) {
                                        "▶ NOW · ${formatMmSs(cue.startMs)} → ${formatMmSs(cue.endMs)}"
                                    } else {
                                        "${formatMmSs(cue.startMs)} → ${formatMmSs(cue.endMs)}"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isCurrent) Color(0xFFFACC15) else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = if (isBookmarked) "★" else "☆",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isBookmarked) Color(0xFFFACC15) else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .clickable { onToggleBookmark(cue.index) }
                                            .padding(horizontal = 4.dp, vertical = 2.dp),
                                    )
                                    Text(
                                        text = "Edit",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isCurrent) Color(0xFFFDE047) else MaterialTheme.colorScheme.secondary,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier
                                            .clickable { onEditCue(cue) }
                                            .padding(horizontal = 4.dp, vertical = 2.dp),
                                    )
                                    Text(
                                        text = "Words",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isCurrent) Color(0xFFFDE047) else MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clickable { onLookupCue(cue.text) }
                                            .padding(horizontal = 4.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            Text(
                                text = cue.text,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isCurrent) Color.White else MaterialTheme.colorScheme.onSurface,
                            )
                            val translatedText = cue.translatedText
                            if (!translatedText.isNullOrBlank()) {
                                Text(
                                    text = translatedText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isCurrent) Color(0xFFFDE047) else MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
