package com.substream.browser.player

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class IptvChannel(
    val name: String,
    val group: String = "",
    val url: String,
)

/**
 * Lightweight parser for #EXTM3U / #EXTINF IPTV channel playlists.
 */
object IptvParser {
    private val GROUP_RE = Regex("""group-title="([^"]*)"""", RegexOption.IGNORE_CASE)

    fun parse(rawText: String): List<IptvChannel> {
        val out = mutableListOf<IptvChannel>()
        var pendingName: String? = null
        var pendingGroup = ""
        for (rawLine in rawText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                pendingGroup = GROUP_RE.find(line)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                pendingName = line.substringAfterLast(',', "").trim().ifBlank { "Channel ${out.size + 1}" }
            } else if (!line.startsWith("#")) {
                if (line.startsWith("http://", true) ||
                    line.startsWith("https://", true) ||
                    line.startsWith("rtsp://", true)
                ) {
                    val name = pendingName ?: line.substringAfterLast('/').substringBefore('?').ifBlank { "Stream ${out.size + 1}" }
                    out.add(IptvChannel(name = name, group = pendingGroup, url = line))
                }
                pendingName = null
                pendingGroup = ""
            }
        }
        return out
    }

    suspend fun fetchFromUrl(httpClient: OkHttpClient, url: String): List<IptvChannel> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(url.trim())
            .header("User-Agent", "Mozilla/5.0")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val body = resp.body?.string().orEmpty()
            parse(body)
        }
    }
}
