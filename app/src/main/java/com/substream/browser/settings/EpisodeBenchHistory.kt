package com.substream.browser.settings

import android.content.Context
import com.substream.browser.player.MeasuredBinResult
import com.substream.browser.player.NetworkProbeResult
import com.substream.browser.player.PipelineBenchmarkMath
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persists the last 3 full Episode Stream Test reports to `filesDir/episode_bench_history.txt`
 * so `substream_debug_report.txt` always includes full metrics, bins, SRC/TR, and auto-tune
 * results even after an app restart (no screenshots required).
 */
internal object EpisodeBenchHistory {
    private const val FILE_NAME = "episode_bench_history.txt"
    private const val MAX_RUNS = 3
    private const val SEPARATOR = "--- RUN ---"

    fun read(context: Context): String = runCatching {
        val file = File(context.filesDir, FILE_NAME)
        if (file.isFile) file.readText().trim() else ""
    }.getOrDefault("")

    fun append(context: Context, r: EpisodeBenchReport) {
        val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val netLine = when (val np = r.netProbe) {
            is NetworkProbeResult.Available ->
                "Net: p10=${"%.1f".format(Locale.US, np.lowBoundMbps)} med=${"%.1f".format(Locale.US, np.medianMbps)} Mbps (n=${np.sampleCount} · vs ${r.scenarioLabel})"
            is NetworkProbeResult.Unavailable ->
                "Net: UNAVAILABLE (${np.reason})"
        }
        val entry = buildString {
            appendLine("[$ts] mode=${r.mode.name} · ${PipelineBenchmarkMath.formatSpreadLine(r.verification)}")
            appendLine(netLine)
            appendLine("Audio AI: RTF ${"%.2f".format(Locale.US, r.aiRtf)}x (${r.aiNote})")
            appendLine(
                if (r.mode == com.substream.browser.ai.SubtitleAudioMode.DIRECT_AUDIO_PRO) "Translate: merged (single-pass)"
                else "Translate: ${"%.0f".format(Locale.US, r.mtBytesPerSec)} B/s · T0=${"%.2f".format(Locale.US, r.mtOverheadSec)}s (${r.mtNote})",
            )
            appendLine(
                "DSP Gate: musicSkip=${r.verification.musicSkippedPct}% · voiceRecall=${r.verification.voiceRecallPct}% · " +
                    "margin=${"%.2f".format(Locale.US, r.safetyMarginSec)}s · therm=${r.thermalStatus} (${r.thermalTier})",
            )
            appendLine(
                if (r.aiFailed) "Auto-Tuned: skipped (aiFailed=true)"
                else "Auto-Tuned: vidBuf=${r.tunedVidBufSec}s · preBuf=${r.tunedPreBufSec}s · maxLead=${r.tunedMaxLeadSec}s",
            )
            if (r.srcSample.isNotBlank() || r.trSample.isNotBlank()) {
                appendLine("SRC: ${r.srcSample.replace('\n', ' ')}")
                appendLine("TR: ${r.trSample.replace('\n', ' ')}")
            }
            r.bins.forEach { b: MeasuredBinResult ->
                val st = if (b.dspSkipped) "SKIP" else "RUN "
                appendLine("  [${b.index.toString().padStart(2, '0')}] ${b.label.padEnd(11)} $st vid=${"%.2f".format(Locale.US, b.videoCostSec)}s asr=${"%.2f".format(Locale.US, b.asrCostSec)}s mt=${"%.2f".format(Locale.US, b.mtCostSec)}s")
            }
        }.trim()
        runCatching {
            val file = File(context.filesDir, FILE_NAME)
            val existing = if (file.isFile) {
                file.readText().split(SEPARATOR).map { it.trim() }.filter { it.isNotBlank() }
            } else emptyList()
            val kept = (existing + entry).takeLast(MAX_RUNS)
            file.writeText(kept.joinToString("\n$SEPARATOR\n"))
        }
    }
}
