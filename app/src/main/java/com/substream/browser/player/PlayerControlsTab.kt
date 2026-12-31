package com.substream.browser.player

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.substream.browser.data.AppSettings
import com.substream.browser.data.OfflineDownloadManager
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.SubtitleDisplayMode
import com.substream.browser.model.SubtitleTrack
import com.substream.browser.model.TargetLanguage
import com.substream.browser.model.VideoStream
import com.substream.browser.subtitle.SubtitleCleaner

/**
 * Portrait Tab 0: Stream & Subtitle selectors, translation controls, timing/FPS tools,
 * and live translation progress/status. Receives only the minimal state and callbacks it needs.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlayerControlsTab(
    context: Context,
    videos: List<VideoStream>,
    selectedVideo: VideoStream?,
    onSelectVideo: (String) -> Unit,
    subtitles: List<SubtitleTrack>,
    selectedSubtitle: SubtitleTrack?,
    onSelectSubtitle: (String?) -> Unit,
    onOpenLocalSubtitle: () -> Unit,
    targetLang: TargetLanguage,
    onSelectTargetLang: (String) -> Unit,
    isTranslating: Boolean,
    translateProgress: Float,
    statusMessage: String,
    cues: List<SubtitleCue>,
    onTranslate: () -> Unit,
    onCancelTranslation: () -> Unit,
    pageTitle: String,
    displayMode: SubtitleDisplayMode,
    onSelectDisplayMode: (SubtitleDisplayMode) -> Unit,
    onOpenStyleSheet: () -> Unit,
    subOffsetMs: Long,
    onChangeSubOffset: (Long) -> Unit,
    onUpdateCues: (List<SubtitleCue>) -> Unit,
    downloadManager: OfflineDownloadManager,
    settings: AppSettings,
    isGoogleCoolingDown: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PlayerSection {
            PlayerStreamActionBar(
                videos = videos,
                selectedVideo = selectedVideo,
                onSelectVideo = onSelectVideo,
                subtitles = subtitles,
                selectedSubtitle = selectedSubtitle,
                onSelectSubtitle = onSelectSubtitle,
                onOpenLocalSubtitle = onOpenLocalSubtitle,
                targetLang = targetLang,
                onSelectTargetLang = onSelectTargetLang,
                isTranslating = isTranslating,
                cues = cues,
                onTranslate = onTranslate,
                pageTitle = pageTitle,
                displayMode = displayMode,
                downloadManager = downloadManager,
                settings = settings,
                isGoogleCoolingDown = isGoogleCoolingDown,
            )

            PlayerSubtitleControlRow(
                displayMode = displayMode,
                onSelectDisplayMode = onSelectDisplayMode,
                onOpenStyleSheet = onOpenStyleSheet,
                subOffsetMs = subOffsetMs,
                onChangeSubOffset = onChangeSubOffset,
                isTranslating = isTranslating,
                translateProgress = translateProgress,
                onCancelTranslation = onCancelTranslation,
            )

            if (cues.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = false,
                        onClick = {
                            val (fixed, count) = SubtitleCleaner.lintTimings(cues)
                            onUpdateCues(fixed)
                            Toast.makeText(
                                context,
                                if (count > 0) "Fixed $count timing overlap/flash issue(s)" else "Subtitles already clean!",
                                Toast.LENGTH_SHORT,
                            ).show()
                        },
                        label = { Text("Lint Timings", maxLines = 1, softWrap = false) },
                    )
                    FilterChip(
                        selected = false,
                        onClick = {
                            onUpdateCues(SubtitleCleaner.convertFps(cues, 23.976, 25.0))
                            Toast.makeText(context, "Converted 23.976 → 25 fps", Toast.LENGTH_SHORT).show()
                        },
                        label = { Text("23.976→25", maxLines = 1, softWrap = false) },
                    )
                    FilterChip(
                        selected = false,
                        onClick = {
                            onUpdateCues(SubtitleCleaner.convertFps(cues, 25.0, 23.976))
                            Toast.makeText(context, "Converted 25 → 23.976 fps", Toast.LENGTH_SHORT).show()
                        },
                        label = { Text("25→23.976", maxLines = 1, softWrap = false) },
                    )
                }
            }

            if (isTranslating || translateProgress > 0f) {
                LinearProgressIndicator(
                    progress = { translateProgress },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Text(
                text = statusMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
