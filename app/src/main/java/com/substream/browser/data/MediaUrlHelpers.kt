package com.substream.browser.data

import org.json.JSONObject
import java.net.URI

/**
 * Pure URL/header helper utilities extracted from [MediaSessionRepository].
 */
internal object MediaUrlHelpers {
    fun parseHeaders(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val map = mutableMapOf<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.optString(k)
            if (v.isNotBlank()) map[k] = v
        }
        return map
    }

    fun guessStreamType(url: String): String {
        val path = runCatching { URI(url).path?.lowercase() }.getOrNull()
            ?: url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            path.endsWith(".m3u8") -> "hls"
            path.endsWith(".mpd") -> "dash"
            path.endsWith(".mp4") -> "mp4"
            path.endsWith(".webm") -> "webm"
            else -> "video"
        }
    }

    fun defaultLabel(url: String, streamType: String): String = try {
        val path = URI(url).path.orEmpty()
        val file = path.substringAfterLast('/').ifBlank { URI(url).host.orEmpty() }
        "$file (${streamType.uppercase()})"
    } catch (_: Exception) {
        "Video (${streamType.uppercase()})"
    }
}
