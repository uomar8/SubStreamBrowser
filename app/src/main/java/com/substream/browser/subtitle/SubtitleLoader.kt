package com.substream.browser.subtitle

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.SubtitleTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI

data class SubtitleLoadResult(
    val cues: List<SubtitleCue>,
    val diagnostic: String,
)

/**
 * Loads subtitle tracks (inline, direct HTTP VTT/SRT/TTML/ASS, or HLS .m3u8 subtitle playlists)
 * with captured replay headers and parses them into [SubtitleCue]s.
 */
// AI-NOTE: parseSimpleVttOrSrt / parseYoutubeXmlSubtitles / parseTimestampMs are `internal` ONLY so unit tests can call them.
@androidx.annotation.OptIn(UnstableApi::class)
class SubtitleLoader(
    private val httpClient: OkHttpClient,
) {
    private val parserFactory = DefaultSubtitleParserFactory()

    suspend fun loadCuesWithDiagnostics(track: SubtitleTrack): SubtitleLoadResult = withContext(Dispatchers.IO) {
        val rawBytes: ByteArray
        val sourceDesc: String
        val validInline = track.inlineContent?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) && it.length > 10 }
        when {
            validInline != null -> {
                rawBytes = validInline.toByteArray(Charsets.UTF_8)
                sourceDesc = "inline (${rawBytes.size} B)"
            }
            track.url.startsWith("http://") || track.url.startsWith("https://") -> {
                rawBytes = fetchBytes(track.url, track.headers)
                sourceDesc = "http (${rawBytes.size} B)"
            }
            else -> {
                return@withContext SubtitleLoadResult(
                    cues = emptyList(),
                    diagnostic = "Unsupported URL scheme (no inline content): ${track.url}",
                )
            }
        }

        val rawText = rawBytes.toString(Charsets.UTF_8)

        // 1. Handle HLS subtitle playlists (#EXTM3U pointing to .vtt segments)
        if (rawText.trimStart().startsWith("#EXTM3U")) {
            val hlsCues = loadHlsSubtitlePlaylist(rawText, track.url, track.headers)
            return@withContext SubtitleLoadResult(
                cues = hlsCues,
                diagnostic = "HLS subtitle playlist via $sourceDesc -> ${hlsCues.size} cues",
            )
        }

        // 2. Handle YouTube timedtext XML (<text start="..." dur="..."> or <p t="..." d="...">)
        if (rawText.trimStart().startsWith("<?xml") || rawText.contains("<transcript") || rawText.contains("<timedtext")) {
            val ytCues = parseYoutubeXmlSubtitles(rawText)
            if (ytCues.isNotEmpty()) {
                val linted = SubtitleCleaner.lintTimings(ytCues).first
                val first = linted.first()
                return@withContext SubtitleLoadResult(
                    cues = linted,
                    diagnostic = "Parsed ${linted.size} YouTube XML cues ($sourceDesc). First: [${first.startMs}ms] \"${first.text.take(40)}\"",
                )
            }
        }

        // 3. For WebVTT and SRT, use our direct parser first (exact startMs/endMs, handles Kind:/Language: headers)
        val fmt = track.format.lowercase()
        if (fmt == "vtt" || fmt == "srt" || fmt == "subrip" || rawText.trimStart().startsWith("WEBVTT")) {
            val direct = parseSimpleVttOrSrt(rawText)
            if (direct.isNotEmpty()) {
                val linted = SubtitleCleaner.lintTimings(direct).first
                val first = linted.first()
                return@withContext SubtitleLoadResult(
                    cues = linted,
                    diagnostic = "Parsed ${linted.size} cues ($fmt, $sourceDesc). First: [${first.startMs}ms..${first.endMs}ms] \"${first.text.take(40)}\"",
                )
            }
        }

        // 3. Fallback to AndroidX Media3 DefaultSubtitleParserFactory (TTML, DFXP, ASS/SSA, exotic VTT/SRT)
        val mimeType = mimeTypeForFormat(fmt)
        val media3Cues = SubtitleCleaner.lintTimings(parseWithMedia3(rawBytes, mimeType)).first
        val diag = if (media3Cues.isNotEmpty()) {
            val first = media3Cues.first()
            "Media3 parsed ${media3Cues.size} cues ($mimeType, $sourceDesc). First: [${first.startMs}ms..${first.endMs}ms]"
        } else {
            val preview = rawText.take(120).replace("\n", "\\n")
            "0 cues parsed ($fmt, $sourceDesc). Preview: $preview"
        }
        SubtitleLoadResult(cues = media3Cues, diagnostic = diag)
    }

    private fun loadHlsSubtitlePlaylist(
        playlistText: String,
        playlistUrl: String,
        headers: Map<String, String>,
    ): List<SubtitleCue> {
        val segmentUrls = playlistText.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { resolveRelativeUrl(playlistUrl, it) }

        val merged = mutableListOf<SubtitleCue>()
        val seen = HashSet<String>()
        for (segUrl in segmentUrls) {
            val segText = runCatching { fetchBytes(segUrl, headers).toString(Charsets.UTF_8) }.getOrNull() ?: continue
            for (cue in parseSimpleVttOrSrt(segText)) {
                val key = "${cue.startMs}:${cue.endMs}:${cue.text}"
                if (seen.add(key)) {
                    merged.add(cue)
                }
            }
        }
        return merged.sortedBy { it.startMs }.mapIndexed { idx, cue -> cue.copy(index = idx) }
    }

    private fun resolveRelativeUrl(baseUrl: String, ref: String): String? {
        return runCatching { URI(baseUrl).resolve(ref).toString() }.getOrNull()
    }

    private fun fetchBytes(url: String, headers: Map<String, String>): ByteArray {
        val reqBuilder = Request.Builder().url(url)
        headers.forEach { (k, v) ->
            if (!k.equals("accept-encoding", ignoreCase = true)) {
                reqBuilder.header(k, v)
            }
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code} fetching subtitle")
            return resp.body?.bytes() ?: ByteArray(0)
        }
    }

    @OptIn(UnstableApi::class)
    private fun parseWithMedia3(data: ByteArray, mimeType: String): List<SubtitleCue> {
        return try {
            val format = Format.Builder().setSampleMimeType(mimeType).build()
            if (!parserFactory.supportsFormat(format)) return emptyList()
            val parser = parserFactory.create(format)
            val cues = mutableListOf<SubtitleCue>()
            var idx = 0
            parser.parse(
                data,
                0,
                data.size,
                SubtitleParser.OutputOptions.allCues(),
            ) { cuesWithTiming ->
                val text = cuesWithTiming.cues
                    .mapNotNull { it.text?.toString()?.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString("\n")
                if (text.isNotEmpty()) {
                    val startMs = (cuesWithTiming.startTimeUs / 1000L).coerceAtLeast(0L)
                    val endMs = if (cuesWithTiming.durationUs > 0 && cuesWithTiming.durationUs < Long.MAX_VALUE / 2) {
                        startMs + (cuesWithTiming.durationUs / 1000L)
                    } else {
                        startMs + 3500L
                    }
                    cues.add(SubtitleCue(index = idx++, startMs = startMs, endMs = endMs, text = text))
                }
            }
            cues.sortedBy { it.startMs }.mapIndexed { i, c -> c.copy(index = i) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun mimeTypeForFormat(format: String): String = when (format.lowercase()) {
        "srt", "subrip" -> MimeTypes.APPLICATION_SUBRIP
        "ttml", "ttml2", "dfxp" -> MimeTypes.APPLICATION_TTML
        "ass", "ssa" -> MimeTypes.TEXT_SSA
        else -> MimeTypes.TEXT_VTT
    }

    internal fun parseSimpleVttOrSrt(raw: String): List<SubtitleCue> {
        val normalized = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace("\r", "\n")
        val blocks = normalized.split(Regex("\n{2,}"))
        val cues = mutableListOf<SubtitleCue>()
        val timeRegex = Regex("""(\d{1,2}:)?\d{2}:\d{2}[.,]\d{3}\s*-->\s*(\d{1,2}:)?\d{2}:\d{2}[.,]\d{3}""")
        var idx = 0
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            val first = lines[0]
            if (first.startsWith("WEBVTT") || first.startsWith("NOTE") || first.startsWith("STYLE") || first.startsWith("REGION")) {
                continue
            }
            val timeIdx = lines.indexOfFirst { "-->" in it }
            if (timeIdx < 0) continue
            val match = timeRegex.find(lines[timeIdx]) ?: continue
            val parts = match.value.split("-->").map { it.trim() }
            val text = lines.drop(timeIdx + 1)
                .joinToString("\n")
                .replace(Regex("<[^>]+>"), "")
                .trim()
            if (text.isNotEmpty()) {
                val startMs = parseTimestampMs(parts[0])
                val endMs = parseTimestampMs(parts[1]).coerceAtLeast(startMs + 500L)
                cues.add(
                    SubtitleCue(
                        index = idx++,
                        startMs = startMs,
                        endMs = endMs,
                        text = text,
                    ),
                )
            }
        }
        return cues.sortedBy { it.startMs }.mapIndexed { i, c -> c.copy(index = i) }
    }

    internal fun parseYoutubeXmlSubtitles(xml: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        var idx = 0
        // Format 1: <text start="1.23" dur="2.45">Hello</text>
        val textRe = Regex("""<text\s+[^>]*start="([\d.]+)"[^>]*?(?:dur="([\d.]+)")?[^>]*>(.*?)</text>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        for (m in textRe.findAll(xml)) {
            val startMs = ((m.groupValues[1].toDoubleOrNull() ?: 0.0) * 1000).toLong()
            val durMs = ((m.groupValues[2].toDoubleOrNull() ?: 2.5) * 1000).toLong().coerceAtLeast(500L)
            val text = unescapeHtml(m.groupValues[3]).replace(Regex("<[^>]+>"), "").trim()
            if (text.isNotEmpty()) {
                cues.add(SubtitleCue(idx++, startMs, startMs + durMs, text))
            }
        }
        if (cues.isNotEmpty()) return cues.sortedBy { it.startMs }

        // Format 2: <p t="1230" d="2450">Hello</p>
        val pRe = Regex("""<p\s+[^>]*t="(\d+)"[^>]*?(?:d="(\d+)")?[^>]*>(.*?)</p>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        for (m in pRe.findAll(xml)) {
            val startMs = m.groupValues[1].toLongOrNull() ?: 0L
            val durMs = (m.groupValues[2].toLongOrNull() ?: 2500L).coerceAtLeast(500L)
            val text = unescapeHtml(m.groupValues[3]).replace(Regex("<[^>]+>"), "").trim()
            if (text.isNotEmpty()) {
                cues.add(SubtitleCue(idx++, startMs, startMs + durMs, text))
            }
        }
        return cues.sortedBy { it.startMs }
    }

    private fun unescapeHtml(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("\n", " ")

    internal fun parseTimestampMs(ts: String): Long {
        val clean = ts.replace(',', '.')
        val parts = clean.split(':')
        val secPart = parts.last().toDoubleOrNull() ?: 0.0
        val minPart = if (parts.size >= 2) parts[parts.size - 2].toLongOrNull() ?: 0L else 0L
        val hrPart = if (parts.size >= 3) parts[0].toLongOrNull() ?: 0L else 0L
        return ((hrPart * 3600 + minPart * 60) * 1000L) + (secPart * 1000).toLong()
    }
}
