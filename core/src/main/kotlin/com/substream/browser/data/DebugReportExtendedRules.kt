package com.substream.browser.data

/**
 * Extended self-answering invariant checks for [DebugReportValidator].
 * Kept in a separate file so DebugReportValidator stays under the 600-line guard.
 */
object DebugReportExtendedRules {
    fun check(
        lines: List<String>,
        evtRows: List<List<String>>,
        out: MutableList<DebugReportValidator.Finding>,
    ) {
        checkUiClickAndResurrection(lines, evtRows, out)
        checkAudioSyncWindows(evtRows, out)
        checkLifecycleAndThermalInvariants(lines, evtRows, out)
    }

    private fun checkUiClickAndResurrection(
        lines: List<String>,
        evtRows: List<List<String>>,
        out: MutableList<DebugReportValidator.Finding>,
    ) {
        val seenNoOp = mutableSetOf<String>()
        val seenFail = mutableSetOf<String>()
        for (row in evtRows) {
            val sub = row[2]
            val op = row[3]
            val kv = row[5]
            if (sub == "UI" && op == "CLICK") {
                if ("out=NO_OP" in kv && seenNoOp.add(kv)) {
                    out += DebugReportValidator.Finding(
                        "UI_CLICK_NOOP",
                        DebugReportValidator.Severity.ERROR,
                        "UI control click produced no state change.",
                        kv,
                    )
                } else if ("out=FAIL_STILL_OPEN" in kv && seenFail.add(kv)) {
                    out += DebugReportValidator.Finding(
                        "UI_CLOSE_FAILED",
                        DebugReportValidator.Severity.ERROR,
                        "Close/stop click left playback, selected video, ASR, or mini-player active.",
                        kv,
                    )
                }
            } else if (sub == "UI" && op == "RESURRECT") {
                out += DebugReportValidator.Finding(
                    "UI_CLOSE_RESURRECTED",
                    DebugReportValidator.Severity.ERROR,
                    "Playback or loader resumed automatically within 1.5s of user close click.",
                    row.joinToString("|"),
                )
            }
        }
        val uiIdx = lines.indexOfFirst { it.startsWith("Recent UI Actions") }
        if (uiIdx >= 0) {
            for (line in lines.drop(uiIdx + 1)) {
                if (!line.startsWith("  ")) break
                val kv = line.trim()
                if ("out=NO_OP" in kv && seenNoOp.isEmpty() && seenNoOp.add(kv)) {
                    out += DebugReportValidator.Finding(
                        "UI_CLICK_NOOP",
                        DebugReportValidator.Severity.ERROR,
                        "UI control click produced no state change.",
                        kv,
                    )
                } else if ("out=FAIL_STILL_OPEN" in kv && seenFail.isEmpty() && seenFail.add(kv)) {
                    out += DebugReportValidator.Finding(
                        "UI_CLOSE_FAILED",
                        DebugReportValidator.Severity.ERROR,
                        "Close/stop click left playback, selected video, ASR, or mini-player active.",
                        kv,
                    )
                }
            }
        }
    }

    private fun checkAudioSyncWindows(
        evtRows: List<List<String>>,
        out: MutableList<DebugReportValidator.Finding>,
    ) {
        val driftRe = Regex("""ptsDrift=([+-]?\d+)ms""")
        val winStartRe = Regex("""win=(\d+)\.\.(\d+)""")
        val speechRe = Regex("""speech=(\d+)\.\.(\d+)""")
        val firstCueRe = Regex("""firstCue=(\d+)""")
        for (row in evtRows) {
            if (row[2] != "AUDIO" || row[3] != "SYNC_WINDOW") continue
            val kv = row[5]
            val drift = driftRe.find(kv)?.groupValues?.get(1)?.toLongOrNull()
            if (drift != null && kotlin.math.abs(drift) > 250L) {
                out += DebugReportValidator.Finding(
                    "AUDIO_SYNC_PTS_DRIFT",
                    DebugReportValidator.Severity.ERROR,
                    "Audio window PTS drift (${drift}ms) exceeds +/-250ms threshold.",
                    kv,
                )
            }
            val winStart = winStartRe.find(kv)?.groupValues?.get(1)?.toLongOrNull()
            val speechStart = speechRe.find(kv)?.groupValues?.get(1)?.toLongOrNull()
            val firstCue = firstCueRe.find(kv)?.groupValues?.get(1)?.toLongOrNull()
            if (winStart != null && speechStart != null && firstCue != null &&
                (speechStart - winStart) > 1_500L && (firstCue - winStart) < 300L
            ) {
                out += DebugReportValidator.Finding(
                    "AUDIO_SYNC_UNTRIMMED_SILENCE",
                    DebugReportValidator.Severity.WARN,
                    "Leading silence was not trimmed before placing first audio subtitle cue.",
                    kv,
                )
            }
        }
    }

    private fun checkLifecycleAndThermalInvariants(
        lines: List<String>,
        evtRows: List<List<String>>,
        out: MutableList<DebugReportValidator.Finding>,
    ) {
        // MISSING_PLAYER_READY_MILESTONE
        val hasPlayerReadyEvt = evtRows.any { it[3] == "PLAYER_READY" }
        val hasReadyMilestone = lines.any { it.contains("at=after_player_ready") }
        if (hasPlayerReadyEvt && !hasReadyMilestone) {
            out += DebugReportValidator.Finding(
                "MISSING_PLAYER_READY_MILESTONE",
                DebugReportValidator.Severity.ERROR,
                "PLAYER_READY fired without corresponding after_player_ready FD milestone.",
                "expected at=after_player_ready",
            )
        }
        // LLM_KEY_MISMATCH_RELOAD
        evtRows.firstOrNull { it[3] == "KEY_MISMATCH" || it[5].contains("KEY_MISMATCH") }?.let {
            out += DebugReportValidator.Finding(
                "LLM_KEY_MISMATCH_RELOAD",
                DebugReportValidator.Severity.ERROR,
                "LlmEngineHolder reloaded due to engine key mismatch.",
                it.joinToString("|"),
            )
        }
        // GPU_GUARD_BYPASS
        val hasGpuGuardBypass = evtRows.any { it[5].contains("GPU_GUARD_BYPASS") }
        if (hasGpuGuardBypass) {
            out += DebugReportValidator.Finding(
                "GPU_GUARD_BYPASS",
                DebugReportValidator.Severity.ERROR,
                "GPU init ran while CPU-safe mode guard was active.",
                "GPU_GUARD_BYPASS",
            )
        }
        // HISTORICAL_CRASH_MISLABELED
        val verdictLine = lines.firstOrNull { it.startsWith("Verdict:") }.orEmpty()
        val lastCrashIdx = lines.indexOfFirst { it.startsWith("=== Last Crash ===") }
        if (lastCrashIdx >= 0 && verdictLine.contains("crash=YES") && !verdictLine.contains("HIST(")) {
            val crashBlock = lines.subList(lastCrashIdx, minOf(lines.size, lastCrashIdx + 8)).joinToString(" ")
            val isLegacyNoBuild = !crashBlock.contains("Build:") && crashBlock.contains("PSS: 0 MB")
            if (isLegacyNoBuild) {
                out += DebugReportValidator.Finding(
                    "HISTORICAL_CRASH_MISLABELED",
                    DebugReportValidator.Severity.ERROR,
                    "Pre-upgrade/legacy crash file (missing Build:/PSS=0MB) was labeled crash=YES instead of HIST(prev_build).",
                    verdictLine,
                )
            }
        }
        // DSP_GATE_BYPASSED_LIVE
        val covLine = lines.firstOrNull { it.startsWith("AudioAI Coverage:") }.orEmpty()
        val hasAudioMode = evtRows.any { it[2] == "AUDIO" && it[3] == "AUDIO_MODE" }
        if (hasAudioMode && covLine.isNotEmpty() && covLine.contains("dspSkips=0/") && !covLine.contains("dspSkips=0/0")) {
            out += DebugReportValidator.Finding(
                "DSP_GATE_BYPASSED_LIVE",
                DebugReportValidator.Severity.WARN,
                "Direct Audio Pro processed windows with 0 Tier1 DSP skips (verify gate wiring).",
                covLine,
            )
        }
        // THERMAL_SLEEP_STUCK
        val lastSleepIdx = evtRows.indexOfLast { it[3] == "THERMAL_SLEEP" }
        val lastWakeIdx = evtRows.indexOfLast { it[3] == "THERMAL_WAKE" }
        if (lastSleepIdx >= 0 && lastSleepIdx > lastWakeIdx) {
            val sleepKv = evtRows[lastSleepIdx][5]
            val leadSec = Regex("""lead=(\d+(?:\.\d+)?)s?""").find(sleepKv)?.groupValues?.get(1)?.toDoubleOrNull()
            if (leadSec != null && leadSec < 15.0) {
                out += DebugReportValidator.Finding(
                    "THERMAL_SLEEP_STUCK",
                    DebugReportValidator.Severity.WARN,
                    "Thermal sleep entered with no subsequent wake while leadSec < 15s.",
                    sleepKv,
                )
            }
        }
    }
}
