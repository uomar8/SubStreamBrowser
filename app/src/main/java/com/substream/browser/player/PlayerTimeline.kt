package com.substream.browser.player

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.provider.OpenableColumns
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import com.substream.browser.data.AppSettings
import com.substream.browser.data.MediaSessionRepository
import com.substream.browser.data.PlaybackResumeStore
import com.substream.browser.data.SettingsRepository
import com.substream.browser.model.MediaSessionState
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.SubtitleDisplayMode
import com.substream.browser.model.TargetLanguage
import com.substream.browser.settings.SubtitleStyleControls
import com.substream.browser.subtitle.KeylessGoogleTranslator
import com.substream.browser.subtitle.SubtitleCleaner
import com.substream.browser.subtitle.SubtitleExporter
import com.substream.browser.subtitle.SubtitleLoader
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.URLEncoder
import java.util.Locale

// AI-NOTE: `BufferedTimelineSlider` — drag is tracked LOCALLY and ExoPlayer is seeked ONCE on release
// (fixes v0.9.3 seek lag). Do not call seekTo() from onValueChange. Also holds small pure helpers.

@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BufferedTimelineSlider(
    currentPosMs: Long,
    bufferedPosMs: Long,
    durationMs: Long,
    onScrubChange: (Long?) -> Unit = {},
    onSeek: (Long) -> Unit,
) {
    val safeDur = durationMs.coerceAtLeast(1L).toFloat()
    val bufFraction = (bufferedPosMs.toFloat() / safeDur).coerceIn(0f, 1f)
    var isDragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    var pendingSeekTarget by remember { mutableStateOf<Float?>(null) }

    // Clear the brief post-release lock once ExoPlayer's reported position catches up or times out
    LaunchedEffect(pendingSeekTarget, currentPosMs) {
        val target = pendingSeekTarget ?: return@LaunchedEffect
        if (kotlin.math.abs(currentPosMs.toFloat() - target) < 1500f) {
            pendingSeekTarget = null
        } else {
            delay(800)
            pendingSeekTarget = null
        }
    }

    val pending = pendingSeekTarget
    val displayedValue = when {
        isDragging -> dragValue
        pending != null -> pending
        else -> currentPosMs.toFloat()
    }.coerceIn(0f, safeDur)

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.CenterStart,
    ) {
        // Cyan buffered-ahead track directly behind the Slider
        LinearProgressIndicator(
            progress = { bufFraction },
            color = Color(0x9938BDF8),
            trackColor = Color(0x33FFFFFF),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
                .height(4.dp),
        )
        @Suppress("DEPRECATION")
        Slider(
            value = displayedValue,
            onValueChange = { newVal ->
                isDragging = true
                dragValue = newVal
                onScrubChange(newVal.toLong())
            },
            onValueChangeFinished = {
                val target = dragValue
                isDragging = false
                pendingSeekTarget = target
                onScrubChange(null)
                onSeek(target.toLong())
            },
            valueRange = 0f..safeDur,
            colors = androidx.compose.material3.SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
                inactiveTrackColor = Color.Transparent,
            ),
            thumb = {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                )
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

internal fun friendlyCodecLabel(codecs: String?, mimeType: String?): String {
    val c = (codecs ?: "").lowercase(Locale.US)
    val m = (mimeType ?: "").lowercase(Locale.US)
    return when {
        "av01" in c || "av01" in m -> "AV1"
        "hev1" in c || "hvc1" in c || "hevc" in m -> "HEVC"
        "vp09" in c || "vp9" in m -> "VP9"
        "vp08" in c || "vp8" in m -> "VP8"
        "avc1" in c || "avc3" in c || "avc" in m -> "H.264"
        "opus" in c || "opus" in m -> "Opus"
        "mp4a" in c || "mp4a" in m -> "AAC"
        "flac" in c || "flac" in m -> "FLAC"
        "vorbis" in c || "vorbis" in m -> "Vorbis"
        else -> ""
    }
}

internal fun queryDisplayName(context: android.content.Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()
}

internal fun formatMmSs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}
