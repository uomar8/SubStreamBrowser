package com.substream.browser.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.substream.browser.MainActivity

/**
 * Lightweight mediaPlayback Foreground Service that keeps CPU & Wi-Fi awake while
 * ExoPlayer pre-buffers or plays in the background / with the screen locked.
 * Stops automatically when the user taps Stop or closes the app from Recents.
 */
class BackgroundBufferService : Service() {

    companion object {
        private const val CHANNEL_ID = "substream_buffer_channel"
        private const val NOTIF_ID = 4102
        const val ACTION_START_OR_UPDATE = "com.substream.browser.ACTION_BUFFER_UPDATE"
        const val ACTION_STOP = "com.substream.browser.ACTION_BUFFER_STOP"
        private const val EXTRA_STATUS = "status_text"

        @Volatile
        var onStopRequested: (() -> Unit)? = null

        @Volatile
        private var isRunning: Boolean = false
        @Volatile
        private var startPending: Boolean = false
        @Volatile
        private var stopRequested: Boolean = false

        fun startOrUpdate(context: Context, statusText: String) {
            val appCtx = context.applicationContext
            stopRequested = false
            if (isRunning) {
                runCatching {
                    val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIF_ID, buildNotificationStatic(appCtx, statusText))
                }
                return
            }
            if (startPending) return
            startPending = true
            runCatching {
                val intent = Intent(appCtx, BackgroundBufferService::class.java).apply {
                    action = ACTION_START_OR_UPDATE
                    putExtra(EXTRA_STATUS, statusText)
                }
                ContextCompat.startForegroundService(appCtx, intent)
            }.onFailure {
                startPending = false
            }
        }

        fun stop(context: Context) {
            stopRequested = true
            if (!isRunning) return
            isRunning = false
            runCatching {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, BackgroundBufferService::class.java),
                )
            }
        }

        private fun buildNotificationStatic(context: Context, statusText: String): Notification {
            val openIntent = PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val stopIntent = PendingIntent.getService(
                context,
                1,
                Intent(context, BackgroundBufferService::class.java).apply { action = ACTION_STOP },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("SubStream Player")
                .setContentText(statusText)
                .setContentIntent(openIntent)
                .setOngoing(true)
                .setSilent(true)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
                .build()
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        ensureChannel()
        acquireLocks()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startPending = false
        val status = intent?.getStringExtra(EXTRA_STATUS) ?: "Buffering video in background..."
        val notification = buildNotificationStatic(this, status)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        }
        if (intent?.action == ACTION_STOP || stopRequested) {
            stopRequested = false
            isRunning = false
            if (intent?.action == ACTION_STOP) onStopRequested?.invoke()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        isRunning = true
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        isRunning = false
        onStopRequested?.invoke()
        stopSelf()
    }

    override fun onDestroy() {
        isRunning = false
        releaseLocks()
        super.onDestroy()
    }

    private fun acquireLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SubStream:BufferWakeLock").apply {
                setReferenceCounted(false)
                acquire(60 * 60 * 1000L) // 1 hour safety cap per session
            }
        }
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(mode, "SubStream:BufferWifiLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wakeLock = null
        wifiLock = null
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Video Playback & Background Buffering",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps video buffering smoothly when screen is off or in background."
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }
}
