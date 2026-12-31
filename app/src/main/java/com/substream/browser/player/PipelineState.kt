package com.substream.browser.player

/**
 * AI-NOTE: Pure state & speed-math for the unified Video + Whisper + Translation pipeline.
 * Kept small and framework-free so JVM unit tests can verify every threshold directly.
 */
data class PipelineStatus(
    val active: Boolean = false,
    val videoAheadMs: Long = 0L,
    val whisperAheadMs: Long = 0L,
    val translatedAheadMs: Long = 0L,
    val whisperRtf: Float = 0f,
    val targetCushionMs: Long = 10_000L,
    val waitingForBuffer: Boolean = false,
    val cachedCueCount: Int = 0,
    val bottleneck: String = "Ready",
) {
    val suggestFasterWhisperModel: Boolean
        get() = whisperRtf > 0.95f
}

object PipelineMath {
    /**
     * Adapts initial pre-buffer cushion based on measured Whisper Real-Time Factor
     * (`transcribeMs / audioWindowMs`):
     * - Fast (< 0.7x, e.g. Whisper Tiny): 10s cushion
     * - Medium (0.7x..0.95x): 18s cushion
     * - Heavy (> 0.95x, e.g. Whisper Base on slower CPU): 25s cushion
     */
    fun recommendedCushionMs(whisperRtf: Float): Long = when {
        whisperRtf <= 0f -> 10_000L
        whisperRtf < 0.70f -> 10_000L
        whisperRtf <= 0.95f -> 18_000L
        else -> 25_000L
    }

    /** Returns which pipeline stage currently has the smallest buffer ahead of playback. */
    fun computeBottleneck(
        videoAheadMs: Long,
        whisperEnabled: Boolean,
        whisperAheadMs: Long,
        translationEnabled: Boolean,
        translatedAheadMs: Long,
    ): String {
        var minMs = videoAheadMs.coerceAtLeast(0L)
        var label = "Video"
        if (whisperEnabled && whisperAheadMs < minMs) {
            minMs = whisperAheadMs.coerceAtLeast(0L)
            label = "Whisper"
        }
        if (translationEnabled && translatedAheadMs < minMs) {
            minMs = translatedAheadMs.coerceAtLeast(0L)
            label = "Translate"
        }
        return if (minMs >= 10_000L) "Ready" else label
    }
}
