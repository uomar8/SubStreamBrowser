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
    @Volatile var lastPlayerError: String = ""
    @Volatile var lastBufferPolicy: String = "—"
    @Volatile var lastTorrentStatus: String = "idle"
    @Volatile var coordinatorStatusProvider: (() -> String)? = null
    val lastCoordinatorStatus: String
        get() = coordinatorStatusProvider?.invoke() ?: "idle"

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
            if (!debugEnabled) {
                it.copy(
                    llmState = if (ok) AiRunState.ON_HOLD else AiRunState.ERROR,
                    llmLastError = if (ok) "" else err.take(100),
                )
            } else {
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

    private const val MAX_RING_ERRORS = 200
    private val errorRing = ArrayDeque<String>(MAX_RING_ERRORS)

    fun getRecentErrors(): List<String> = synchronized(errorRing) { errorRing.toList() }

    private fun pushRingError(entry: String) {
        synchronized(errorRing) {
            if (errorRing.size >= MAX_RING_ERRORS) errorRing.removeFirst()
            errorRing.addLast(entry)
        }
    }

    fun log(tag: String, msg: String) {
        val isErr = tag.contains("ERR", true) || tag.contains("FAIL", true)
        val isErrOrWarn = isErr || tag.contains("WARN", true)
        if (isErrOrWarn) pushRingError("$tag: $msg")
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
        if (!debugEnabled) return
        runCatching { sink?.invoke("$tag: $msg") }
    }
}
