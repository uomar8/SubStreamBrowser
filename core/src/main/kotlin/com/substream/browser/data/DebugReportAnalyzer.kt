package com.substream.browser.data

/**
 * Pure-Kotlin forensic summary & diff engine for `substream_debug_report.txt`.
 * Produces a top-of-report Verdict line for instant triage and powers `:cli diff-report`.
 */
object DebugReportAnalyzer {

    data class ReportMetrics(
        val appRamMb: Int? = null,
        val nativeRamMb: Int? = null,
        val fdCount: Int? = null,
        val threadCount: Int? = null,
        val llmAvgMs: Long? = null,
        val whisperRtf: Float? = null,
        val hasCrash: Boolean = false,
        val errorTagCounts: Map<String, Int> = emptyMap(),
    )

    private val APP_RAM_RE = Regex("""AppRAM=(\d+)MB""")
    private val NATIVE_RE = Regex("""Native\s+\d+\s*[→>-]+\s*(\d+)\s*MB""")
    private val FDS_RE = Regex("""FDs=(\d+)""")
    private val THREADS_RE = Regex("""Threads=(\d+)""")
    private val LLM_AVG_RE = Regex("""LLM=\[.*?avg=(\d+)ms""")
    private val WHISPER_LAST_RE = Regex("""Whisper=\[.*?last=(\d+)ms/(\d+)ms""")
    private val ERROR_LINE_RE = Regex("""^\s*([A-Z][A-Z0-9_]{2,}):\s+""")

    fun countErrorTags(errorEntries: List<String>): Map<String, Int> {
        val counts = LinkedHashMap<String, Int>()
        for (entry in errorEntries) {
            val tag = entry.substringBefore(':').trim()
            if (tag.isNotEmpty() && (tag.contains("ERR", ignoreCase = true) || tag.contains("FAIL", ignoreCase = true) || tag.contains("WARN", ignoreCase = true))) {
                counts[tag] = (counts[tag] ?: 0) + 1
            }
        }
        return counts
    }

    fun formatVerdictLine(
        hasCrash: Boolean,
        errorEntries: List<String>,
        gpuSafeModeSummary: String? = null,
        clearNavEnabled: Boolean? = null,
        preferSwDecoder: Boolean? = null,
        fdCount: Int? = null,
        appRamMb: Int? = null,
        logcatErrorCount: Int? = null,
        auditErrorCount: Int? = null,
        isHistoricalCrash: Boolean = false,
    ): String {
        val tagCounts = countErrorTags(errorEntries)
        val totalErrors = tagCounts.values.sum()
        val topTags = tagCounts.entries
            .sortedByDescending { it.value }
            .take(4)
            .joinToString(",") { "${it.key}=${it.value}" }
        val flags = buildList {
            if (!gpuSafeModeSummary.isNullOrBlank()) add("gpuSafeMode=$gpuSafeModeSummary")
            if (clearNavEnabled == false) add("clearNav=false")
            if (preferSwDecoder == true) add("swDec=true")
        }
        val crashLabel = when {
            !hasCrash -> "NO"
            isHistoricalCrash -> "HIST(prev_build)"
            else -> "YES"
        }
        return buildString {
            append("Verdict: crash=").append(crashLabel)
            append(" · errs=").append(totalErrors)
            if (topTags.isNotEmpty()) append(" (").append(topTags).append(")")
            if (logcatErrorCount != null) append(" · logcatE=").append(logcatErrorCount)
            if (auditErrorCount != null) append(" · auditErrs=").append(auditErrorCount)
            if (fdCount != null && fdCount >= 0) append(" · FDs=").append(fdCount)
            if (appRamMb != null && appRamMb >= 0) append(" · AppRAM=").append(appRamMb).append("MB")
            if (flags.isNotEmpty()) append(" · flags=[").append(flags.joinToString(" ")).append("]")
        }
    }

    fun parseMetrics(reportText: String): ReportMetrics {
        var inErrorsSection = false
        val errCounts = LinkedHashMap<String, Int>()
        var hasCrash = false
        var nativeRam: Int? = null

        for (line in reportText.lineSequence()) {
            if (line.startsWith("=== Last Crash ===")) {
                inErrorsSection = false
                continue
            }
            if (line.startsWith("Verdict: crash=YES")) {
                hasCrash = true
            } else if (line.startsWith("Verdict: crash=HIST(")) {
                hasCrash = false
            }
            if (line.startsWith("Recent Errors")) {
                inErrorsSection = true
                continue
            }
            if (inErrorsSection && (line.startsWith("Logs:") || line.startsWith("==="))) {
                inErrorsSection = false
            }
            if (line.startsWith("Runtime Health:")) {
                NATIVE_RE.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { nativeRam = it }
            }
            if (inErrorsSection) {
                val m = ERROR_LINE_RE.find(line)
                if (m != null) {
                    val tag = m.groupValues[1]
                    errCounts[tag] = (errCounts[tag] ?: 0) + 1
                }
            }
        }

        val appRam = APP_RAM_RE.find(reportText)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val fds = FDS_RE.find(reportText)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val threads = THREADS_RE.find(reportText)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val llmAvg = LLM_AVG_RE.find(reportText)?.groupValues?.getOrNull(1)?.toLongOrNull()
        val whisperRtf = WHISPER_LAST_RE.find(reportText)?.let { m ->
            val proc = m.groupValues[1].toFloatOrNull() ?: return@let null
            val dur = m.groupValues[2].toFloatOrNull() ?: return@let null
            if (dur > 0f) proc / dur else null
        }

        return ReportMetrics(
            appRamMb = appRam,
            nativeRamMb = nativeRam,
            fdCount = fds,
            threadCount = threads,
            llmAvgMs = llmAvg,
            whisperRtf = whisperRtf,
            hasCrash = hasCrash,
            errorTagCounts = errCounts,
        )
    }

    fun diffReports(oldText: String, newText: String): List<String> {
        val oldM = parseMetrics(oldText)
        val newM = parseMetrics(newText)
        val lines = mutableListOf<String>()

        fun addIntDelta(label: String, oldV: Int?, newV: Int?, unit: String, warnIfUp: Int) {
            if (oldV == null && newV == null) return
            if (oldV != null && newV != null) {
                val delta = newV - oldV
                val sign = if (delta >= 0) "+" else ""
                val flag = if (delta >= warnIfUp) " [REGRESSION]" else ""
                lines += "$label: $oldV$unit -> $newV$unit ($sign$delta$unit)$flag"
            } else {
                lines += "$label: ${oldV?.toString() ?: "?"} -> ${newV?.toString() ?: "?"}"
            }
        }

        addIntDelta("AppRAM", oldM.appRamMb, newM.appRamMb, "MB", warnIfUp = 32)
        addIntDelta("NativeRAM", oldM.nativeRamMb, newM.nativeRamMb, "MB", warnIfUp = 48)
        addIntDelta("FDs", oldM.fdCount, newM.fdCount, "", warnIfUp = 20)
        addIntDelta("Threads", oldM.threadCount, newM.threadCount, "", warnIfUp = 10)

        if (oldM.llmAvgMs != null && newM.llmAvgMs != null) {
            val delta = newM.llmAvgMs - oldM.llmAvgMs
            val sign = if (delta >= 0) "+" else ""
            val flag = if (delta > 2000L) " [SLOWER]" else ""
            lines += "LLM avg: ${oldM.llmAvgMs}ms -> ${newM.llmAvgMs}ms (${sign}${delta}ms)$flag"
        }
        if (oldM.whisperRtf != null && newM.whisperRtf != null) {
            val delta = newM.whisperRtf - oldM.whisperRtf
            val sign = if (delta >= 0f) "+" else ""
            val flag = if (delta > 0.15f) " [SLOWER]" else ""
            lines += "Whisper RTF: ${"%.2f".format(oldM.whisperRtf)}x -> ${"%.2f".format(newM.whisperRtf)}x (${sign}${"%.2f".format(delta)}x)$flag"
        }

        if (oldM.hasCrash != newM.hasCrash) {
            lines += "Crash: ${if (oldM.hasCrash) "YES" else "NO"} -> ${if (newM.hasCrash) "YES [REGRESSION]" else "NO [FIXED]"}"
        }

        val allTags = (oldM.errorTagCounts.keys + newM.errorTagCounts.keys).sorted()
        for (tag in allTags) {
            val o = oldM.errorTagCounts[tag] ?: 0
            val n = newM.errorTagCounts[tag] ?: 0
            if (o != n) {
                val delta = n - o
                val sign = if (delta >= 0) "+" else ""
                val flag = if (n > o) " [NEW/UP]" else " [DOWN]"
                lines += "ERR $tag: $o -> $n ($sign$delta)$flag"
            }
        }
        if (lines.isEmpty()) lines += "No metric or error deltas detected."
        return lines
    }

    /** Returns 2 for stability/safety regression, 1 for perf/leak regression, 0 for clean. */
    fun evaluateExitCode(diffLines: List<String>): Int {
        if (diffLines.any { it.contains("Crash: NO -> YES") || it.contains("[NEW/UP]") }) return 2
        if (diffLines.any { it.contains("[REGRESSION]") || it.contains("[SLOWER]") }) return 1
        return 0
    }
}
