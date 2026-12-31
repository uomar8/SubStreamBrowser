package com.substream.browser.ai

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
import com.substream.browser.MainActivity
import com.substream.browser.R

class ModelDownloadService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        instance = this
        createNotificationChannel()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SubStream:ModelDownloadWake").apply {
            setReferenceCounted(false)
            acquire(10 * 60 * 1000L)
        }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = wm.createWifiLock(mode, "SubStream:ModelDownloadWifi").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startPending = false
        val statusText = intent?.getStringExtra(EXTRA_STATUS) ?: "Downloading AI model in background…"
        val notification = buildNotificationStatic(this, statusText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notification)
        }
        if (intent?.action == ACTION_STOP || stopRequested) {
            stopRequested = false
            isRunning = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        isRunning = true
        wakeLock?.acquire(10 * 60 * 1000L)
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        isRunning = false
        stopRequested = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        isRunning = false
        startPending = false
        if (instance === this) instance = null
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wakeLock = null
        wifiLock = null
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "AI Model Downloads",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = "Keeps AI model downloads running when the app is in the background."
                    },
                )
            }
        }
    }

    companion object {
        private const val CHANNEL_ID = "substream_model_download"
        private const val NOTIF_ID = 4103
        private const val ACTION_STOP = "com.substream.browser.ai.STOP_DOWNLOAD_SERVICE"
        private const val EXTRA_STATUS = "status"
        @Volatile private var isRunning = false
        @Volatile private var startPending = false
        @Volatile private var stopRequested = false
        @Volatile private var instance: ModelDownloadService? = null

        private fun buildNotificationStatic(context: Context, statusText: String): Notification {
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pendingOpen = PendingIntent.getActivity(
                context, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentTitle("SubStream AI Model Download")
                .setContentText(statusText)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pendingOpen)
                .build()
        }

        fun startOrUpdate(context: Context, statusText: String) {
            val appCtx = context.applicationContext
            stopRequested = false
            if (isRunning) {
                runCatching {
                    instance?.wakeLock?.acquire(10 * 60 * 1000L)
                    val nm = appCtx.getSystemService(NotificationManager::class.java)
                    nm?.notify(NOTIF_ID, buildNotificationStatic(appCtx, statusText))
                }
                return
            }
            if (startPending) return
            startPending = true
            val intent = Intent(appCtx, ModelDownloadService::class.java).apply {
                putExtra(EXTRA_STATUS, statusText)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(intent)
                } else {
                    appCtx.startService(intent)
                }
            }.onFailure {
                startPending = false
            }
        }

        fun stop(context: Context) {
            stopRequested = true
            if (!isRunning) return
            isRunning = false
            val appCtx = context.applicationContext
            runCatching { appCtx.stopService(Intent(appCtx, ModelDownloadService::class.java)) }
        }
    }
}
