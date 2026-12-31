package com.substream.browser.player

import android.net.Uri
import com.substream.browser.model.VideoStream
import java.util.Locale

/**
 * Pure-Kotlin formatter and sorter for the Player Video selector button & dropdown.
 * Helps distinguish high-res / active streams from older or low-res detections.
 */
object VideoStreamFormatter {

    private val VARIANT_M3U8_RE = Regex("""(chunklist|index[_-]?\d+|video[_-]?\d*|\b(240|360|480|720|1080|1440|2160)p)\.m3u8""", RegexOption.IGNORE_CASE)

    fun filterForPicker(videos: List<VideoStream>, hideAudioLessM3u8: Boolean): List<VideoStream> {
        if (!hideAudioLessM3u8 || videos.size <= 1) return videos
        val hasMasterOrMuxed = videos.any { v ->
            v.streamType == "mp4" ||
                (v.streamType == "hls" && !VARIANT_M3U8_RE.containsMatchIn(v.url))
        }
        if (!hasMasterOrMuxed) return videos
        val filtered = videos.filterNot { v ->
            v.streamType == "hls" &&
                v.companionAudioUrl.isNullOrBlank() &&
                !v.isPlaying &&
                VARIANT_M3U8_RE.containsMatchIn(v.url)
        }
        return filtered.ifEmpty { videos }
    }

    fun sortForPicker(videos: List<VideoStream>): List<VideoStream> =
        videos.sortedWith(
            compareByDescending<VideoStream> { it.isPlaying }
                .thenByDescending { it.mediaLifecycle }
                .thenByDescending { it.height }
                .thenByDescending { it.score }
                .thenByDescending { it.updatedAtMs },
        )

    fun buttonLabel(video: VideoStream?, detailed: Boolean): String {
        if (video == null) return "Pick Video"
        val type = video.streamType.uppercase(Locale.US)
        if (!detailed) return "Video: $type"
        val res = resolutionLabel(video)
        return if (res != null) "Video: $res $type" else "Video: $type"
    }

    fun dropdownTitle(video: VideoStream, detailed: Boolean): String {
        val star = if (video.isPlaying) " ★ Playing" else ""
        if (video.streamType == "torrent") {
            val tag = if (video.url.startsWith("magnet:", ignoreCase = true)) "MAGNET" else ".TORRENT"
            return "${video.label} [$tag]$star"
        }
        val type = video.streamType.uppercase(Locale.US)
        if (!detailed) return "${video.label} [$type]${if (video.isPlaying) " ★" else ""}"
        val parts = buildList {
            if (video.source == "local-file" && video.label.isNotBlank()) add(video.label.take(28))
            resolutionLabel(video)?.let { add(it) }
            add(type)
            formatDuration(video.durationSec)?.let { add(it) }
        }
        return parts.joinToString(" · ") + star
    }

    fun dropdownSubtitle(video: VideoStream, nowMs: Long = System.currentTimeMillis()): String {
        val ageSec = ((nowMs - video.updatedAtMs).coerceAtLeast(0L)) / 1000L
        val ageText = when {
            ageSec < 60L -> "${ageSec}s ago"
            ageSec < 3600L -> "${ageSec / 60L}m ago"
            else -> "${ageSec / 3600L}h ago"
        }
        if (video.streamType == "torrent") {
            val kind = if (video.url.startsWith("magnet:", ignoreCase = true)) "Magnet P2P" else ".torrent file"
            val hostOrName = extractHostOrFile(video.url, "")
            return if (hostOrName.isNotBlank() && !video.url.startsWith("magnet:", ignoreCase = true)) {
                "$kind · $ageText · $hostOrName"
            } else {
                "$kind · Tap to stream · $ageText"
            }
        }
        val dims = if (video.width > 0 && video.height > 0) "${video.width}×${video.height} · " else ""
        val hostOrName = extractHostOrFile(video.url, video.label)
        return "$dims${video.source} · score ${video.score} · $ageText · $hostOrName"
    }

    fun pickerExtraInfo(video: VideoStream): String = buildList {
        if (video.streamType == "torrent") {
            val btih = Regex("btih:([a-zA-Z0-9]+)", RegexOption.IGNORE_CASE).find(video.url)?.groupValues?.getOrNull(1)
            if (!btih.isNullOrBlank()) add("Hash: ${btih.take(10)}…")
            val trCount = Regex("(?:^|[&?])tr=", RegexOption.IGNORE_CASE).findAll(video.url).count()
            if (trCount > 0) add("$trCount trackers")
        } else {
            val host = runCatching { Uri.parse(video.url).host }.getOrNull()
            if (!host.isNullOrBlank()) add(host)
            val fileName = video.url.substringBefore('?').substringAfterLast('/').takeIf { it.contains('.') }
            if (!fileName.isNullOrBlank()) add(fileName.take(36))
            if (!video.companionAudioUrl.isNullOrBlank()) add("+Companion Audio")
            if (video.headers.isNotEmpty()) add("Auth headers (${video.headers.size})")
            if (video.label.isNotBlank()) add(video.label.take(40))
        }
    }.distinct().joinToString(" · ")

    private fun resolutionLabel(video: VideoStream): String? = when {
        video.height >= 2160 -> "4K"
        video.height > 0 -> "${video.height}p"
        else -> null
    }

    private fun formatDuration(durationSec: Double): String? {
        if (durationSec <= 1.0) return null
        val total = durationSec.toLong()
        val h = total / 3600L
        val m = (total % 3600L) / 60L
        val s = total % 60L
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    private fun extractHostOrFile(url: String, fallback: String): String {
        val parsed = runCatching { Uri.parse(url) }.getOrNull() ?: return fallback.take(28)
        val host = parsed.host.orEmpty()
        val tail = parsed.lastPathSegment?.takeIf { it.isNotBlank() }
        return when {
            host.isNotBlank() && tail != null -> "$host/$tail"
            host.isNotBlank() -> host
            tail != null -> tail
            else -> fallback
        }.take(38)
    }
}
