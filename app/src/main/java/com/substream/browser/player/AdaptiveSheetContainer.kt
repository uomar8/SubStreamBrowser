package com.substream.browser.player

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * Adaptive Material 3 sheet container:
 * - Compact portrait (<600dp): ModalBottomSheet with tonal surfaceContainerLow + 32% scrim.
 * - Medium/Expanded (>=600dp) or Landscape: Trailing-edge Side Sheet (auto-flips left in RTL)
 *   so video stays visible beside the controls, with a close icon button and 32% scrim.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AdaptiveSheetContainer(
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val config = LocalConfiguration.current
    val useSideSheet = config.screenWidthDp >= 600 || config.orientation == Configuration.ORIENTATION_LANDSCAPE
    val scrim = MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f)
    val surfaceColor = MaterialTheme.colorScheme.surfaceContainerLow

    if (!useSideSheet) {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            containerColor = surfaceColor,
            scrimColor = scrim,
            content = content,
        )
        return
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(scrim)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Surface(
                color = surfaceColor,
                shape = RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp),
                tonalElevation = 2.dp,
                modifier = Modifier
                    .fillMaxHeight()
                    .widthIn(min = 280.dp, max = 400.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close",
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        content = content,
                    )
                }
            }
        }
    }
}
