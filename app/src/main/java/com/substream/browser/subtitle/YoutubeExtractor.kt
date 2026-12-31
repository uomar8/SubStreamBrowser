package com.substream.browser.subtitle

import com.substream.browser.model.SubtitleTrack
import com.substream.browser.model.VideoStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

data class YoutubeExtractionResult(
    val videoId: String,
    val videos: List<VideoStream>,
    val subtitles: List<SubtitleTrack>,
    val diagnostic: String,
)

/**
 * Extracts direct playable streams (HLS, muxed MP4, and adaptive video+audio) and WebVTT
 * caption tracks for YouTube watch/shorts URLs using InnerTube clients that do not require
 * JS signature deciphering (ANDROID_VR -> IOS -> IOS_PRODUCER), mirroring yt-dlp's strategy.
 */
class YoutubeExtractor(
    private val httpClient: OkHttpClient,
) {
    private data class ClientSpec(
        val name: String,
        val clientId: String,
        val version: String,
        val userAgent: String,
        val contextClient: JSONObject,
    )

    private val clients = listOf(
        ClientSpec(
            name = "IOS_PRODUCER",
            clientId = "92",
            version = "0.147.945",
            userAgent = "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            contextClient = JSONObject()
                .put("clientName", "IOS_PRODUCER")
                .put("clientVersion", "0.147.945")
                .put("deviceMake", "Apple")
                .put("deviceModel", "iPhone16,2")
                .put("osName", "iPhone")
                .put("osVersion", "18.3.2.22D82")
                .put("hl", "en")
                .put("gl", "US"),
        ),
        ClientSpec(
            name = "ANDROID_VR",
            clientId = "28",
            version = "1.65.10",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            contextClient = JSONObject()
                .put("clientName", "ANDROID_VR")
                .put("clientVersion", "1.65.10")
                .put("deviceMake", "Oculus")
                .put("deviceModel", "Quest 3")
                .put("androidSdkVersion", 32)
                .put("osName", "Android")
                .put("osVersion", "12L")
                .put("hl", "en")
                .put("gl", "US"),
        ),
        ClientSpec(
            name = "IOS",
            clientId = "5",
            version = "21.26.4",
            userAgent = "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            contextClient = JSONObject()
                .put("clientName", "IOS")
                .put("clientVersion", "21.26.4")
                .put("deviceMake", "Apple")
                .put("deviceModel", "iPhone16,2")
                .put("osName", "iPhone")
                .put("osVersion", "18.3.2.22D82")
                .put("hl", "en")
                .put("gl", "US"),
        ),
    )

    companion object {
        private val WATCH_RE = Regex("""(?:youtube\.com/(?:watch\?.*?[&?]v=|shorts/|embed/)|youtu\.be/)([A-Za-z0-9_-]{11})""")

        fun extractVideoId(url: String): String? {
            if (!url.contains("youtu", ignoreCase = true)) return null
            val m = WATCH_RE.find(url)
            if (m != null) return m.groupValues[1]
            // Fallback for watch?v=... at start of query
            val q = Regex("""[?&]v=([A-Za-z0-9_-]{11})""").find(url)
            return q?.groupValues?.get(1)
        }
    }

    suspend fun extract(videoId: String): YoutubeExtractionResult = withContext(Dispatchers.IO) {
        val notes = mutableListOf<String>()
        for (client in clients) {
            val attempt = runCatching { queryClient(videoId, client) }.getOrElse { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                notes.add("${client.name}:err(${err.message})")
                null
            }
            if (attempt != null && attempt.videos.isNotEmpty()) {
                return@withContext attempt
            }
            if (attempt != null) {
                notes.add(attempt.diagnostic)
            }
        }
        YoutubeExtractionResult(
            videoId = videoId,
            videos = emptyList(),
            subtitles = emptyList(),
            diagnostic = "YT[$videoId] failed: ${notes.joinToString("; ")}",
        )
    }

    private fun queryClient(videoId: String, client: ClientSpec): YoutubeExtractionResult {
        val bodyJson = JSONObject()
            .put("videoId", videoId)
            .put("contentCheckOk", true)
            .put("racyCheckOk", true)
            .put("context", JSONObject().put("client", client.contextClient))

        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .header("Content-Type", "application/json")
            .header("User-Agent", client.userAgent)
            .header("X-YouTube-Client-Name", client.clientId)
            .header("X-YouTube-Client-Version", client.version)
            .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
            .build()

        val respBody = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            resp.body?.string().orEmpty()
        }

        val root = JSONObject(respBody)
        val playability = root.optJSONObject("playabilityStatus")
        val status = playability?.optString("status").orEmpty()
        val reason = playability?.optString("reason").orEmpty()
        val details = root.optJSONObject("videoDetails")
        val title = details?.optString("title")?.takeIf { it.isNotBlank() } ?: "YouTube Video"
        val headers = mapOf("User-Agent" to client.userAgent)

        val videos = mutableListOf<VideoStream>()
        val sd = root.optJSONObject("streamingData")
        if (sd != null) {
            val hlsUrl = if (!sd.isNull("hlsManifestUrl")) sd.optString("hlsManifestUrl") else ""
            if (hlsUrl.startsWith("http")) {
                videos.add(
                    VideoStream(
                        id = "vid:$hlsUrl",
                        url = hlsUrl,
                        streamType = "hls",
                        source = "yt-${client.name.lowercase()}",
                        evidence = "hls-body",
                        label = "$title (HLS · ${client.name})",
                        headers = headers,
                        score = 190,
                    ),
                )
            }

            // Muxed formats (video + audio together)
            val formats = sd.optJSONArray("formats")
            if (formats != null) {
                for (i in 0 until formats.length()) {
                    val f = formats.optJSONObject(i) ?: continue
                    val url = if (!f.isNull("url")) f.optString("url") else ""
                    if (!url.startsWith("http")) continue
                    val mime = f.optString("mimeType")
                    val q = f.optString("qualityLabel").ifBlank { "${f.optInt("height")}p" }
                    videos.add(
                        VideoStream(
                            id = "vid:$url",
                            url = url,
                            streamType = if ("webm" in mime) "webm" else "mp4",
                            source = "yt-${client.name.lowercase()}",
                            evidence = "webrequest",
                            label = "$title ($q)",
                            height = f.optInt("height"),
                            width = f.optInt("width"),
                            headers = headers,
                            score = 160 + (f.optInt("height") / 100),
                        ),
                    )
                }
            }

            // Adaptive formats (higher resolution video paired with best audio via MergingMediaSource)
            val adaptive = sd.optJSONArray("adaptiveFormats")
            if (adaptive != null) {
                var bestAudioUrl: String? = null
                var bestAudioBitrate = -1
                val adaptiveVideos = mutableListOf<JSONObject>()

                for (i in 0 until adaptive.length()) {
                    val f = adaptive.optJSONObject(i) ?: continue
                    val url = if (!f.isNull("url")) f.optString("url") else ""
                    if (!url.startsWith("http")) continue
                    val mime = f.optString("mimeType").lowercase()
                    if (mime.startsWith("audio/")) {
                        val br = f.optInt("bitrate", 0)
                        if (br > bestAudioBitrate) {
                            bestAudioBitrate = br
                            bestAudioUrl = url
                        }
                    } else if (mime.startsWith("video/")) {
                        adaptiveVideos.add(f)
                    }
                }

                if (bestAudioUrl != null) {
                    adaptiveVideos
                        .sortedByDescending { it.optInt("height", 0) }
                        .distinctBy { it.optInt("height", 0) }
                        .take(3)
                        .forEach { f ->
                            val url = f.optString("url")
                            val mime = f.optString("mimeType").lowercase()
                            val h = f.optInt("height", 0)
                            val q = f.optString("qualityLabel").ifBlank { "${h}p" }
                            videos.add(
                                VideoStream(
                                    id = "vid:$url",
                                    url = url,
                                    streamType = if ("webm" in mime) "webm" else "mp4",
                                    source = "yt-${client.name.lowercase()}",
                                    evidence = "hls-body",
                                    label = "$title ($q HD)",
                                    width = f.optInt("width"),
                                    height = h,
                                    headers = headers,
                                    companionAudioUrl = bestAudioUrl,
                                    score = 175 + (h / 100),
                                ),
                            )
                        }
                }
            }
        }

        // Caption tracks
        val subtitles = mutableListOf<SubtitleTrack>()
        val capTracks = root.optJSONObject("captions")
            ?.optJSONObject("playerCaptionsTracklistRenderer")
            ?.optJSONArray("captionTracks")
        if (capTracks != null) {
            for (i in 0 until capTracks.length()) {
                val t = capTracks.optJSONObject(i) ?: continue
                val baseUrl = t.optString("baseUrl")
                if (!baseUrl.startsWith("http")) continue
                val vttUrl = if ("fmt=" in baseUrl) baseUrl else "$baseUrl&fmt=vtt"
                val lang = t.optString("languageCode", "und").lowercase()
                val nameObj = t.optJSONObject("name")
                val label = nameObj?.optString("simpleText")?.takeIf { it.isNotBlank() }
                    ?: nameObj?.optJSONArray("runs")?.optJSONObject(0)?.optString("text")
                    ?: lang.uppercase()
                subtitles.add(
                    SubtitleTrack(
                        id = "sub:$vttUrl",
                        url = vttUrl,
                        format = "vtt",
                        source = "yt-${client.name.lowercase()}",
                        lang = lang,
                        label = label,
                        headers = headers,
                    ),
                )
            }
        }

        val diag = "${client.name}: status=$status ${reason.take(40)} videos=${videos.size} subs=${subtitles.size}"
        return YoutubeExtractionResult(
            videoId = videoId,
            videos = videos.sortedByDescending { it.score },
            subtitles = subtitles,
            diagnostic = diag,
        )
    }
}
