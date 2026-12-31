package com.substream.browser.data

/**
 * Redacts URLs, magnet links, local file paths, and query parameters from debug logs
 * and exported diagnostic reports so users can share logs without exposing visited websites,
 * video names, tokens, or IPs.
 */
object LogSanitizer {

    private val URL_RE = Regex("""(?:https?|blob|file|content|local|texttrack|ftp|chrome|rtsp|wss?|udp)://[^\s"'<>)\]]+|data:[^\s"'<>)\]]+""", RegexOption.IGNORE_CASE)
    private val MAGNET_RE = Regex("""magnet:\?[^\s"'<>)\]]+""", RegexOption.IGNORE_CASE)
    private val STORAGE_PATH_RE = Regex("""/(?:storage/emulated/\d+|storage/[^/\s"'<>)\]]+|mnt/[^/\s"'<>)\]]+|sdcard|data/user/\d+|data/data|data/local)/[^\s"'<>)\]]+""", RegexOption.IGNORE_CASE)
    private val TIMEDTEXT_PATH_RE = Regex("""/api/timedtext\?[^\s"'<>)\]]+""", RegexOption.IGNORE_CASE)
    private val AUTH_HEADER_RE = Regex("""\b(Authorization|Proxy-Authorization|Cookie|Set-Cookie|X-Api-Key|X-SubStream-Token)\s*[:=]\s*[^\r\n]+""", RegexOption.IGNORE_CASE)
    private val IPV4_RE = Regex("""(?<![\d.])\b(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?\b(?![\d.])""")
    private val IPV6_RE = Regex("""(?<![\w:])(?:(?:[0-9a-f]{1,4}:){7}[0-9a-f]{1,4}|(?:[0-9a-f]{1,4}:){1,7}:(?:[0-9a-f]{1,4}(?::[0-9a-f]{1,4}){0,6})?|::(?:[0-9a-f]{1,4}(?::[0-9a-f]{1,4}){0,6})?)(?![\w:])""", RegexOption.IGNORE_CASE)
    private val EXT_RE = Regex("""\.(m3u8|mpd|mp4|webm|mkv|ts|m4s|mov|avi|aac|m4a|torrent|vtt|srt|ass|ssa|ttml|dfxp|xml)(?:[?#]|$)""", RegexOption.IGNORE_CASE)

    fun redactUrl(url: String?): String {
        if (url.isNullOrBlank()) return "[none]"
        if (url.startsWith("local://", ignoreCase = true)) return "[local-file]"
        if (url.startsWith("content://", ignoreCase = true)) return "[hidden-local-uri]"
        if (url.startsWith("texttrack://", ignoreCase = true)) return "[texttrack]"
        if (url.startsWith("blob:", ignoreCase = true)) return "[hidden-blob]"
        if (url.startsWith("magnet:", ignoreCase = true)) return "[hidden-magnet]"
        val ext = EXT_RE.find(url)?.groupValues?.getOrNull(1)?.lowercase()
        return if (ext != null) "[hidden-url:.$ext]" else "[hidden-url]"
    }

    fun redactUrls(text: String): String {
        if (text.isBlank()) return text
        val s1 = MAGNET_RE.replace(text) { "[hidden-magnet]" }
        val s2 = URL_RE.replace(s1) { m -> redactUrl(m.value) }
        val s3 = AUTH_HEADER_RE.replace(s2) { m -> "${m.groupValues[1]}: [hidden-token]" }
        val s4 = STORAGE_PATH_RE.replace(s3) { "[hidden-path]" }
        val s5 = TIMEDTEXT_PATH_RE.replace(s4) { "[hidden-path:timedtext]" }
        return IPV6_RE.replace(IPV4_RE.replace(s5) { "[hidden-ip]" }) { "[hidden-ip]" }
    }
}
