package com.substream.browser.player

import java.net.URI

/**
 * Pure-Kotlin HLS playlist rewriter for DLNA/TV casting.
 * Rewrites segment URIs, variant playlists, `#EXT-X-KEY` `URI="..."`, and `#EXT-X-MAP` `URI="..."`
 * while preserving query tokens.
 */
object CastHlsRewriter {
    private val URI_ATTR_REGEX = Regex("""URI="([^"]+)"""")

    fun rewriteHlsPlaylist(
        playlistText: String,
        baseUrl: String,
        proxyUrlBuilder: (resolvedAbsoluteUrl: String) -> String,
    ): String {
        val baseUri = URI(baseUrl)
        return playlistText.lineSequence().joinToString("\n") { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> line
                trimmed.startsWith("#") -> URI_ATTR_REGEX.replace(line) { m ->
                    val resolved = baseUri.resolve(m.groupValues[1]).toString()
                    """URI="${proxyUrlBuilder(resolved)}""""
                }
                else -> proxyUrlBuilder(baseUri.resolve(trimmed).toString())
            }
        }
    }
}
