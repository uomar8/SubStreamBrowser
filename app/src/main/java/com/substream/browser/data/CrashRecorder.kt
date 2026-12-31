package com.substream.browser.data

import android.content.Context
import com.substream.browser.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Installs a process-wide uncaught exception handler that persists the last crash
 * stack trace (with URLs redacted) to disk so it is included in the next Debug Report export.
 */
object CrashRecorder {

    private const val FILE_NAME = "last_crash.txt"
    private const val NATIVE_FILE_NAME = "last_native_exit.txt"
    private const val PREFS_NAME = "substream_crash_guard"
    private const val KEY_STARTUP_CRASHED = "startup_crashed"
    private const val KEY_RECOVERY_ENABLED = "recovery_enabled"
    private const val KEY_LOGCAT_ENABLED = "logcat_in_debug_enabled"
    @Volatile private var installed = false
    @Volatile private var startupHealthy = false

    internal fun clipPreservingTail(text: String, maxChars: Int = 6000): String {
        if (text.length <= maxChars) return text
        val headLen = (maxChars / 3).coerceAtLeast(1500)
        val tailLen = (maxChars - headLen - 24).coerceAtLeast(1500)
        return text.take(headLen) + "\n...[truncated]...\n" + text.takeLast(tailLen)
    }

    fun install(context: Context) {
        startupHealthy = false
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                val raw = buildString {
                    appendLine("Version: ${BuildConfig.VERSION_NAME}")
                    appendLine("Time: $ts")
                    appendLine("Thread: ${thread.name}")
                    appendLine(throwable.stackTraceToString())
                }
                val sanitized = clipPreservingTail(LogSanitizer.redactUrls(raw))
                val crashFile = File(appContext.filesDir, FILE_NAME)
                val existing = runCatching { crashFile.readText() }.getOrNull().orEmpty()
                val combined = if (existing.isNotBlank() && isFromVersion(existing, BuildConfig.VERSION_NAME)) {
                    clipPreservingTail("$existing\n---\n$sanitized")
                } else {
                    sanitized
                }
                crashFile.writeText(combined)
                if (!startupHealthy && isRecoveryEnabled(appContext)) {
                    appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit().putBoolean(KEY_STARTUP_CRASHED, true).commit()
                }
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun markStartupHealthy() { startupHealthy = true }

    fun isRecoveryEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_RECOVERY_ENABLED, true)

    fun isLogcatInDebugEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_LOGCAT_ENABLED, true)

    fun setDiagnosticsEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_RECOVERY_ENABLED, enabled)
            .putBoolean(KEY_LOGCAT_ENABLED, enabled)
            .apply()
    }

    fun consumeStartupCrashIfPresent(context: Context): String? {
        if (!isRecoveryEnabled(context)) return null
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_STARTUP_CRASHED, false)) return null
        prefs.edit().putBoolean(KEY_STARTUP_CRASHED, false).commit()
        return readLastCrash(context) ?: "Startup crash detected on previous launch (${BuildConfig.VERSION_NAME})."
    }

    /** Reads recent logcat lines for this app's own PID only (no root, no PC, no extra permissions). */
    fun readSelfLogcat(maxLines: Int = 150): String = runCatching {
        val pid = android.os.Process.myPid()
        val proc = ProcessBuilder("logcat", "-d", "-v", "time", "-t", maxLines.toString(), "--pid=$pid")
            .redirectErrorStream(true)
            .start()
        val sb = StringBuilder()
        val readerThread = Thread {
            runCatching {
                proc.inputStream.bufferedReader().use { reader ->
                    val buf = CharArray(4096)
                    var n: Int
                    while (reader.read(buf).also { n = it } != -1 && sb.length < 32_000) {
                        sb.append(buf, 0, n)
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        val finished = proc.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
        if (!finished) runCatching { proc.destroyForcibly() }
        readerThread.join(300)
        LogSanitizer.redactUrls(sb.toString()).takeLast(12_000).trim()
    }.onFailure { e ->
        android.util.Log.w("CrashRecorder", "readSelfLogcat failed: ${e.message}")
    }.getOrDefault("")

    fun readLastCrash(context: Context): String? {
        val filesDir = context.applicationContext.filesDir
        val parts = listOf(File(filesDir, FILE_NAME), File(filesDir, NATIVE_FILE_NAME)).mapNotNull { file ->
            if (!file.exists()) return@mapNotNull null
            val text = runCatching { file.readText().takeIf { it.isNotBlank() } }.getOrNull() ?: return@mapNotNull null
            if (!isFromVersion(text, BuildConfig.VERSION_NAME)) {
                runCatching { file.delete() }
                null
            } else text
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString("\n---\n")
    }

    /** True only if the stored crash text carries a `Version: <name>` line equal to [version]. Pure, unit-tested. */
    internal fun isFromVersion(crashText: String, version: String): Boolean =
        crashText.lineSequence().firstOrNull { it.startsWith("Version: ") }?.removePrefix("Version: ")?.trim() == version

    fun recordHistoricalNativeOrLmkExit(context: Context) {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return
        val appCtx = context.applicationContext
        runCatching {
            val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager ?: return
            val reasons = am.getHistoricalProcessExitReasons(appCtx.packageName, 0, 5)
            val interesting = reasons.firstOrNull { info ->
                info.reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE ||
                    info.reason == android.app.ApplicationExitInfo.REASON_LOW_MEMORY ||
                    info.reason == android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE ||
                    info.reason == android.app.ApplicationExitInfo.REASON_ANR
            } ?: return
            val markerFile = File(appCtx.filesDir, "last_exit_ts.txt")
            val lastSeenTs = runCatching { markerFile.readText().trim().toLongOrNull() ?: 0L }.getOrDefault(0L)
            if (interesting.timestamp <= lastSeenTs) return
            markerFile.writeText(interesting.timestamp.toString())

            val reasonName = when (interesting.reason) {
                android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
                android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY_LMK"
                android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE"
                android.app.ApplicationExitInfo.REASON_ANR -> "ANR"
                else -> "EXIT_${interesting.reason}"
            }
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(interesting.timestamp))
            val traceSnippet = runCatching {
                interesting.traceInputStream?.bufferedReader()?.use { clipPreservingTail(it.readText(), maxChars = 2500) }
            }.getOrNull().orEmpty()
            val raw = buildString {
                appendLine("Version: ${BuildConfig.VERSION_NAME}")
                appendLine("Time: $ts ($reasonName)")
                appendLine("PSS: ${interesting.pss / 1024} MB · RSS: ${interesting.rss / 1024} MB")
                interesting.description?.let { appendLine("Desc: $it") }
                if (traceSnippet.isNotBlank()) appendLine(traceSnippet)
            }
            val nativeFile = File(appCtx.filesDir, NATIVE_FILE_NAME)
            val sanitized = clipPreservingTail(LogSanitizer.redactUrls(raw))
            val existing = runCatching { nativeFile.readText() }.getOrNull().orEmpty()
            val combined = if (existing.isNotBlank() && isFromVersion(existing, BuildConfig.VERSION_NAME)) {
                clipPreservingTail("$existing\n---\n$sanitized")
            } else {
                sanitized
            }
            nativeFile.writeText(combined)
        }.onFailure { e ->
            android.util.Log.w("CrashRecorder", "recordHistoricalNativeOrLmkExit failed: ${e.message}")
        }
    }

    fun clearLastCrash(context: Context) {
        val filesDir = context.applicationContext.filesDir
        runCatching { File(filesDir, FILE_NAME).delete() }
        runCatching { File(filesDir, NATIVE_FILE_NAME).delete() }
    }
}
