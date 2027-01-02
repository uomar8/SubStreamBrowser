package com.substream.browser.data

/**
 * Redacts URLs, magnet links, local file paths, infohashes, torrent proxy keys, auth tokens, and IPs
 * from debug logs and exported diagnostic reports without corrupting HH:MM:SS timestamps.
 */
object LogSanitizer {

    private val URL_RE = Regex("""(?:https?|blob|file|content|local|texttrack|ftp|chrome|rtsp|wss?|udp)://[^\s"'<>)\]]+|data:[^\s"'<>)\]]+""", RegexOption.IGNORE_CASE)
    private val MAGNET_RE = Regex("""magnet:\?[^\s"'<>)\]]+""", RegexOption.IGNORE_CASE)
    private val STORAGE_PATH_RE = Regex("""/(?:storage/emulated/\d+|storage/[^/\s"'<>)\]]+|mnt/[^/\s"'<>)\]]+|sdcard|data/user/\d+|data/data|data/local)/[^\s"'<>)\]]+""", RegexOption.IGNORE_CASE)
    private val TIMEDTEXT_PATH_RE = Regex("""/api/timedtext\?[^\s"'<>)\]]+""", RegexOption.IGNORE_CASE)
    private val AUTH_HEADER_RE = Regex("""\b(Authorization|Proxy-Authorization|Cookie|Set-Cookie|X-Api-Key|X-SubStream-Token)\s*[:=]\s*[^\r\n]+""", RegexOption.IGNORE_CASE)

    // Contextual torrent key redaction (catches both 40-char SHA-1 and 8-char truncated keys like key=320a8309_1)
    private val TORRENT_KEY_RE = Regex("""\b(key=)(?!\[hidden-)[0-9a-fA-F]{6,64}(_\d+)?\b""")
    private val INFOHASH_RE = Regex("""\bbtih:[a-f0-9]{40}(?![a-f0-9])|\bbtih:[a-z2-7]{32}(?![a-z2-7])|\bbtmh:1220[a-f0-9]{64}(?![a-f0-9])|(?<![a-f0-9])[a-f0-9]{64}(?![a-f0-9])|(?<![a-f0-9])[a-f0-9]{40}(?![a-f0-9])""", RegexOption.IGNORE_CASE)

    // Strict IPv4 (valid octets 0..255, optional :port)
    private const val IPV4_OCTET = """(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)"""
    private val IPV4_RE = Regex("""(?<![\d.vV])$IPV4_OCTET(?:\.$IPV4_OCTET){3}(?::\d+)?(?![\d.])""")

    // Strict IPv6: NEVER matches HH:MM:SS timestamps because it requires EITHER
    //   - 8 full hextets (7 colons), OR
    //   - 6 hextets + embedded IPv4, OR
    //   - explicit "::" compression (with optional embedded IPv4 / zone ID)
    private const val HEXTET = """[0-9a-fA-F]{1,4}"""
    private val IPV6_CORE =
        """(?:$HEXTET:){7}$HEXTET|""" +
            """(?:$HEXTET:){6}$IPV4_OCTET(?:\.$IPV4_OCTET){3}|""" +
            """(?:(?:$HEXTET:){0,6}$HEXTET)?::(?:(?:$HEXTET:){0,5}(?:$IPV4_OCTET(?:\.$IPV4_OCTET){3}|$HEXTET))?"""
    private val IPV6_RE = Regex("""\[(?:$IPV6_CORE)(?:%[0-9a-zA-Z_.-]+)?\](?::\d+)?|(?<![0-9a-fA-F:.@])(?:$IPV6_CORE)(?:%[0-9a-zA-Z_.-]+)?(?![0-9a-zA-Z:])""")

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
        val s6 = TORRENT_KEY_RE.replace(s5) { m -> "${m.groupValues[1]}[hidden-ih]${m.groupValues[2]}" }
        val s7 = INFOHASH_RE.replace(s6) { "[hidden-ih]" }
        val s8 = if (s7.indexOf("::") >= 0 || s7.count { it == ':' } >= 6) IPV6_RE.replace(s7) { "[hidden-ip]" } else s7
        return IPV4_RE.replace(s8) { "[hidden-ip]" }
    }
}
