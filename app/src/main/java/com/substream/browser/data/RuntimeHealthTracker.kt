package com.substream.browser.data

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import java.io.File

/**
 * Pure-Kotlin snapshot & baseline/delta/peak tracker for phone-only runtime leak and thermal audits.
 * Zero background polling overhead; reads OS counters only when explicitly sampled.
 */
data class HealthSnapshot(
    val timestampMs: Long = 0L,
    val javaHeapMb: Int = 0,
    val nativeHeapMb: Int = 0,
    val fdCount: Int = 0,
    val threadCount: Int = 0,
    val thermalStatus: String = "—",
    val lowMemory: Boolean = false,
)

data class HealthDelta(
    val baseline: HealthSnapshot,
    val current: HealthSnapshot,
    val peakNativeMb: Int,
    val peakFdCount: Int,
    val peakThreads: Int,
) {
    val deltaJavaMb: Int get() = current.javaHeapMb - baseline.javaHeapMb
    val deltaNativeMb: Int get() = current.nativeHeapMb - baseline.nativeHeapMb
    val deltaFdCount: Int get() = current.fdCount - baseline.fdCount
    val deltaThreads: Int get() = current.threadCount - baseline.threadCount

    fun hasLeakWarning(): Boolean = deltaNativeMb >= 120 || deltaFdCount >= 40 || deltaThreads >= 20

    fun formatCompact(): String = buildString {
        appendLine("Java:   ${baseline.javaHeapMb} → ${current.javaHeapMb} MB (${fmtSigned(deltaJavaMb)})")
        appendLine("Native: ${baseline.nativeHeapMb} → ${current.nativeHeapMb} MB (${fmtSigned(deltaNativeMb)}) · peak ${peakNativeMb} MB")
        appendLine("FDs:    ${baseline.fdCount} → ${current.fdCount} (${fmtSigned(deltaFdCount)}) · peak ${peakFdCount}")
        appendLine("Thread: ${baseline.threadCount} → ${current.threadCount} (${fmtSigned(deltaThreads)}) · peak ${peakThreads}")
        append("Therm:  ${current.thermalStatus} · lowMem=${current.lowMemory}")
    }

    private fun fmtSigned(v: Int): String = if (v >= 0) "+$v" else "$v"
}

object RuntimeHealthTracker {
    @Volatile private var baseline: HealthSnapshot? = null
    @Volatile private var latest: HealthSnapshot? = null
    @Volatile private var peakNativeMb: Int = 0
    @Volatile private var peakFdCount: Int = 0
    @Volatile private var peakThreads: Int = 0

    fun capture(context: Context): HealthSnapshot {
        val rt = Runtime.getRuntime()
        val javaMb = ((rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)).toInt().coerceAtLeast(0)
        val nativeMb = (Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)).toInt().coerceAtLeast(0)
        val fds = runCatching { File("/proc/self/fd").listFiles()?.size ?: -1 }.getOrDefault(-1)
        val threads = Thread.activeCount()
        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            thermalLabel(pm?.currentThermalStatus ?: -1)
        } else {
            "n/a"
        }
        val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        val lowMem = am?.let { it.getMemoryInfo(mi); mi.lowMemory } ?: false

        val snap = HealthSnapshot(
            timestampMs = System.currentTimeMillis(),
            javaHeapMb = javaMb,
            nativeHeapMb = nativeMb,
            fdCount = fds,
            threadCount = threads,
            thermalStatus = thermal,
            lowMemory = lowMem,
        )
        synchronized(this) {
            if (baseline == null) baseline = snap
            latest = snap
            if (snap.nativeHeapMb > peakNativeMb) peakNativeMb = snap.nativeHeapMb
            if (snap.fdCount > peakFdCount) peakFdCount = snap.fdCount
            if (snap.threadCount > peakThreads) peakThreads = snap.threadCount
        }
        return snap
    }

    fun markBaseline(context: Context): HealthDelta {
        val snap = capture(context)
        synchronized(this) {
            baseline = snap
            latest = snap
            peakNativeMb = snap.nativeHeapMb
            peakFdCount = snap.fdCount
            peakThreads = snap.threadCount
        }
        return HealthDelta(snap, snap, snap.nativeHeapMb, snap.fdCount, snap.threadCount)
    }

    fun currentDelta(context: Context? = null): HealthDelta? {
        if (context != null) capture(context)
        return synchronized(this) {
            val b = baseline ?: return null
            val c = latest ?: b
            HealthDelta(b, c, peakNativeMb, peakFdCount, peakThreads)
        }
    }

    fun formatReportOrNull(): String? {
        val d = currentDelta(null) ?: return null
        return d.formatCompact().replace("\n", " | ")
    }

    internal fun thermalLabel(status: Int): String = when (status) {
        PowerManager.THERMAL_STATUS_NONE -> "NONE"
        PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT"
        PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE"
        PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
        PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
        PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
        else -> "UNKNOWN"
    }
}
