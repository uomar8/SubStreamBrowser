package com.substream.browser.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugReportAnalyzerTest {

    @Test
    fun formatVerdictLine_groupsErrorTagsAndFlags() {
        val line = DebugReportAnalyzer.formatVerdictLine(
            hasCrash = false,
            errorEntries = listOf(
                "TORRENT_HTTP_ERR: key=a missing=true",
                "TORRENT_HTTP_ERR: key=b stream_timeout pos=10",
                "LLM_WARN: fallback",
            ),
            gpuSafeModeSummary = "1(v147)",
            clearNavEnabled = false,
            preferSwDecoder = true,
            fdCount = 390,
            appRamMb = 129,
        )
        assertTrue(line.contains("Verdict: crash=NO"))
        assertTrue(line.contains("errs=3"))
        assertTrue(line.contains("TORRENT_HTTP_ERR=2"))
        assertTrue(line.contains("LLM_WARN=1"))
        assertTrue(line.contains("FDs=390"))
        assertTrue(line.contains("AppRAM=129MB"))
        assertTrue(line.contains("gpuSafeMode=1(v147)"))
        assertTrue(line.contains("clearNav=false"))
        assertTrue(line.contains("swDec=true"))
    }

    @Test
    fun parseMetrics_and_diffReports_detectRegressionsAndFixes() {
        val oldReport = """
            === SubStream Browser Debug Report (Links Redacted) ===
            Device: CPH2913 · API 37 · ABI=arm64-v8a · FDs=380 · Threads=55
            Perf: CPU=12% · AppRAM=120MB · FreeRAM=4000MB
            Runtime Health: Java 120→120 MB · Native 300→300 MB
            AI Status: LLM=[CPU · ON HOLD · SLOW · CPU · g · ok=1/1 · last=10000ms avg=10000ms · think=false] · Whisper=[CPU 4T · ON HOLD · FAST · w · win=1 · last=5000ms/10000ms]
            Recent Errors (2):
              TORRENT_HTTP_ERR: key=a stream_timeout pos=10
              TORRENT_HTTP_ERR: key=b missing=true
            Logs:
              INFO: done
        """.trimIndent()

        val newReport = """
            === SubStream Browser Debug Report (Links Redacted) ===
            Device: CPH2913 · API 37 · ABI=arm64-v8a · FDs=410 · Threads=55
            Perf: CPU=12% · AppRAM=125MB · FreeRAM=4000MB
            Runtime Health: Java 125→125 MB · Native 310→310 MB
            AI Status: LLM=[GPU · ON HOLD · FAST · GPU · g · ok=1/1 · last=4000ms avg=4000ms · think=false] · Whisper=[CPU 4T · ON HOLD · FAST · w · win=1 · last=5000ms/10000ms]
            Recent Errors (0):
            Logs:
              INFO: done
        """.trimIndent()

        val m = DebugReportAnalyzer.parseMetrics(oldReport)
        assertEquals(120, m.appRamMb)
        assertEquals(300, m.nativeRamMb)
        assertEquals(380, m.fdCount)
        assertEquals(55, m.threadCount)
        assertEquals(10000L, m.llmAvgMs)
        assertEquals(0.5f, m.whisperRtf ?: 0f, 0.01f)
        assertEquals(2, m.errorTagCounts["TORRENT_HTTP_ERR"])

        val diff = DebugReportAnalyzer.diffReports(oldReport, newReport)
        assertTrue(diff.any { it.contains("FDs: 380 -> 410 (+30) [REGRESSION]") })
        assertTrue(diff.any { it.contains("LLM avg: 10000ms -> 4000ms (-6000ms)") })
        assertTrue(diff.any { it.contains("ERR TORRENT_HTTP_ERR: 2 -> 0 (-2) [DOWN]") })
    }
}
