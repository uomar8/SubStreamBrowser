package com.substream.browser.data

import android.content.Context
import android.os.StatFs
import android.os.SystemClock
import com.substream.browser.model.AiTrace
import com.substream.browser.model.MediaSessionState
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Headless debug report & storage summary builder (zero Compose / GMS side effects).
 * Powers both the in-app Debug Diagnostics export and the debug-only
 * `com.substream.browser.action.DUMP_DEBUG_REPORT` adb broadcast receiver.
 */
object DebugReportBuilder {
    const val ACTION_DUMP_DEBUG_REPORT = "com.substream.browser.action.DUMP_DEBUG_REPORT"
    const val REPORT_FILE_NAME = "last_debug_report.txt"

    fun formatStorageSummary(context: Context): String {
        val appCtx = context.applicationContext
        val files = appCtx.filesDir
        val freeMb = runCatching { StatFs(files.absolutePath).availableBytes / (1024L * 1024L) }.getOrDefault(-1L)
        fun dirMb(dir: File): Long {
            if (!dir.exists()) return 0L
            return runCatching {
                dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } / (1024L * 1024L)
            }.getOrDefault(0L)
        }
        val modelsMb = dirMb(File(files, "ai_models"))
        val offlineMb = dirMb(File(files, "offline_downloads"))
        val torrentMb = dirMb(File(files, "torrent_streams"))
        val cacheMb = dirMb(File(appCtx.cacheDir, "media_cache"))
        return "Storage: freeDiskMB=$freeMb · modelsMB=$modelsMb · offlineMB=$offlineMb · torrentMB=$torrentMb · mediaCacheMB=$cacheMb"
    }

    fun formatSelfAuditLine(audit: DebugReportValidator.Result): String {
        val status = if (audit.passed) "PASS" else "FAIL"
        val infoCount = audit.findings.count { it.severity == DebugReportValidator.Severity.INFO }
        val ids = audit.findings.joinToString(",") { it.id }
        val suffix = if (ids.isNotEmpty()) ", ids=[$ids]" else ""
        return "Self-Audit: $status (errors=${audit.errorCount}, warnings=${audit.warnCount}, info=$infoCount$suffix)"
    }

    fun formatAudioOutSummary(context: Context): String = runCatching {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
        val outDevices = am?.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
        val route = outDevices.firstOrNull {
            it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET
        } ?: outDevices.firstOrNull {
            it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        } ?: outDevices.firstOrNull()
        val routeLabel = when (route?.type) {
            android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "EARPIECE"
            android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "SPEAKER"
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BT_A2DP"
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BT_SCO"
            android.media.AudioDeviceInfo.TYPE_BLE_HEADSET, android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER -> "BT_LE"
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET, android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "WIRED"
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET, android.media.AudioDeviceInfo.TYPE_USB_DEVICE -> "USB"
            android.media.AudioDeviceInfo.TYPE_HDMI, android.media.AudioDeviceInfo.TYPE_HDMI_ARC -> "HDMI"
            else -> route?.type?.let { "TYPE_$it" } ?: "UNKNOWN"
        }
        val latencyMs = am?.getProperty(android.media.AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.let {
            val frames = am.getProperty(android.media.AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toLongOrNull() ?: 0L
            val rate = it.toLongOrNull() ?: 0L
            if (rate > 0L && frames > 0L) (frames * 1000L) / rate else -1L
        } ?: -1L
        "AudioOut: route=$routeLabel · outLatencyMs=${if (latencyMs >= 0L) latencyMs else "—"}"
    }.getOrDefault("AudioOut: route=UNKNOWN · outLatencyMs=—")

    fun formatCachesSummary(context: Context): String {
        val appCtx = context.applicationContext
        val transKb = runCatching {
            File(appCtx.filesDir, "translation_cache").walkTopDown().filter { it.isFile }.sumOf { it.length() } / 1024L
        }.getOrDefault(0L)
        val mediaMb = runCatching { MediaCacheManager.stats(appCtx).mediaMb }.getOrDefault(0L)
        return "Caches: transKb=$transKb · whisperLoaded=${AiTrace.whisperModelLoaded} · mediaCache=${mediaMb}MB"
    }

    /** IO-thread-only zero-ADB OS memory & smaps breakdown + all 6 self-answering summary lines. */
    fun formatExtraDiagnosticsBlock(context: Context, subOffsetMs: Long = 0L): String {
        val appCtx = context.applicationContext
        val (pssLine, nativeLine) = RuntimeHealthTracker.captureMemoryBreakdown()
        val smapsOwners = RuntimeHealthTracker.captureTopSmapsOwners()
        val gpuGuard = com.substream.browser.ai.LocalBackendHealth(appCtx).describeCpuSafeMode() ?: "ok"
        return buildString {
            appendLine("Mem Breakdown (PSS): $pssLine")
            appendLine("Native Detail: $nativeLine")
            if (smapsOwners != null) appendLine("Top Mem Owners (smaps PSS): [$smapsOwners]")
            appendLine(AiTrace.formatHolderSummary())
            appendLine(AiTrace.formatAudioSyncSummary(subOffsetMs))
            appendLine(formatAudioOutSummary(appCtx))
            appendLine(AiTrace.formatAudioAiCoverageSummary())
            appendLine(formatCachesSummary(appCtx))
            append("GpuGuard: $gpuGuard")
        }
    }

    fun buildHeadlessReport(context: Context, state: MediaSessionState? = null): String {
        val appCtx = context.applicationContext
        val health = RuntimeHealthTracker.capture(appCtx)
        val lastCrash = CrashRecorder.readLastCrash(appCtx)
        val isHistoricalCrash = !lastCrash.isNullOrBlank() && lastCrash.contains("HIST(prev_build)")
        val ringErrors = AiTrace.getRecentErrors()
        val logcat = if (CrashRecorder.isLogcatInDebugEnabled(appCtx)) CrashRecorder.readSelfLogcat() else ""
        val body = buildString {
            appendLine("=== SubStream Browser Debug Report (Headless Dump, Links Redacted) ===")
            appendLine("Device: ${android.os.Build.MODEL} · API ${android.os.Build.VERSION.SDK_INT} · FDs=${health.fdCount} · Threads=${health.threadCount} · Therm=${health.thermalStatus}")
            if (health.fdBucketsSummary.isNotBlank()) appendLine("FD Buckets: ${health.fdBucketsSummary}")
            if (health.topFdTargets.isNotEmpty()) appendLine("FD Top: ${health.topFdSummary}")
            RuntimeHealthTracker.formatThreadGroupsOrNull()?.let { appendLine("Thread Groups: $it") }
            RuntimeHealthTracker.formatReportOrNull()?.let { appendLine("Runtime Health: $it") }
            RuntimeHealthTracker.formatMilestonesOrNull()?.let { appendLine("Milestones: $it") }
            appendLine(formatExtraDiagnosticsBlock(appCtx))
            appendLine(formatStorageSummary(appCtx))
            AiTrace.formatSubtitleQaSection()?.let { appendLine(it) }
            val aiSnap = AiTrace.snapshot.value
            appendLine(
                "AI Status: LLM=[${aiSnap.llmDeviceKind} · ${aiSnap.llmState.label} · ${aiSnap.llmSpeedLabel} · ${aiSnap.llmBackend} · ${aiSnap.llmModel} · ok=${aiSnap.llmOkWindows}/${aiSnap.llmOkWindows + aiSnap.llmFallbackWindows} · last=${aiSnap.llmLastMs}ms avg=${aiSnap.llmAvgMs}ms] · " +
                    "Whisper=[CPU ${aiSnap.whisperThreads}T · ${aiSnap.whisperState.label} · win=${aiSnap.whisperWindows}]",
            )
            appendLine("Coordinator: ${LogSanitizer.redactUrls(AiTrace.lastCoordinatorStatus)}")
            if (!lastCrash.isNullOrBlank()) {
                appendLine("=== Last Crash ===")
                appendLine(LogSanitizer.redactUrls(lastCrash))
            }
            val uiActions = AiTrace.formatRecentUiActions()
            if (uiActions.isNotEmpty()) {
                appendLine("Recent UI Actions (last 32):")
                uiActions.forEach { appendLine("  $it") }
            }
            val events = AiTrace.formatCausalEvents(160)
            if (events.isNotEmpty()) {
                val wall = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
                val tMs = runCatching { SystemClock.elapsedRealtime() }.getOrDefault(0L)
                appendLine("#EVT_EPOCH wall=$wall t_ms=$tMs")
                events.forEach { appendLine(it) }
            }
            if (ringErrors.isNotEmpty()) {
                appendLine("Recent Errors (${ringErrors.size}):")
                ringErrors.takeLast(30).forEach { appendLine("  ${LogSanitizer.redactUrls(it)}") }
            }
            if (state != null && state.debugLogs.isNotEmpty()) {
                appendLine("Logs:")
                state.debugLogs.take(100).forEach { appendLine("  ${LogSanitizer.redactUrls(it)}") }
            }
            if (logcat.isNotBlank()) {
                appendLine("=== App Logcat (self-PID, Links Redacted) ===")
                appendLine(logcat)
            }
        }
        val audit = DebugReportValidator.validate(body)
        val logcatE = logcat.lineSequence().count { Regex("""\sE/""").containsMatchIn(it) }
        val verdict = DebugReportAnalyzer.formatVerdictLine(
            hasCrash = !lastCrash.isNullOrBlank(),
            errorEntries = ringErrors,
            fdCount = health.fdCount,
            appRamMb = health.javaHeapMb + health.nativeHeapMb,
            logcatErrorCount = logcatE,
            auditErrorCount = audit.errorCount,
            isHistoricalCrash = isHistoricalCrash,
        )
        val auditLine = formatSelfAuditLine(audit)
        return buildString {
            appendLine(body.substringBefore('\n'))
            appendLine(verdict)
            appendLine(auditLine)
            append(body.substringAfter('\n'))
        }
    }
}
