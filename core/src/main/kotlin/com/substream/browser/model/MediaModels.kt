package com.substream.browser.model

data class VideoStream(
    val id: String,
    val url: String,
    val streamType: String = "video",
    val source: String = "unknown",
    val evidence: String = "unknown",
    val label: String = "Video Stream",
    val isPlaying: Boolean = false,
    val currentTimeSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val width: Int = 0,
    val height: Int = 0,
    val headers: Map<String, String> = emptyMap(),
    val companionAudioUrl: String? = null,
    val syntheticPlaylistBody: String? = null,
    val mediaLifecycle: Int = 1,
    val score: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis(),
) {
    val isBlob: Boolean get() = url.startsWith("blob:")
}

data class SubtitleTrack(
    val id: String,
    val url: String,
    val format: String = "vtt",
    val source: String = "unknown",
    val lang: String = "und",
    val label: String = "Subtitle",
    val isSelected: Boolean = false,
    val isDefault: Boolean = false,
    val inlineContent: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val updatedAtMs: Long = System.currentTimeMillis(),
)

data class SubtitleCue(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val translatedText: String? = null,
)

enum class SubtitleDisplayMode(val label: String) {
    DUAL("Dual"),
    TRANSLATED_ONLY("Translated"),
    ORIGINAL_ONLY("Original"),
    OFF("Off"),
}

data class TargetLanguage(
    val code: String,
    val displayName: String,
    val isRtl: Boolean = false,
) {
    companion object {
        val supported = listOf(
            TargetLanguage("ar", "Arabic (العربية)", isRtl = true),
            TargetLanguage("en", "English"),
            TargetLanguage("es", "Spanish (Español)"),
            TargetLanguage("fr", "French (Français)"),
            TargetLanguage("de", "German (Deutsch)"),
            TargetLanguage("tr", "Turkish (Türkçe)"),
            TargetLanguage("ja", "Japanese (日本語)"),
            TargetLanguage("ko", "Korean (한국어)"),
            TargetLanguage("zh-CN", "Chinese (中文)"),
            TargetLanguage("ru", "Russian (Русский)"),
            TargetLanguage("pt", "Portuguese (Português)"),
            TargetLanguage("ur", "Urdu (اردو)", isRtl = true),
            TargetLanguage("fa", "Persian (فارسی)", isRtl = true),
        )
    }
}

data class MediaSessionState(
    val currentUrl: String = "https://vidstack.io/player/demo/?framework=react&view=player",
    val pageTitle: String = "",
    val mediaLifecycle: Int = 1,
    val rescanNonce: Int = 0,
    val videos: List<VideoStream> = emptyList(),
    val subtitles: List<SubtitleTrack> = emptyList(),
    val activeVideoId: String? = null,
    val selectedSubtitleId: String? = null,
    val subtitlesDisabledByUser: Boolean = false,
    val lastPlayingPositionMs: Long = 0L,
    val lastSubtitleDiagnostic: String = "No subtitle loaded yet.",
    val debugLogs: List<String> = emptyList(),
) {
    val bestVideo: VideoStream?
        get() = videos.firstOrNull { it.id == activeVideoId && !it.isBlob }
            ?: videos.firstOrNull { !it.isBlob }
            ?: videos.firstOrNull()

    val bestSubtitle: SubtitleTrack?
        get() = if (subtitlesDisabledByUser) null else (
            subtitles.firstOrNull { it.id == selectedSubtitleId }
                ?: subtitles.firstOrNull { it.isSelected }
                ?: subtitles.firstOrNull { it.isDefault }
                ?: subtitles.firstOrNull()
            )
}
