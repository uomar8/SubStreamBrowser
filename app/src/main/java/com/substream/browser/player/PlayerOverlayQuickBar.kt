package com.substream.browser.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Collapsible MX-style horizontal circular quick-action bar for the fullscreen video overlay:
 * A-B Repeat, Screen Lock, HW/SW Decoder toggle, Screenshot, Night Mode, Fast Seek, Mute.
 */
@Composable
fun PlayerOverlayQuickBar(
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    isLocked: Boolean,
    onToggleLock: () -> Unit,
    abStartMs: Long?,
    abEndMs: Long?,
    onTapAbRepeat: () -> Unit,
    isSwDecoder: Boolean,
    onToggleDecoder: () -> Unit,
    nightMode: Boolean,
    onToggleNightMode: () -> Unit,
    isMuted: Boolean,
    onToggleMute: () -> Unit,
    fastSeek: Boolean,
    onToggleFastSeek: () -> Unit,
    onScreenshot: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(Color(0x99000000))
                .clickable(onClick = onToggleExpand),
        ) {
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = if (expanded) "Collapse quick tools" else "Expand quick tools",
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }

        AnimatedVisibility(visible = expanded) {
            Row(
                modifier = Modifier
                    .background(Color(0x88000000), RoundedCornerShape(20.dp))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val abLabel = when {
                    abStartMs != null && abEndMs != null -> "A-B ✓"
                    abStartMs != null -> "Set B"
                    else -> "A-B"
                }
                QuickPillButton(
                    icon = Icons.Default.Repeat,
                    label = abLabel,
                    active = abStartMs != null,
                    onClick = onTapAbRepeat,
                )
                QuickPillButton(
                    icon = if (isLocked) Icons.Default.Lock else Icons.Default.LockOpen,
                    label = if (isLocked) "Locked" else "Lock",
                    active = isLocked,
                    onClick = onToggleLock,
                )
                QuickPillTextButton(
                    badge = if (isSwDecoder) "SW" else "HW",
                    label = if (isSwDecoder) "CPU" else "GPU",
                    active = isSwDecoder,
                    onClick = onToggleDecoder,
                )
                QuickPillButton(
                    icon = Icons.Default.CameraAlt,
                    label = "Snap",
                    active = false,
                    onClick = onScreenshot,
                )
                QuickPillButton(
                    icon = Icons.Default.NightsStay,
                    label = "Night",
                    active = nightMode,
                    onClick = onToggleNightMode,
                )
                QuickPillButton(
                    icon = Icons.Default.FastForward,
                    label = "FastSeek",
                    active = fastSeek,
                    onClick = onToggleFastSeek,
                )
                QuickPillButton(
                    icon = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    label = if (isMuted) "Muted" else "Audio",
                    active = isMuted,
                    onClick = onToggleMute,
                )
            }
        }
    }
}

@Composable
private fun QuickPillButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(if (active) Color(0xFF38BDF8) else Color(0x44FFFFFF)),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (active) Color.Black else Color.White,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            text = label,
            color = Color.White,
            fontSize = 9.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
        )
    }
}

@Composable
private fun QuickPillTextButton(
    badge: String,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(if (active) Color(0xFFF59E0B) else Color(0x44FFFFFF)),
        ) {
            Text(
                text = badge,
                color = if (active) Color.Black else Color.White,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Text(
            text = label,
            color = Color.White,
            fontSize = 9.sp,
        )
    }
}
