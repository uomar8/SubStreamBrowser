package com.substream.browser.config

/**
 * Shared smart-logging markers separating PC/Linux-verified pure-Kotlin logic
 * from untested Android hardware/OS paths that still keep rich device logging active.
 */
object VerificationMarkers {
    const val TEST_COMPLETE_LINE: String =
        "[TEST_COMPLETE] PC/Linux verified: core(MediaModels, SessionGeneration, " +
            "HttpRangeParser, InputSecurityGuard, LogSanitizer, PlaybackHeaderPolicy, " +
            "TorrentStreamHelpers, GeckoTabLifecycle, PendingPromptToken, AdaptiveBufferController, " +
            "PipelineState, CastHlsRewriter, LlmBatchOutputParser, OcrRoiCropper, SpeechVadDetector, " +
            "SubtitleCharsetDecoder, SubtitleCleaner, WhisperCueDeduplicator, WhisperSubtitleCache, " +
            "DebugReportAnalyzer, GpuGuardPolicy, CausalTraceRing, LoopbackRangeProxy) · " +
            "cli(self-test, inspect, validate, sim, diff-report) · robolectric(Context, FileProvider, CrashRecorder)"

    const val DEVICE_DEBUG_BANNER: String =
        "[DEVICE_DEBUG] Active detailed device logs (phone-only untested paths): " +
            "MediaCodec/HW decode & AudioTrack · TextureView gestures & pinch-zoom · " +
            "GeckoView WebExtension live bridge · LiteRT-LM OpenCL GPU / Whisper native ASR · " +
            "ML Kit OCR frames · libtorrent4j P2P sockets · ContentProvider/Intent handoffs · PiP/FGS"
}
