package com.substream.browser.model

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class AiRunState(val label: String) {
    IDLE("IDLE"),
    LOADING("LOADING"),
    ACTIVE("ACTIVE"),
    ON_HOLD("ON HOLD"),
    ERROR("ERR"),
}

/** Live on-device AI telemetry snapshot observed by the on-video Debug HUD, Settings Test, and debug report. */
data class AiDebugSnapshot(
    val llmModel: String = "—",
    val llmBackend: String = "Idle",
    val llmDeviceKind: String = "—",
    val llmState: AiRunState = AiRunState.IDLE,
    val llmLastMs: Long = 0L,
    val llmAvgMs: Long = 0L,
    val llmTotalMs: Long = 0L,
    val llmOkWindows: Int = 0,
    val llmFallbackWindows: Int = 0,
    val llmThinkOn: Boolean = false,
    val llmLastError: String = "",
    val whisperModel: String = "—",
    val whisperState: AiRunState = AiRunState.IDLE,
    val whisperThreads: Int = 0,
    val whisperLastMs: Long = 0L,
    val whisperLastDurMs: Long = 0L,
    val whisperWindows: Int = 0,
    val whisperLastError: String = "",
) {
    val llmSpeedLabel: String
        get() = when {
            llmState == AiRunState.ERROR -> "ERR"
            llmAvgMs in 1L..6_000L -> "FAST"
            llmAvgMs in 6_001L..12_000L -> "MED"
            llmAvgMs > 12_000L -> "SLOW"
            llmState == AiRunState.ON_HOLD && llmDeviceKind == "GPU" -> "READY (FAST)"
            llmState == AiRunState.ON_HOLD -> "READY"
            else -> "—"
        }

    val whisperRtf: Float
        get() = if (whisperLastDurMs > 0L && whisperLastMs > 0L) whisperLastMs.toFloat() / whisperLastDurMs.toFloat() else 0f

    val whisperSpeedLabel: String
        get() = when {
            whisperState == AiRunState.ERROR -> "ERR"
            whisperRtf in 0.001f..0.55f -> "FAST"
            whisperRtf in 0.551f..0.95f -> "OK"
            whisperRtf > 0.95f -> "SLOW"
            whisperState == AiRunState.ON_HOLD -> "READY"
            else -> "—"
        }
}

/**
 * AI-NOTE: tiny leaf-package logging + live telemetry bridge so on-device AI engines (subtitle/, ai/)
 * can write to the in-app debug report and on-video HUD without importing data/.
 * Messages are URL-redacted by the sink (LogSanitizer). Never log subtitle text or file paths.
 */
object AiTrace {
    /** When false, telemetry/log hooks return immediately with zero allocation or flow overhead. */
    @Volatile var debugEnabled: Boolean = false
    @Volatile var sink: ((String) -> Unit)? = null
    @Volatile var lastLlmInit: String = "idle"
        private set
    @Volatile var lastLlmEvent: String = "none"
        private set
    @Volatile var lastWhisperEvent: String = "idle"
        private set
    @Volatile var lastLlmLabReport: String = ""
    @Volatile var lastWhisperLabReport: String = ""
    @Volatile var lastOcrEvent: String = "idle"
    @Volatile var lastOcrLabReport: String = ""
    @Volatile var lastMediaEnhanceStatus: String = "idle"
    @Volatile var lastPlayerError: String = ""
    @Volatile var lastBufferPolicy: String = "—"
    @Volatile var lastTorrentStatus: String = "idle"
    @Volatile var holderState: String = "IDLE"
    @Volatile var holderOwner: String = "none"
    val holderInits = java.util.concurrent.atomic.AtomicInteger(0)
    val holderReuses = java.util.concurrent.atomic.AtomicInteger(0)
    val holderKeyMismatches = java.util.concurrent.atomic.AtomicInteger(0)
    val holderEvicts = java.util.concurrent.atomic.AtomicInteger(0)
    val audioSyncWindows = java.util.concurrent.atomic.AtomicInteger(0)
    val audioSyncDriftSumMs = java.util.concurrent.atomic.AtomicLong(0L)
    val audioSyncMaxDriftMs = java.util.concurrent.atomic.AtomicLong(0L)
    val audioSyncLeadTrimSumMs = java.util.concurrent.atomic.AtomicLong(0L)
    val audioAiSpans = java.util.concurrent.atomic.AtomicInteger(0)
    val audioAiDspSkips = java.util.concurrent.atomic.AtomicInteger(0)
    val audioAiModelSkips = java.util.concurrent.atomic.AtomicInteger(0)
    val audioAiThermalSleeps = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile var whisperModelLoaded: Boolean = false
    @Volatile var coordinatorStatusProvider: (() -> String)? = null
    val lastCoordinatorStatus: String
        get() = coordinatorStatusProvider?.invoke() ?: "idle"

    fun recordAudioSyncWindow(driftMs: Long, leadTrimMs: Long) {
        audioSyncWindows.incrementAndGet()
        val absDrift = kotlin.math.abs(driftMs)
        audioSyncDriftSumMs.addAndGet(absDrift)
        audioSyncMaxDriftMs.updateAndGet { prev -> maxOf(prev, absDrift) }
        audioSyncLeadTrimSumMs.addAndGet(leadTrimMs.coerceAtLeast(0L))
    }

    fun formatHolderSummary(): String =
        "Holder: state=$holderState · owner=$holderOwner · inits=${holderInits.get()} · reuses=${holderReuses.get()} · keyMismatches=${holderKeyMismatches.get()} · evicts=${holderEvicts.get()}"

    fun formatAudioSyncSummary(subOffsetMs: Long = 0L): String {
        val n = audioSyncWindows.get()
        if (n == 0) return "Audio Sync: windows=0 · avgDrift=— · maxDrift=— · avgLeadTrim=— · subOffsetMs=$subOffsetMs"
        val avgDrift = audioSyncDriftSumMs.get() / n
        val avgTrim = audioSyncLeadTrimSumMs.get() / n
        return "Audio Sync: windows=$n · avgDrift=${avgDrift}ms · maxDrift=${audioSyncMaxDriftMs.get()}ms · avgLeadTrim=${avgTrim}ms · subOffsetMs=$subOffsetMs"
    }

    @Volatile var subtitleQaEnabled: Boolean = false
    private const val MAX_QA_CUES = 40
    private val qaOrigCues = ArrayDeque<Pair<Long, String>>() // startMs to formatted line
    private val qaAiCues = ArrayDeque<Pair<Long, String>>()
    @Volatile private var qaOrigTotal = 0

    fun clearSubtitleQa() {
        synchronized(qaOrigCues) { qaOrigCues.clear(); qaOrigTotal = 0 }
        synchronized(qaAiCues) { qaAiCues.clear() }
    }

    private fun fmtQaTs(ms: Long): String {
        val safe = ms.coerceAtLeast(0L)
        val totalSec = safe / 1000L
        val m = totalSec / 60L
        val s = totalSec % 60L
        val rem = safe % 1000L
        return String.format(java.util.Locale.US, "%02d:%02d.%03d", m, s, rem)
    }

    fun recordOriginalSubtitleQa(cues: List<com.substream.browser.model.SubtitleCue>) {
        if (!subtitleQaEnabled) return
        synchronized(qaOrigCues) {
            qaOrigCues.clear()
            qaOrigTotal = cues.size
            cues.take(MAX_QA_CUES).forEach { c ->
                val txt = c.text.replace('\n', ' ').trim().take(140)
                if (txt.isNotEmpty()) {
                    qaOrigCues.addLast(c.startMs to "[${fmtQaTs(c.startMs)}..${fmtQaTs(c.endMs)}] $txt")
                }
            }
        }
    }

    fun recordAiSubtitleQa(startMs: Long, endMs: Long, src: String, tr: String) {
        if (!subtitleQaEnabled) return
        val s = src.replace('\n', ' ').trim().take(120)
        val t = tr.replace('\n', ' ').replace("|", " ").trim().take(140)
        val body = when {
            s.isNotEmpty() && t.isNotEmpty() && s != t -> "SRC: $s | TR: $t"
            t.isNotEmpty() -> "TR: $t"
            s.isNotEmpty() -> "SRC: $s"
            else -> return
        }
        synchronized(qaAiCues) {
            if (qaAiCues.size >= MAX_QA_CUES) qaAiCues.removeFirst()
            qaAiCues.addLast(startMs to "[${fmtQaTs(startMs)}..${fmtQaTs(endMs)}] $body")
        }
    }

    fun formatSubtitleQaSection(): String? {
        if (!subtitleQaEnabled) return null
        val orig = synchronized(qaOrigCues) { qaOrigCues.toList() }
        val origTotal = qaOrigTotal
        val ai = synchronized(qaAiCues) { qaAiCues.toList() }
        if (orig.isEmpty() && ai.isEmpty()) return "=== Subtitle QA Comparison (Debug Opt-In) ===\n(No original or AI subtitle cues captured yet.)"
        val origFirst = orig.firstOrNull()?.first
        val aiFirst = ai.firstOrNull()?.first
        val delta = if (origFirst != null && aiFirst != null) {
            val d = aiFirst - origFirst
            "${if (d >= 0) "+" else ""}${d}ms (orig=${origFirst}ms vs ai=${aiFirst}ms)"
        } else "—"
        return buildString {
            appendLine("=== Subtitle QA Comparison (Debug Opt-In) ===")
            appendLine("Summary: origCues=$origTotal (shown=${orig.size}) · aiCues=${ai.size} · firstDelta=$delta")
            if (orig.isNotEmpty()) {
                appendLine("Original Subtitles ([MM:SS.mmm..MM:SS.mmm]):")
                orig.forEach { appendLine("  ${it.second}") }
            }
            if (ai.isNotEmpty()) {
                appendLine("AI Audio -> Text -> Translate ([MM:SS.mmm..MM:SS.mmm]):")
                ai.forEach { appendLine("  ${it.second}") }
            }
        }.trimEnd()
    }

    fun formatAudioAiCoverageSummary(): String {
        val spans = audioAiSpans.get()
        val skips = audioAiDspSkips.get()
        val modelSkips = audioAiModelSkips.get()
        val sleeps = audioAiThermalSleeps.get()
        return "AudioAI Coverage: spans=$spans · dspSkips=$skips/${spans + skips} · modelSkips=$modelSkips · thermalSleeps=$sleeps"
    }

    private val _snapshot = MutableStateFlow(AiDebugSnapshot())
    val snapshot: StateFlow<AiDebugSnapshot> = _snapshot.asStateFlow()

    private val _liveLlmState = MutableStateFlow(AiRunState.IDLE)
    val liveLlmState: StateFlow<AiRunState> = _liveLlmState.asStateFlow()

    fun detectDeviceKind(backendLabel: String): String = when {
        backendLabel.contains("NPU", ignoreCase = true) -> "NPU"
        backendLabel.contains("GPU", ignoreCase = true) -> "GPU"
        backendLabel.contains("CPU", ignoreCase = true) -> "CPU"
        else -> "—"
    }

    fun setLlmState(state: AiRunState) {
        _liveLlmState.value = state
        _snapshot.update { it.copy(llmState = state) }
    }

    fun recordLlmReady(modelName: String, backendLabel: String) {
        _liveLlmState.value = AiRunState.ON_HOLD
        _snapshot.update {
            it.copy(
                llmModel = modelName,
                llmBackend = backendLabel,
                llmDeviceKind = detectDeviceKind(backendLabel),
                llmState = AiRunState.ON_HOLD,
                llmLastError = "",
            )
        }
    }

    fun recordLlmWindow(ok: Boolean, elapsedMs: Long, thinkOn: Boolean, err: String = "") {
        _liveLlmState.value = if (ok) AiRunState.ON_HOLD else AiRunState.ERROR
        _snapshot.update {
            val newOk = it.llmOkWindows + if (ok) 1 else 0
            val newFb = it.llmFallbackWindows + if (ok) 0 else 1
            val totalWins = (newOk + newFb).coerceAtLeast(1)
            val newTotalMs = it.llmTotalMs + elapsedMs.coerceAtLeast(0L)
            it.copy(
                llmLastMs = elapsedMs,
                llmTotalMs = newTotalMs,
                llmAvgMs = newTotalMs / totalWins,
                llmThinkOn = thinkOn,
                llmOkWindows = newOk,
                llmFallbackWindows = newFb,
                llmState = if (ok) AiRunState.ON_HOLD else AiRunState.ERROR,
                llmLastError = if (ok) "" else err.take(100),
            )
        }
    }

    fun setWhisperState(state: AiRunState, threads: Int = 0) {
        _snapshot.update {
            it.copy(
                whisperState = state,
                whisperThreads = if (threads > 0) threads else it.whisperThreads,
            )
        }
    }

    fun recordWhisperModel(modelName: String, threads: Int = 0) {
        _snapshot.update {
            it.copy(
                whisperModel = modelName,
                whisperState = AiRunState.ON_HOLD,
                whisperThreads = if (threads > 0) threads else it.whisperThreads,
                whisperLastError = "",
            )
        }
    }

    fun recordWhisperWindow(processingMs: Long, durationMs: Long) {
        _snapshot.update {
            if (!debugEnabled) {
                it.copy(whisperState = AiRunState.ON_HOLD, whisperLastError = "")
            } else {
                it.copy(
                    whisperLastMs = processingMs,
                    whisperLastDurMs = durationMs,
                    whisperWindows = it.whisperWindows + 1,
                    whisperState = AiRunState.ON_HOLD,
                    whisperLastError = "",
                )
            }
        }
    }

    /** Clears per-video counters and errors on new video load while preserving warm engine/model status. */
    fun resetSession() {
        _snapshot.update {
            it.copy(
                llmLastMs = 0L,
                llmAvgMs = 0L,
                llmTotalMs = 0L,
                llmOkWindows = 0,
                llmFallbackWindows = 0,
                llmLastError = "",
                whisperLastMs = 0L,
                whisperLastDurMs = 0L,
                whisperWindows = 0,
                whisperLastError = "",
            )
        }
    }

    private const val MAX_UI_ACTIONS = 32
    private const val RESURRECT_WINDOW_MS = 1_500L
    private val uiActionRing = ArrayDeque<String>(MAX_UI_ACTIONS)
    @Volatile private var lastCloseClickMs: Long = 0L
    @Volatile private var lastCloseSrc: String = ""
    @Volatile private var lastAnyClickMs: Long = 0L

    data class UiControlSnapshot(
        val playbackState: Int = 1,
        val playWhenReady: Boolean = false,
        val mediaItemCount: Int = 0,
        val hasSelectedVideo: Boolean = false,
        val asrActive: Boolean = false,
        val miniPlayerVisible: Boolean = false,
    ) {
        fun compact(): String {
            val st = when (playbackState) {
                1 -> "IDLE"
                2 -> "BUF"
                3 -> "READY"
                4 -> "END"
                else -> "$playbackState"
            }
            return "$st/pwr=${if (playWhenReady) 1 else 0}/vid=${if (hasSelectedVideo) 1 else 0}/asr=${if (asrActive) 1 else 0}/mini=${if (miniPlayerVisible) 1 else 0}"
        }
    }

    fun traceUiClick(
        src: String,
        snapshot: () -> UiControlSnapshot,
        action: () -> Unit,
    ) {
        val nowMs = runCatching { android.os.SystemClock.elapsedRealtime() }.getOrDefault(0L)
        lastAnyClickMs = nowMs
        if (src.endsWith("_close") || src == "tools_stop") {
            lastCloseClickMs = nowMs
            lastCloseSrc = src
        }
        val before = snapshot()
        action()
        val after = snapshot()
        val out = when {
            src.endsWith("_play") -> {
                if (before.playWhenReady == after.playWhenReady && before.playbackState == after.playbackState) {
                    "NO_OP"
                } else {
                    "OK"
                }
            }
            src.endsWith("_close") || src == "tools_stop" -> {
                val stuck = buildList {
                    if (after.hasSelectedVideo) add("vid=1")
                    if (after.playWhenReady) add("pwr=1")
                    if (after.asrActive) add("asr=1")
                    if (after.miniPlayerVisible) add("mini=1")
                }
                if (stuck.isNotEmpty()) "FAIL_STILL_OPEN(${stuck.joinToString(",")})" else "OK"
            }
            else -> "OK"
        }
        val entry = "out=$out src=$src before=${before.compact()} after=${after.compact()}"
        synchronized(uiActionRing) {
            if (uiActionRing.size >= MAX_UI_ACTIONS) uiActionRing.removeFirst()
            uiActionRing.addLast(entry)
        }
        recordEvent("UI", "CLICK", durMs = 0L, kv = entry)
    }

    fun checkResurrection(caller: String, stateDesc: String = "") {
        val closeMs = lastCloseClickMs
        val closeSrc = lastCloseSrc
        if (closeMs <= 0L || closeSrc.isEmpty()) return
        val nowMs = runCatching { android.os.SystemClock.elapsedRealtime() }.getOrDefault(0L)
        val delta = nowMs - closeMs
        if (delta in 0L..RESURRECT_WINDOW_MS && lastAnyClickMs <= closeMs) {
            lastCloseClickMs = 0L
            recordEvent("UI", "RESURRECT", durMs = delta, kv = "after=$closeSrc by=$caller${if (stateDesc.isNotBlank()) " state=$stateDesc" else ""}")
        }
    }

    fun formatRecentUiActions(): List<String> = synchronized(uiActionRing) { uiActionRing.toList() }

    private const val MAX_RING_ERRORS = 200
    private val errorRing = ArrayDeque<String>(MAX_RING_ERRORS)
    private val causalRing = com.substream.browser.data.CausalTraceRing(160)
    @Volatile var activeSid: Int = 0
        private set
    @Volatile var activeGen: Int = 0
        private set

    fun nextSessionId(): Int {
        val next = activeSid + 1
        activeSid = next
        activeGen = 1
        recordEvent("APP", "SWITCH_SESSION", gen = 1, durMs = 0L, kv = "from=${next - 1},to=$next")
        return next
    }

    fun nextGeneration(): Int {
        val next = activeGen + 1
        activeGen = next
        return next
    }

    fun recordEvent(sub: String, op: String, gen: Int = activeGen, durMs: Long = 0L, kv: String = "") {
        val tMs = runCatching { android.os.SystemClock.elapsedRealtime() }.getOrDefault(0L)
        causalRing.record(tMs = tMs, sid = activeSid, gen = gen, sub = sub, op = op, durMs = durMs, kv = kv)
    }

    fun formatCausalEvents(limit: Int = 64): List<String> = causalRing.formatEvents(limit)

    fun getRecentErrors(): List<String> = synchronized(errorRing) { errorRing.toList() }

    private fun pushRingError(entry: String) {
        synchronized(errorRing) {
            if (errorRing.size >= MAX_RING_ERRORS) errorRing.removeFirst()
            errorRing.addLast(entry)
        }
    }

    fun log(tag: String, msg: String, durMs: Long = 0L) {
        val isErr = tag.contains("ERR", true) || tag.contains("FAIL", true)
        val isErrOrWarn = isErr || tag.contains("WARN", true)
        if (isErrOrWarn) {
            pushRingError("$tag: $msg")
            recordEvent(tag.substringBefore('_'), tag, durMs = durMs, kv = msg.take(100))
        }
        when {
            tag == "LLM_INIT" -> lastLlmInit = msg
            tag.startsWith("LLM_") -> {
                lastLlmEvent = "$tag: $msg"
                if (isErr) {
                    _liveLlmState.value = AiRunState.ERROR
                    _snapshot.update { it.copy(llmState = AiRunState.ERROR, llmLastError = msg.take(100)) }
                }
            }
            tag.startsWith("WHISPER_") -> {
                lastWhisperEvent = "$tag: $msg"
                if (isErr) {
                    _snapshot.update { it.copy(whisperState = AiRunState.ERROR, whisperLastError = msg.take(100)) }
                }
            }
        }
        val isLifecycle = tag == "AUDIO_MODE" || tag == "WHISPER_CACHE" || tag == "WHISPER_PREFETCH" ||
            tag == "LLM_INIT" || tag == "TRANS_START" || tag == "TRANS_CANCEL" || tag == "LLM_SOAK"
        if (!debugEnabled && !isLifecycle) return
        if (!isErrOrWarn && debugEnabled) recordEvent(tag.substringBefore('_'), tag, durMs = durMs, kv = msg.take(100))
        runCatching { sink?.invoke("$tag: $msg") }
    }
}
