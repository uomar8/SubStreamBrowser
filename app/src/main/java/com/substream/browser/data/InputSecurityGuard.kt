package com.substream.browser.data

import java.io.File
import java.util.Locale

/**
 * Security boundary helpers for untrusted WebExtension messages and disk writes:
 * - Restricts web-extracted stream/subtitle URLs to http/https/blob (blocks file://, content://, javascript:, data:)
 * - Caps inline subtitle payloads to prevent OOM from malicious pages
 * - Prevents ../ path traversal via canonicalPath verification
 */
object InputSecurityGuard {

    private const val MAX_INLINE_SUBTITLE_CHARS = 1_500_000 // keep in sync with background.js MAX_BODY_BYTES

    private val INFOHASH_RE = Regex("""^(?:[a-fA-F0-9]{40}|[a-zA-Z2-7]{32})$""")

    fun isValidInfoHash(raw: String): Boolean = INFOHASH_RE.matches(raw.trim())

    private val NUMERIC_HOST_RE = Regex("^(?:0x[0-9a-f]+|\\d+)(?:\\.(?:0x[0-9a-f]+|\\d+)){0,3}$", RegexOption.IGNORE_CASE)
    private val STRICT_IPV4_RE = Regex("^(?:0|[1-9]\\d{0,2})(?:\\.(?:0|[1-9]\\d{0,2})){3}$")

    private fun extractHost(clean: String): String {
        val authority = clean.substringAfter("://")
            .substringBefore('/').substringBefore('?').substringBefore('#').substringBefore('\\')
        val hostPort = authority.substringAfterLast('@')
        val raw = if (hostPort.startsWith("[")) hostPort.substringAfter('[').substringBefore(']') else hostPort.substringBefore(':')
        return raw.trim().trimEnd('.').lowercase(Locale.US)
    }

    private fun isPrivateOrUnsafeHost(host: String): Boolean {
        if (host.isBlank() || host == "localhost" || host.endsWith(".localhost")) return true
        if (host.contains(':')) {
            val addr = runCatching { java.net.InetAddress.getByName(host) }.getOrNull() ?: return true
            val b = addr.address
            return addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isSiteLocalAddress ||
                addr.isMulticastAddress || (b.size == 16 && (b[0].toInt() and 0xFE) == 0xFC)
        }
        if (NUMERIC_HOST_RE.matches(host)) {
            if (!STRICT_IPV4_RE.matches(host)) return true // octal / hex / short / integer forms
            val o = host.split('.').map { it.toInt() }
            if (o.any { it > 255 }) return true
            val (a, b) = o[0] to o[1]
            return a == 0 || a == 10 || a == 127 || a >= 224 || (a == 169 && b == 254) ||
                (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 100 && b in 64..127)
        }
        return false
    }

    fun isSafeWebMediaUrl(url: String?, allowBlob: Boolean = true): Boolean {
        val clean = url?.trim() ?: return false
        if (clean.isEmpty() || clean.length > 8192) return false
        val lower = clean.lowercase(Locale.US)
        if (lower.startsWith("https://") || lower.startsWith("http://")) {
            return !isPrivateOrUnsafeHost(extractHost(clean))
        }
        if (allowBlob && (lower.startsWith("blob:http://") || lower.startsWith("blob:https://"))) {
            return isSafeWebMediaUrl(clean.substringAfter(':'), allowBlob = false)
        }
        return false
    }

    fun sanitizeSubtitlePayload(raw: String?, maxChars: Int = MAX_INLINE_SUBTITLE_CHARS): String? {
        if (raw.isNullOrEmpty()) return null
        return if (raw.length > maxChars) raw.take(maxChars) else raw
    }

    fun safeChildFile(baseDir: File, rawFileName: String, fallback: String = "file"): File {
        val cleanName = rawFileName
            .replace('\\', '_')
            .replace('/', '_')
            .replace("..", "_")
            .replace(Regex("""[^A-Za-z0-9\u0600-\u06FF._-]"""), "_")
            .trim('.')
            .ifBlank { fallback }
            .take(80)
        val baseCanon = baseDir.canonicalFile
        val target = File(baseCanon, cleanName).canonicalFile
        val prefix = baseCanon.path.trimEnd(File.separatorChar) + File.separatorChar
        require(target.path.startsWith(prefix)) { "Path traversal blocked: $rawFileName" }
        return target
    }

    private val EPHEMERAL_PARAMS = setOf("_t", "t", "ts", "_", "seq", "rnd", "rand", "cb", "cachebuster", "m")

    fun canonicalStreamKey(url: String): String = runCatching {
        val uri = java.net.URI(url)
        val scheme = uri.scheme.lowercase(Locale.US)
        val host = uri.host?.lowercase(Locale.US)
        val defaultPort = if (scheme == "https") 443 else if (scheme == "http") 80 else -1
        val origin = if (host == null) "$scheme://${uri.rawAuthority?.lowercase(Locale.US).orEmpty()}"
        else "$scheme://$host${if (uri.port != -1 && uri.port != defaultPort) ":${uri.port}" else ""}"
        val query = uri.rawQuery
        if (query.isNullOrBlank()) "$origin${uri.rawPath ?: ""}"
        else {
            val kept = query.split('&').filter { it.substringBefore('=').lowercase(Locale.US) !in EPHEMERAL_PARAMS }.sorted()
            "$origin${uri.rawPath ?: ""}${if (kept.isEmpty()) "" else "?${kept.joinToString("&")}"}"
        }
    }.getOrDefault(url)
}
