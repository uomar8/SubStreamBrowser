package com.substream.browser

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Intent
import android.graphics.drawable.Icon as AndroidIcon
import android.os.Build
import android.util.Rational

/**
 * Pure PiP & incoming-intent helpers extracted from [MainActivity] so it keeps comfortable
 * line-count headroom under the 602-line guard.
 */
internal object MainActivityHelpers {
    const val ACTION_PIP_CONTROL = "com.substream.browser.ACTION_PIP_CONTROL"
    const val EXTRA_PIP_CMD = "pip_cmd"
    const val CMD_REWIND = 1
    const val CMD_PLAY_PAUSE = 2
    const val CMD_FORWARD = 3

    fun buildPipParams(
        activity: Activity,
        isPlaying: Boolean,
        autoEnter: Boolean,
    ): PictureInPictureParams {
        fun pipPendingIntent(cmd: Int): PendingIntent {
            val intent = Intent(ACTION_PIP_CONTROL)
                .setPackage(activity.packageName)
                .putExtra(EXTRA_PIP_CMD, cmd)
            return PendingIntent.getBroadcast(
                activity,
                cmd,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val rewAction = RemoteAction(
            AndroidIcon.createWithResource(activity, android.R.drawable.ic_media_rew),
            "-10s",
            "Rewind 10 seconds",
            pipPendingIntent(CMD_REWIND),
        )
        val playPauseAction = RemoteAction(
            AndroidIcon.createWithResource(
                activity,
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
            ),
            if (isPlaying) "Pause" else "Play",
            if (isPlaying) "Pause playback" else "Resume playback",
            pipPendingIntent(CMD_PLAY_PAUSE),
        )
        val ffAction = RemoteAction(
            AndroidIcon.createWithResource(activity, android.R.drawable.ic_media_ff),
            "+10s",
            "Forward 10 seconds",
            pipPendingIntent(CMD_FORWARD),
        )
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .setActions(listOf(rewAction, playPauseAction, ffAction))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(autoEnter)
        }
        return builder.build()
    }

    @Volatile private var cachePromptShownThisLaunch = false

    @androidx.compose.runtime.Composable
    fun StartupCachePromptDialog() {
        val context = androidx.compose.ui.platform.LocalContext.current
        val visibleState = androidx.compose.runtime.remember {
            val show = !cachePromptShownThisLaunch
            cachePromptShownThisLaunch = true
            androidx.compose.runtime.mutableStateOf(show)
        }
        if (!visibleState.value) return
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { visibleState.value = false },
            title = { androidx.compose.material3.Text("Use Cached Data?") },
            text = {
                androidx.compose.material3.Text(
                    "Keep saved video and subtitle caches for faster loading, or clear all caches for a fresh start? Your settings, downloaded AI models, and offline downloads will NOT be changed.",
                )
            },
            confirmButton = {
                androidx.compose.material3.Button(onClick = { visibleState.value = false }) {
                    androidx.compose.material3.Text("Keep Cache")
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        visibleState.value = false
                        val appCtx = context.applicationContext
                        Thread {
                            val freedMb = com.substream.browser.data.StorageHygiene.clearRuntimeCaches(appCtx)
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                android.widget.Toast.makeText(
                                    appCtx,
                                    "Caches cleared (${freedMb} MB) — fresh start ready.",
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }.apply { isDaemon = true; start() }
                    },
                ) {
                    androidx.compose.material3.Text("Clear Cache (Fresh Start)")
                }
            },
        )
    }
}
