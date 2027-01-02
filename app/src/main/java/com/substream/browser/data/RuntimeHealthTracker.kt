package com.substream.browser.data

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.system.Os
import java.io.File

/**
 * Snapshot & baseline/delta/peak tracker for phone-only runtime leak and thermal audits.
 * Uses ONE atomic `/proc/self/fd` + `/proc/self/status` + `ActivityManager` pass per sample
 * so Verdict, Device, FD Buckets, Perf, and Runtime Health never disagree.
 */
data class HealthSnapshot(
    val timestampMs: Long = 0L,
    val javaHeapMb: Int = 0,
    val nativeHeapMb: Int = 0,
    val graphicsMb: Int = 0,
    val totalPssMb: Int = 0,
    val freeRamMb: Int = 0,
    val fdCount: Int = 0,
    val fdLimitSoft: Int = -1,
    val fdSock: Int = 0,
    val fdDmabuf: Int = 0,
    val fdPipe: Int = 0,
    val fdFile: Int = 0,
    val fdGrallocMemfd: Int = 0,
    val fdGrallocExtra: Int = 0,
    val fdSyncFence: Int = 0,
    val fdAshmem: Int = 0,
    val fdOther: Int = 0,
    val topFdTargets: List<Pair<String, Int>> = emptyList(),
    val threadCount: Int = 0,
    val thermalStatus: String = "—",
    val lowMemory: Boolean = false,
) {
    val fdBucketsSummary: String
        get() = "sock=$fdSock dmabuf=$fdDmabuf gralloc_memfd=$fdGrallocMemfd gralloc_extra=$fdGrallocExtra " +
            "sync=$fdSyncFence ashmem=$fdAshmem pipe=$fdPipe file=$fdFile other=$fdOther"

    val topFdSummary: String
        get() = topFdTargets.joinToString(", ") { "${it.first}=${it.second}" }
}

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
    private val milestones = java.util.concurrent.CopyOnWriteArrayList<String>()

    fun capture(context: Context): HealthSnapshot {
        val rt = Runtime.getRuntime()
        val javaMb = ((rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)).toInt().coerceAtLeast(0)
        val nativeMb = (Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)).toInt().coerceAtLeast(0)
        val memInfo = runCatching { Debug.MemoryInfo().also { Debug.getMemoryInfo(it) } }.getOrNull()
        val totalPssMb = memInfo?.let { it.totalPss / 1024 } ?: (javaMb + nativeMb)
        val graphicsMb = memInfo?.getMemoryStat("summary.graphics")?.toIntOrNull()?.div(1024) ?: 0

        val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        val freeRamMb = am?.let { it.getMemoryInfo(mi); (mi.availMem / (1024L * 1024L)).toInt() } ?: 0
        val lowMem = if (am != null) mi.lowMemory else false

        val osThreads = readProcStatusInt("Threads:") ?: Thread.activeCount()
        val fdLimitSoft = readNofileSoftLimit()

        var sock = 0
        var dmabuf = 0
        var grallocMemfd = 0
        var grallocExtra = 0
        var syncFence = 0
        var ashmem = 0
        var pipe = 0
        var file = 0
        var other = 0
        val targetCounts = HashMap<String, Int>(64)
        val entries = runCatching { File("/proc/self/fd").listFiles() }.getOrNull().orEmpty()
        for (entry in entries) {
            val target = runCatching { Os.readlink(entry.absolutePath) }.getOrNull() ?: continue
            val bucketKey = when {
                target.startsWith("socket:") -> { sock++; "socket" }
                target.contains("dmabuf") -> { dmabuf++; "dmabuf" }
                target.contains("gralloc_shared_memory") -> { grallocMemfd++; "gralloc_memfd" }
                target.contains("gralloc_extra") -> { grallocExtra++; "gralloc_extra" }
                target.contains("sync_file") -> { syncFence++; "sync_file" }
                target.startsWith("/dev/ashmem") -> { ashmem++; "ashmem" }
                target.startsWith("pipe:") -> { pipe++; "pipe" }
                target.startsWith("/") -> { file++; collapsePath(target) }
                else -> { other++; target.substringBefore(":[") }
            }
            targetCounts[bucketKey] = (targetCounts[bucketKey] ?: 0) + 1
        }
        val fds = sock + dmabuf + grallocMemfd + grallocExtra + syncFence + ashmem + pipe + file + other
        val topTargets = targetCounts.entries
            .sortedByDescending { it.value }
            .take(8)
            .map { it.key to it.value }

        val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            thermalLabel(pm?.currentThermalStatus ?: -1)
        } else {
            "n/a"
        }

        val snap = HealthSnapshot(
            timestampMs = System.currentTimeMillis(),
            javaHeapMb = javaMb,
            nativeHeapMb = nativeMb,
            graphicsMb = graphicsMb,
            totalPssMb = totalPssMb,
            freeRamMb = freeRamMb,
            fdCount = fds,
            fdLimitSoft = fdLimitSoft,
            fdSock = sock,
            fdDmabuf = dmabuf,
            fdPipe = pipe,
            fdFile = file,
            fdGrallocMemfd = grallocMemfd,
            fdGrallocExtra = grallocExtra,
            fdSyncFence = syncFence,
            fdAshmem = ashmem,
            fdOther = other,
            topFdTargets = topTargets,
            threadCount = osThreads,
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

    /** Records an FD/memory milestone event (e.g., app_create, after_llm_init) into CausalTraceRing and milestones. */
    fun logMilestone(label: String, context: Context) {
        val snap = capture(context)
        if (milestones.size < 16) {
            milestones.add("$label(fd=${snap.fdCount},dma=${snap.fdDmabuf},nat=${snap.nativeHeapMb}MB)")
        }
        com.substream.browser.model.AiTrace.recordEvent(
            "SYS",
            "FD_MILESTONE",
            kv = "at=$label,fd=${snap.fdCount},dma=${snap.fdDmabuf},file=${snap.fdFile},nat=${snap.nativeHeapMb}MB",
        )
    }

    fun formatMilestonesOrNull(): String? =
        if (milestones.isEmpty()) null else milestones.joinToString(" → ")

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

    private fun collapsePath(path: String): String {
        val parts = path.split('/').filter { it.isNotEmpty() }
        return when {
            path.startsWith("/dev/") -> path
            parts.size >= 4 -> "/" + parts.take(4).joinToString("/") + "/..."
            else -> path
        }
    }

    private fun readProcStatusInt(prefix: String): Int? = runCatching {
        File("/proc/self/status").useLines { seq ->
            seq.firstOrNull { it.startsWith(prefix) }
                ?.substringAfter(prefix)?.trim()?.substringBefore(' ')?.substringBefore('\t')?.toIntOrNull()
        }
    }.getOrNull()

    private fun readNofileSoftLimit(): Int = runCatching {
        File("/proc/self/limits").useLines { seq ->
            seq.firstOrNull { it.startsWith("Max open files") }
                ?.removePrefix("Max open files")?.trim()
                ?.split(Regex("\\s+"))?.firstOrNull()?.toIntOrNull()
        }
    }.getOrNull() ?: -1

    fun formatThreadGroupsOrNull(): String? {
        val (groups, topOther) = captureThreadBreakdown()
        if (groups.isEmpty()) return null
        return if (topOther != null) "$groups\nThread Top (Other): [$topOther]" else groups
    }

    /** Zero-ADB thread breakdown reading `/proc/self/task/ * /comm` (call on IO thread). */
    fun captureThreadBreakdown(topOtherLimit: Int = 10): Pair<String, String?> = runCatching {
        val entries = File("/proc/self/task").listFiles() ?: return "" to null
        val buckets = linkedMapOf(
            "Gecko" to 0, "OpenCL/GPU" to 0, "ML/AI" to 0, "Media/Exo" to 0,
            "Coroutines" to 0, "Network" to 0, "UI/Render" to 0, "Binder" to 0, "Other" to 0,
        )
        val otherCounts = HashMap<String, Int>()
        var total = 0
        for (tidDir in entries) {
            val raw = runCatching { File(tidDir, "comm").readText().trim() }.getOrNull() ?: continue
            if (raw.isEmpty()) continue
            total++
            val lower = raw.lowercase()
            val bucket = when {
                lower.startsWith("binder") -> "Binder"
                lower.contains("gecko") || lower.contains("compositor") || lower.contains("dom worker") ||
                    lower.contains("ipdl") || lower.contains("wrworker") || lower.contains("wrrender") ||
                    lower.contains("swcomposite") || lower.contains("stylethread") || lower.contains("socket thread") ||
                    lower.contains("streamtrans") || lower.contains("dns resolver") || lower.contains("bgiothread") ||
                    lower.contains("taskcontroller") || lower.contains("cache2") || lower.contains("imageio") ||
                    lower.contains("imagebridge") || lower.contains("permission") -> "Gecko"
                lower.contains("opencl") || lower.contains("ocl") || lower.contains("mali") ||
                    lower.contains("mtk") || lower.contains("gpu") || lower.contains("vulkan") || lower.contains("vk") -> "OpenCL/GPU"
                lower.contains("litert") || lower.contains("tflite") || lower.contains("xnn") ||
                    lower.contains("whisper") || lower.contains("ggml") || lower.contains("mlkit") ||
                    lower.contains("barhopper") || lower.contains("ocr") -> "ML/AI"
                lower.contains("exo") || lower.contains("media") || lower.contains("codec") ||
                    lower.contains("audio") || lower.contains("ccodec") -> "Media/Exo"
                lower.contains("defaultdispatch") || lower.contains("kotlinx") || lower.contains("commonpool") ||
                    lower.contains("arch_disk") || lower.contains("pool-") -> "Coroutines"
                lower.contains("okhttp") || lower.contains("okio") || lower.contains("conscrypt") ||
                    lower.contains("cronet") || lower.contains("torrent") || lower.contains("libtorrent") -> "Network"
                lower == "main" || lower.contains("renderthread") || lower.contains("hwui") ||
                    lower.contains("choreographer") || lower.contains("framemetrics") -> "UI/Render"
                else -> "Other"
            }
            buckets[bucket] = (buckets[bucket] ?: 0) + 1
            if (bucket == "Other") {
                val norm = normalizeThreadName(raw)
                otherCounts[norm] = (otherCounts[norm] ?: 0) + 1
            }
        }
        val summary = buckets.entries.filter { it.value > 0 }.sortedByDescending { it.value }
            .joinToString(", ") { "${it.key}=${it.value}" }
        val topOther = otherCounts.entries.sortedByDescending { it.value }.take(topOtherLimit)
            .takeIf { it.isNotEmpty() }?.joinToString(", ") { "${it.key}=${it.value}" }
        "($total): $summary" to topOther
    }.getOrElse { "" to null }

    internal fun normalizeThreadName(raw: String): String = raw
        .replace(Regex(""":\d+_[0-9A-Fa-f]+$"""), "")
        .replace(Regex("""pool-\d+-thread-\d+"""), "pool-thread")
        .replace(Regex("""#\d+$"""), "")
        .replace(Regex("""[-_]\d+$"""), "")
        .trim()
        .ifEmpty { raw }

    /** Zero-ADB `dumpsys meminfo --local` equivalent (call on IO thread only). */
    fun captureMemoryBreakdown(): Pair<String, String> = runCatching {
        val mi = Debug.MemoryInfo()
        Debug.getMemoryInfo(mi)
        val stats = mi.memoryStats
        fun mb(key: String) = (stats[key]?.toLongOrNull() ?: 0L) / 1024L
        val pssLine = "Total=${mb("summary.total-pss")}MB · Java=${mb("summary.java-heap")}MB · " +
            "Native=${mb("summary.native-heap")}MB · Code=${mb("summary.code")}MB · " +
            "Gfx=${mb("summary.graphics")}MB · PrivOther=${mb("summary.private-other")}MB · " +
            "Sys=${mb("summary.system")}MB · Swap=${mb("summary.total-swap")}MB"
        val allocMb = Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)
        val freeArenaMb = Debug.getNativeHeapFreeSize() / (1024L * 1024L)
        val rssAnon = (readProcStatusInt("RssAnon:") ?: 0) / 1024
        val rssFile = (readProcStatusInt("RssFile:") ?: 0) / 1024
        val rssShmem = (readProcStatusInt("RssShmem:") ?: 0) / 1024
        val nativeLine = "alloc=${allocMb}MB · freeArena=${freeArenaMb}MB · " +
            "RssAnon=${rssAnon}MB · RssFile=${rssFile}MB · RssShmem=${rssShmem}MB"
        pssLine to nativeLine
    }.getOrElse { "unavailable" to "unavailable" }

    /** Top VMA PSS owners from `/proc/self/smaps` (time-budgeted, IO thread only, basenames only). */
    fun captureTopSmapsOwners(limit: Int = 8, timeBudgetMs: Long = 150L): String? = runCatching {
        val smaps = File("/proc/self/smaps")
        if (!smaps.canRead()) return null
        val deadline = System.nanoTime() + timeBudgetMs * 1_000_000L
        val pssByOwnerKb = HashMap<String, Long>()
        var currentOwner = "[anon]"
        var lineIdx = 0
        smaps.bufferedReader().use { reader ->
            while (true) {
                if ((lineIdx++ and 0xFF) == 0 && System.nanoTime() > deadline) break
                val line = reader.readLine() ?: break
                if (line.startsWith("Pss:")) {
                    val kb = line.substring(4).trim().substringBefore(' ').toLongOrNull() ?: 0L
                    if (kb > 0L) pssByOwnerKb[currentOwner] = (pssByOwnerKb[currentOwner] ?: 0L) + kb
                } else if (line.indexOf('-') in 4..20 && line.indexOf(' ') > 0) {
                    val parts = line.trim().split(Regex("\\s+"), limit = 6)
                    val rawName = if (parts.size >= 6) parts[5].trim() else "[anon]"
                    currentOwner = normalizeSmapsOwner(rawName)
                }
            }
        }
        pssByOwnerKb.entries.filter { it.value >= 2048L }.sortedByDescending { it.value }.take(limit)
            .takeIf { it.isNotEmpty() }?.joinToString(", ") { "${it.key}=${it.value / 1024L}MB" }
    }.getOrNull()

    internal fun normalizeSmapsOwner(raw: String): String = when {
        raw.isEmpty() -> "[anon]"
        raw.startsWith("[anon:dalvik-") && raw.contains("extracted in memory from") -> "anon:dalvik-dex"
        raw.startsWith("[anon:") -> raw.removePrefix("[").removeSuffix("]").substringBefore(' ')
        raw.startsWith("[") -> raw
        raw.startsWith("/dev/") || raw.startsWith("/dmabuf") -> raw.substringBefore(' ')
        raw.contains('/') -> raw.substringAfterLast('/').substringBefore(' ')
        else -> raw.substringBefore(' ')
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
