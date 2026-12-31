package com.substream.browser.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.substream.browser.R

@Composable
fun MainBottomBar(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    onOpenPlayer: () -> Unit,
    detectedVideoCount: Int,
    activeDownloadCount: Int,
    globalDlLabel: String?,
    globalDlProgress: Float,
    onClickGlobalDl: () -> Unit,
    showMiniPlayer: Boolean,
    miniTitle: String,
    miniIsPlaying: Boolean,
    miniIsBuffering: Boolean,
    miniPosMs: Long,
    miniDurationMs: Long,
    miniBufferedAheadMs: Long,
    onTogglePlayPause: () -> Unit,
    onStopPlayer: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        GlobalProgressChip(
            label = globalDlLabel,
            progress = globalDlProgress,
            onClick = onClickGlobalDl,
        )
        MiniPlayerBar(
            visible = showMiniPlayer,
            title = miniTitle,
            isPlaying = miniIsPlaying,
            isBuffering = miniIsBuffering,
            currentPosMs = miniPosMs,
            durationMs = miniDurationMs,
            bufferedAheadMs = miniBufferedAheadMs,
            onOpenPlayer = onOpenPlayer,
            onTogglePlayPause = onTogglePlayPause,
            onStop = onStopPlayer,
        )
        NavigationBar {
            NavigationBarItem(
                selected = selectedTab == 0,
                onClick = { onSelectTab(0) },
                icon = { Icon(Icons.Default.Language, contentDescription = stringResource(R.string.nav_browser)) },
                label = { Text(stringResource(R.string.nav_browser), maxLines = 1) },
            )
            NavigationBarItem(
                selected = selectedTab == 1,
                onClick = { onSelectTab(1) },
                icon = {
                    BadgedBox(
                        badge = {
                            val count = if (activeDownloadCount > 0) activeDownloadCount else detectedVideoCount
                            if (count > 0) Badge { Text("$count") }
                        },
                    ) {
                        Icon(Icons.Default.Download, contentDescription = stringResource(R.string.nav_picker))
                    }
                },
                label = { Text(stringResource(R.string.nav_picker), maxLines = 1) },
            )
            NavigationBarItem(
                selected = selectedTab == 2,
                onClick = onOpenPlayer,
                icon = { Icon(Icons.Default.PlayCircle, contentDescription = stringResource(R.string.nav_player)) },
                label = { Text(stringResource(R.string.nav_player), maxLines = 1) },
            )
            NavigationBarItem(
                selected = selectedTab == 3,
                onClick = { onSelectTab(3) },
                icon = { Icon(Icons.Default.Bookmarks, contentDescription = stringResource(R.string.nav_library)) },
                label = { Text(stringResource(R.string.nav_library), maxLines = 1) },
            )
            NavigationBarItem(
                selected = selectedTab == 4,
                onClick = { onSelectTab(4) },
                icon = { Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.nav_settings)) },
                label = { Text(stringResource(R.string.nav_settings), maxLines = 1) },
            )
        }
    }
}
/** Edge navigation rail for tablets / expanded screens (>= 600dp width). */
@Composable
fun MainNavigationRail(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    onOpenPlayer: () -> Unit,
    detectedVideoCount: Int,
    activeDownloadCount: Int,
    modifier: Modifier = Modifier,
) {
    NavigationRail(modifier = modifier) {
        Spacer(Modifier.weight(1f))
        NavigationRailItem(
            selected = selectedTab == 0,
            onClick = { onSelectTab(0) },
            icon = { Icon(Icons.Default.Language, contentDescription = stringResource(R.string.nav_browser)) },
            label = { Text(stringResource(R.string.nav_browser), maxLines = 1) },
        )
        NavigationRailItem(
            selected = selectedTab == 1,
            onClick = { onSelectTab(1) },
            icon = {
                BadgedBox(
                    badge = {
                        val count = if (activeDownloadCount > 0) activeDownloadCount else detectedVideoCount
                        if (count > 0) Badge { Text("$count") }
                    },
                ) {
                    Icon(Icons.Default.Download, contentDescription = stringResource(R.string.nav_picker))
                }
            },
            label = { Text(stringResource(R.string.nav_picker), maxLines = 1) },
        )
        NavigationRailItem(
            selected = selectedTab == 2,
            onClick = onOpenPlayer,
            icon = { Icon(Icons.Default.PlayCircle, contentDescription = stringResource(R.string.nav_player)) },
            label = { Text(stringResource(R.string.nav_player), maxLines = 1) },
        )
        NavigationRailItem(
            selected = selectedTab == 3,
            onClick = { onSelectTab(3) },
            icon = { Icon(Icons.Default.Bookmarks, contentDescription = stringResource(R.string.nav_library)) },
            label = { Text(stringResource(R.string.nav_library), maxLines = 1) },
        )
        NavigationRailItem(
            selected = selectedTab == 4,
            onClick = { onSelectTab(4) },
            icon = { Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.nav_settings)) },
            label = { Text(stringResource(R.string.nav_settings), maxLines = 1) },
        )
        Spacer(Modifier.weight(1f))
    }
}
