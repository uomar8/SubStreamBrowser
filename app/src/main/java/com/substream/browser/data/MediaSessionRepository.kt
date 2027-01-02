package com.substream.browser.data

import com.substream.browser.model.MediaSessionState
import com.substream.browser.model.SubtitleTrack
import com.substream.browser.model.VideoStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.net.URI

/**
 * Central state store merging GeckoView WebExtension network & DOM signals.
 *
 * Applies PlayBridge-inspired lifecycle and ranking rules:
 *  - Hard navigation clears the tab's detected videos/subtitles.
 *  - SPA soft navigation keeps existing rows and bumps [MediaSessionState.mediaLifecycle]
 *    so new streams rank above stale ones.
 *  - Videos are ranked by evidence strength + playing state + adaptive format + lifecycle.
 */
class MediaSessionRepository {

    private val _state = MutableStateFlow(MediaSessionState())
    val state: StateFlow<MediaSessionState> = _state.asStateFlow()

    private val tabBuckets = java.util.concurrent.ConcurrentHashMap<String, MediaSessionState>()
    @Volatile private var activeTabKey: String = "default"
    private val timeFormatter = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss")

    @Volatile
    private var latestCompanionAudioUrl: String? = null

    private val evidenceWeights = mapOf(
        "synthetic-hls" to 110,
        "hls-body" to 100,
        "dash-body" to 100,
        "webrequest" to 70,
        "dom-video" to 55,
        "unknown" to 10,
    )

    private val tabLock = Any()

    fun switchActiveTab(tabId: String, tabUrl: String = "", tabTitle: String = ""): Unit = synchronized(tabLock) {
        if (tabId == activeTabKey) return
        val current = _state.value
        if (tabBuckets.size >= 30 && !tabBuckets.containsKey(activeTabKey)) {
            tabBuckets.keys.firstOrNull()?.let { tabBuckets.remove(it) }
        }
        tabBuckets[activeTabKey] = current.copy(debugLogs = emptyList())
        activeTabKey = tabId
        latestCompanionAudioUrl = null
        val restored = tabBuckets[tabId] ?: MediaSessionState(
            currentUrl = tabUrl,
            pageTitle = tabTitle,
        )
        _state.value = restored.copy(
            currentUrl = tabUrl.ifBlank { restored.currentUrl },
            pageTitle = tabTitle.ifBlank { restored.pageTitle },
            debugLogs = current.debugLogs,
        )
    }

    fun removeTab(tabId: String) = synchronized(tabLock) { tabBuckets.remove(tabId) }

    @Volatile var clearVideosOnUrlChange: Boolean = true
    @Volatile var disableMpegDash: Boolean = false

    fun onPageUrlChanged(url: String, title: String? = null) {
        _state.update { current ->
            val shouldClear = clearVideosOnUrlChange &&
                com.substream.browser.browser.BrowserShield.shouldClearStreamsOnUrlChange(current.currentUrl, url)
            val nextVideos = if (shouldClear) {
                current.videos.filter { (it.source == "local-file" && !it.url.contains("/torrent_streams/")) || it.source == "direct-url" }
            } else {
                current.videos
            }
            val nextSubs = if (shouldClear) {
                current.subtitles.filter { it.source == "local-file" }
            } else {
                current.subtitles
            }
            val nextActive = if (shouldClear) nextVideos.firstOrNull()?.id else current.activeVideoId
            current.copy(
                currentUrl = url,
                pageTitle = title ?: current.pageTitle,
                videos = nextVideos,
                subtitles = nextSubs,
                activeVideoId = nextActive,
            )
        }
    }

    init { com.substream.browser.model.AiTrace.sink = { logDebug(it) } }

    fun logDebug(message: String) {
        val ts = java.time.LocalTime.now().format(timeFormatter)
        val safe = LogSanitizer.redactUrls(message)
        _state.update { current ->
            val updated = (listOf("[$ts] $safe") + current.debugLogs).take(120)
            current.copy(debugLogs = updated)
        }
    }

    fun setSubtitleDiagnostic(diagnostic: String) {
        val safe = LogSanitizer.redactUrls(diagnostic)
        logDebug("SUB_LOAD: $safe")
        _state.update { it.copy(lastSubtitleDiagnostic = safe) }
    }

    fun addManualVideo(url: String, label: String, streamType: String = guessStreamType(url), makeActive: Boolean = true): VideoStream {
        val video = VideoStream(
            id = "vid:$url",
            url = url,
            streamType = streamType,
            source = if (url.startsWith("content://") || url.startsWith("file://")) "local-file" else "direct-url",
            evidence = "webrequest",
            label = label,
            isPlaying = makeActive,
            score = if (makeActive) 250 else 235,
            updatedAtMs = System.currentTimeMillis(),
        )
        _state.update { current ->
            val list = (listOf(video) + current.videos.filterNot { it.id == video.id })
                .sortedByDescending { it.score }
            val nextActive = if (makeActive) video.id else (current.activeVideoId ?: video.id)
            current.copy(videos = list, activeVideoId = nextActive)
        }
        com.substream.browser.model.AiTrace.log("LINK_TO_PLAYER", "manual src=${video.source} type=$streamType active=$makeActive")
        logDebug("MANUAL_VIDEO: Loaded $label ($streamType)")
        return video
    }

    fun addTorrentStreamCandidate(url: String, label: String) {
        val video = VideoStream(
            id = "vid:$url", url = url, streamType = "torrent", source = "dom-torrent",
            evidence = "dom-video", label = label.ifBlank { "Torrent / Magnet Stream" },
            isPlaying = false, score = 135, updatedAtMs = System.currentTimeMillis(),
        )
        _state.update { current ->
            val list = (current.videos.filterNot { it.id == video.id } + video).sortedByDescending { it.score }.take(25)
            current.copy(videos = list, activeVideoId = current.activeVideoId ?: video.id)
        }
    }

    fun clearTorrentSubtitles() = _state.update { cur -> cur.copy(subtitles = cur.subtitles.filterNot { it.source == "torrent-sub" }) }

    fun clearTorrentPlaybackMedia() {
        com.substream.browser.model.AiTrace.log("LINK_REPO_CLEAR_TORRENT", "clearing previous torrent video/sub")
        _state.update { cur ->
            cur.copy(
                videos = cur.videos.filterNot { it.url.startsWith("http://127.0.0.1") || it.url.contains("/torrent_streams/") },
                subtitles = cur.subtitles.filterNot { it.source == "torrent-sub" },
            )
        }
    }

    fun triggerRescan() = _state.update { cur -> cur.copy(rescanNonce = cur.rescanNonce + 1) }

    fun selectVideo(videoId: String) = _state.update { cur -> if (cur.videos.any { it.id == videoId }) cur.copy(activeVideoId = videoId) else cur }
    fun clearSelectedVideo() = _state.update { cur ->
        cur.copy(
            activeVideoId = null,
            lastPlayingPositionMs = 0L,
            selectedSubtitleId = null,
            subtitles = cur.subtitles.map { if (it.isSelected) it.copy(isSelected = false) else it },
        )
    }
    fun selectSubtitle(subId: String?) = _state.update { cur ->
        cur.copy(subtitles = cur.subtitles.map { it.copy(isSelected = subId != null && it.id == subId) }, selectedSubtitleId = subId, subtitlesDisabledByUser = (subId == null))
    }

    fun addLocalSubtitle(
        label: String,
        format: String,
        content: String,
        lang: String = "local",
        autoSelect: Boolean = true,
        source: String = "local-file",
    ): SubtitleTrack {
        val existing = _state.value.subtitles.firstOrNull { it.source == source && it.label == label && it.lang == lang }
        val url = existing?.url ?: "local://file/$source/${label.hashCode().toUInt().toString(16)}/$label"
        val shouldSelect = autoSelect || _state.value.subtitles.none { it.isSelected } ||
            (lang == "en" && _state.value.subtitles.none { it.isSelected && it.lang == "en" })
        upsertSubtitle(url, format, source, lang, label, shouldSelect, false, content, emptyMap())
        logDebug("LOCAL_SUB: Loaded $label ($lang, $source, ${content.length} chars)")
        return _state.value.subtitles.first { it.url == url }
    }

    /** AI-NOTE: Creates/selects a dedicated "Whisper AI (Live)" subtitle track so Voice-to-Subtitle
     *  never mixes its generated cues into an existing VTT track and can be exported cleanly. */
    fun ensureWhisperSubtitleTrack(): SubtitleTrack {
        val url = "whisper://live"
        upsertSubtitle(
            url = url,
            format = "vtt",
            source = "whisper-asr",
            lang = "auto",
            label = "Audio AI (Live)",
            isSelected = true,
            isDefault = false,
            inlineContent = null,
            headers = emptyMap(),
        )
        return _state.value.subtitles.first { it.url == url }
    }

    fun mergeExtractedMedia(
        videos: List<VideoStream>,
        subtitles: List<SubtitleTrack>,
        diagnostic: String,
    ) {
        logDebug("YT_EXTRACT: $diagnostic")
        if (videos.isEmpty() && subtitles.isEmpty()) return
        _state.update { current ->
            val mergedVideos = (videos + current.videos)
                .distinctBy { it.id }
                .sortedByDescending { it.score }
            val mergedSubs = (current.subtitles + subtitles)
                .distinctBy { it.id }
                .sortedWith(compareByDescending<SubtitleTrack> { it.isSelected }.thenByDescending { it.isDefault })
            current.copy(
                videos = mergedVideos,
                subtitles = mergedSubs,
                activeVideoId = current.activeVideoId ?: mergedVideos.firstOrNull()?.id,
                selectedSubtitleId = if (current.subtitlesDisabledByUser) null else (current.selectedSubtitleId ?: mergedSubs.firstOrNull()?.id),
            )
        }
    }

    fun clearDebugLogs() { _state.update { it.copy(debugLogs = emptyList()) } }

    fun clearDetections() {
        latestCompanionAudioUrl = null
        _state.update { current ->
            current.copy(
                rescanNonce = current.rescanNonce + 1,
                videos = emptyList(),
                subtitles = emptyList(),
                activeVideoId = null,
                selectedSubtitleId = null,
                subtitlesDisabledByUser = false,
                lastPlayingPositionMs = 0L,
                lastSubtitleDiagnostic = "Cleared.",
            )
        }
    }

    /**
     * When navigating to a new YouTube video (including SPA transitions), remove stale
     * YouTube videos and timedtext tracks belonging to a different video ID.
     */
    fun pruneForYoutubeVideo(videoId: String) {
        val vidParamRe = Regex("""[?&]v=([A-Za-z0-9_-]{11})""")
        _state.update { current ->
            val keptVideos = current.videos.filterNot { it.source.startsWith("yt-") }
            val keptSubs = current.subtitles.filterNot { sub ->
                val match = vidParamRe.find(sub.url)?.groupValues?.getOrNull(1)
                match != null && match != videoId
            }
            if (keptVideos.size == current.videos.size && keptSubs.size == current.subtitles.size) {
                return@update current
            }
            val nextActiveVid = current.activeVideoId?.takeIf { id -> keptVideos.any { it.id == id } }
                ?: keptVideos.firstOrNull()?.id
            val nextSelectedSub = current.selectedSubtitleId?.takeIf { id -> keptSubs.any { it.id == id } }
                ?: keptSubs.firstOrNull { it.isSelected }?.id
                ?: keptSubs.firstOrNull()?.id
            current.copy(
                videos = keptVideos,
                subtitles = keptSubs,
                activeVideoId = nextActiveVid,
                selectedSubtitleId = nextSelectedSub,
            )
        }
    }

    private fun JSONObject.optStringOrNull(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val value = optString(key)
        return value.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
    }

    fun handleExtensionMessage(json: JSONObject) {
        val type = json.optStringOrNull("type") ?: return
        if (type != "DOM_VIDEO_STATE" && type != "SUBTITLE_DETECTED") {
            logDebug("EXT[$type]: ${json.optStringOrNull("url").orEmpty().take(90)} ${json.optStringOrNull("label").orEmpty()}")
        }
        when (type) {
            "NAVIGATION_HARD" -> {
                val url = json.optStringOrNull("url")
                if (url != null && !url.startsWith("http://") && !url.startsWith("https://")) return
                latestCompanionAudioUrl = null
                _state.update { current ->
                    val keptVideos = current.videos.filter { (it.source == "local-file" && !it.url.contains("/torrent_streams/")) || it.source == "direct-url" }
                    val keptSubs = current.subtitles.filter { it.source == "local-file" }
                    MediaSessionState(currentUrl = url ?: current.currentUrl, videos = keptVideos, subtitles = keptSubs, activeVideoId = keptVideos.firstOrNull()?.id, selectedSubtitleId = keptSubs.firstOrNull { it.isSelected }?.id, mediaLifecycle = 1, rescanNonce = current.rescanNonce + 1, debugLogs = current.debugLogs)
                }
            }

            "NAVIGATION_SPA" -> {
                val url = json.optStringOrNull("url")
                _state.update { current ->
                    val nextLifecycle = current.mediaLifecycle + 1
                    val reranked = current.videos
                        .map { v -> v.copy(score = computeScore(v, nextLifecycle)) }
                        .sortedByDescending { it.score }
                    current.copy(
                        currentUrl = url ?: current.currentUrl,
                        mediaLifecycle = nextLifecycle,
                        videos = reranked,
                    )
                }
            }

            "AUDIO_DETECTED" -> {
                val audioUrl = json.optStringOrNull("url")?.takeIf { InputSecurityGuard.isSafeWebMediaUrl(it, allowBlob = false) } ?: return
                val audioHost = runCatching { URI(audioUrl).host?.lowercase() }.getOrNull()
                latestCompanionAudioUrl = audioUrl
                _state.update { current ->
                    val updatedVideos = current.videos.map { v ->
                        val vHost = runCatching { URI(v.url).host?.lowercase() }.getOrNull()
                        val isDemuxCandidate = v.companionAudioUrl == null &&
                            v.streamType !in listOf("hls", "dash") &&
                            (v.source == "yt-playback" || (audioHost != null && audioHost == vHost))
                        if (isDemuxCandidate) {
                            v.copy(companionAudioUrl = audioUrl)
                        } else {
                            v
                        }
                    }
                    current.copy(videos = updatedVideos)
                }
            }

            "VIDEO_DETECTED" -> {
                val url = json.optStringOrNull("url")?.takeIf { InputSecurityGuard.isSafeWebMediaUrl(it, allowBlob = false) } ?: return
                val streamType = json.optStringOrNull("streamType") ?: "video"
                val source = json.optStringOrNull("source") ?: "gecko-webrequest"
                val evidence = json.optStringOrNull("evidence") ?: "webrequest"
                val label = json.optStringOrNull("label")
                val syntheticBody = InputSecurityGuard.sanitizeSubtitlePayload(json.optStringOrNull("syntheticPlaylistBody"))
                val headers = parseHeaders(json.optJSONObject("headers"))
                upsertVideo(
                    url = url,
                    streamType = streamType,
                    source = source,
                    evidence = evidence,
                    label = label,
                    headers = headers,
                    syntheticPlaylistBody = syntheticBody,
                )
            }

            "DOM_VIDEO_STATE" -> {
                val url = json.optStringOrNull("url")?.takeIf { InputSecurityGuard.isSafeWebMediaUrl(it, allowBlob = true) } ?: return
                val isPlaying = json.optBoolean("isPlaying", false)
                val currentTime = json.optDouble("currentTime", 0.0)
                val duration = json.optDouble("duration", 0.0)
                val width = json.optInt("width", 0)
                val height = json.optInt("height", 0)
                val label = json.optStringOrNull("label")

                _state.update { current ->
                    val nextPosMs = if (isPlaying || currentTime > 0) (currentTime * 1000).toLong() else current.lastPlayingPositionMs
                    // If DOM video uses blob: (MSE/HLS.js), update playback position without demoting the real HTTP .m3u8/.mpd
                    if (url.startsWith("blob:")) {
                        return@update current.copy(lastPlayingPositionMs = nextPosMs)
                    }
                    val existing = current.videos.firstOrNull { it.url == url }
                    val updated = buildMergedVideo(
                        existing = existing,
                        url = url,
                        streamType = existing?.streamType ?: guessStreamType(url),
                        source = existing?.source ?: "dom-video",
                        evidence = existing?.evidence ?: "dom-video",
                        label = label ?: existing?.label ?: defaultLabel(url, existing?.streamType ?: "video"),
                        isPlaying = isPlaying,
                        currentTimeSec = currentTime,
                        durationSec = duration,
                        width = width.takeIf { it > 0 } ?: (existing?.width ?: 0),
                        height = height.takeIf { it > 0 } ?: (existing?.height ?: 0),
                        headers = existing?.headers ?: emptyMap(),
                        syntheticPlaylistBody = existing?.syntheticPlaylistBody,
                        lifecycle = current.mediaLifecycle,
                    )
                    val list = (current.videos.filterNot { it.id == updated.id } + updated)
                        .sortedByDescending { it.score }
                    current.copy(
                        videos = list,
                        activeVideoId = if (isPlaying) updated.id else (current.activeVideoId ?: list.firstOrNull()?.id),
                        lastPlayingPositionMs = nextPosMs,
                    )
                }
            }

            "SUBTITLE_DETECTED" -> {
                val url = json.optStringOrNull("url")?.takeIf { InputSecurityGuard.isSafeWebMediaUrl(it, allowBlob = true) } ?: return
                val format = json.optStringOrNull("format") ?: "vtt"
                val source = json.optStringOrNull("source") ?: "unknown"
                val lang = json.optStringOrNull("lang") ?: "und"
                val label = json.optStringOrNull("label") ?: lang.uppercase()
                val isSelected = json.optBoolean("isSelected", false)
                val isDefault = json.optBoolean("isDefault", false)
                val inlineContent = InputSecurityGuard.sanitizeSubtitlePayload(json.optStringOrNull("inlineContent"))
                val headers = parseHeaders(json.optJSONObject("headers"))

                val cKey = InputSecurityGuard.canonicalStreamKey(url)
                val prev = _state.value.subtitles.firstOrNull { InputSecurityGuard.canonicalStreamKey(it.url) == cKey }
                val sameLangAlready = _state.value.subtitles.any { it.lang.equals(lang, true) && it.label.equals(label, true) && it.inlineContent != null }
                val shouldLog = (prev == null && (inlineContent != null || !sameLangAlready)) ||
                    (isSelected && prev?.isSelected != true) ||
                    (inlineContent != null && prev?.inlineContent == null)
                if (shouldLog) {
                    val line = "EXT[SUBTITLE]: $label ($lang) sel=$isSelected inline=${inlineContent?.length ?: 0}chars ${url.take(75)}"
                    if (_state.value.debugLogs.firstOrNull()?.endsWith(LogSanitizer.redactUrls(line)) != true) logDebug(line)
                }

                upsertSubtitle(
                    url = url,
                    format = format,
                    source = source,
                    lang = lang,
                    label = label,
                    isSelected = isSelected,
                    isDefault = isDefault,
                    inlineContent = inlineContent,
                    headers = headers,
                )
            }

            "TORRENT_DETECTED" -> {
                val url = json.optStringOrNull("url")?.trim() ?: return
                val isValid = url.startsWith("magnet:?", ignoreCase = true) ||
                    InputSecurityGuard.isSafeWebMediaUrl(url, allowBlob = false)
                if (!isValid) return
                val label = json.optStringOrNull("label") ?: "Torrent / Magnet Stream"
                addTorrentStreamCandidate(url, label)
            }

            "RESCAN_COMPLETE" -> {
                val v = json.optInt("videos", 0)
                val t = json.optInt("torrents", 0)
                val tr = json.optInt("tracks", 0)
                logDebug("RESCAN_COMPLETE: videos=$v torrents=$t tracks=$tr")
            }
        }
    }

    private fun upsertVideo(
        url: String,
        streamType: String,
        source: String,
        evidence: String,
        label: String? = null,
        headers: Map<String, String>,
        syntheticPlaylistBody: String?,
    ) {
        if (disableMpegDash && streamType.equals("dash", ignoreCase = true)) return
        val canonicalKey = InputSecurityGuard.canonicalStreamKey(url)
        _state.update { current ->
            val existing = current.videos.firstOrNull { it.url == url || InputSecurityGuard.canonicalStreamKey(it.url) == canonicalKey }
            val keepMasterUrl = existing != null && existing.evidence == "synthetic-hls" && evidence == "hls-body"
            val effectiveUrl = if (keepMasterUrl) existing.url else url
            val merged = buildMergedVideo(
                existing = existing,
                url = effectiveUrl,
                streamType = streamType,
                source = source,
                evidence = pickStrongerEvidence(existing?.evidence, evidence),
                label = label ?: existing?.label ?: defaultLabel(effectiveUrl, streamType),
                isPlaying = existing?.isPlaying ?: false,
                currentTimeSec = existing?.currentTimeSec ?: 0.0,
                durationSec = existing?.durationSec ?: 0.0,
                width = existing?.width ?: 0,
                height = existing?.height ?: 0,
                headers = (existing?.headers ?: emptyMap()) + headers,
                syntheticPlaylistBody = syntheticPlaylistBody ?: existing?.syntheticPlaylistBody,
                lifecycle = current.mediaLifecycle,
            )
            val list = (current.videos.filterNot { it.id == merged.id } + merged)
                .sortedByDescending { it.score }
                .take(25)
            val activeId = current.activeVideoId?.takeIf { id -> list.any { it.id == id } }
                ?: list.firstOrNull()?.id
            current.copy(videos = list, activeVideoId = activeId)
        }
    }

    private fun upsertSubtitle(
        url: String,
        format: String,
        source: String,
        lang: String,
        label: String,
        isSelected: Boolean,
        isDefault: Boolean,
        inlineContent: String?,
        headers: Map<String, String>,
    ) {
        _state.update { current ->
            val id = "sub:$url"
            val existing = current.subtitles.firstOrNull { it.id == id }
            val merged = SubtitleTrack(
                id = id,
                url = url,
                format = format.ifBlank { existing?.format ?: "vtt" },
                source = source,
                lang = if (lang != "und") lang else (existing?.lang ?: "und"),
                label = if (label.isNotBlank() && label != "Subtitle") label else (existing?.label ?: label),
                isSelected = isSelected || (existing?.isSelected ?: false),
                isDefault = isDefault || (existing?.isDefault ?: false),
                inlineContent = inlineContent ?: existing?.inlineContent,
                headers = (existing?.headers ?: emptyMap()) + headers,
                updatedAtMs = System.currentTimeMillis(),
            )
            val whisperPinned = current.selectedSubtitleId == "sub:whisper://live" && url != "whisper://live"
            val effectiveSelected = isSelected && !whisperPinned && !current.subtitlesDisabledByUser
            val others = current.subtitles.filterNot { it.id == id }.map { if (effectiveSelected) it.copy(isSelected = false) else it }
            val updatedList = (listOf(merged.copy(isSelected = if (whisperPinned || current.subtitlesDisabledByUser) false else merged.isSelected)) + others)
                .sortedWith(compareByDescending<SubtitleTrack> { it.isSelected }.thenByDescending { it.isDefault })
            val selectedId = if (current.subtitlesDisabledByUser) null
            else if (whisperPinned) current.selectedSubtitleId
            else if (effectiveSelected) merged.id
            else current.selectedSubtitleId ?: if (merged.isDefault) merged.id else updatedList.firstOrNull()?.id
            current.copy(subtitles = updatedList, selectedSubtitleId = selectedId)
        }
    }

    private fun buildMergedVideo(
        existing: VideoStream?,
        url: String,
        streamType: String,
        source: String,
        evidence: String,
        label: String,
        isPlaying: Boolean,
        currentTimeSec: Double,
        durationSec: Double,
        width: Int,
        height: Int,
        headers: Map<String, String>,
        syntheticPlaylistBody: String?,
        lifecycle: Int,
    ): VideoStream {
        val base = VideoStream(
            id = existing?.id ?: "vid:$url",
            url = url,
            streamType = streamType,
            source = source,
            evidence = evidence,
            label = label,
            isPlaying = isPlaying,
            currentTimeSec = currentTimeSec,
            durationSec = durationSec,
            width = width,
            height = height,
            headers = headers,
            companionAudioUrl = existing?.companionAudioUrl ?: if (source == "yt-playback") latestCompanionAudioUrl else null,
            syntheticPlaylistBody = syntheticPlaylistBody,
            mediaLifecycle = existing?.mediaLifecycle ?: lifecycle,
            updatedAtMs = System.currentTimeMillis(),
        )
        return base.copy(score = computeScore(base, lifecycle))
    }

    private fun computeScore(v: VideoStream, currentLifecycle: Int): Int {
        val base = evidenceWeights[v.evidence] ?: 20
        val playingBonus = if (v.isPlaying) 80 else 0
        val adaptiveBonus = if (v.streamType == "hls" || v.streamType == "dash") 25 else 0
        val headerBonus = if (v.headers.isNotEmpty()) 10 else 0
        val lifecycleBonus = if (v.mediaLifecycle == currentLifecycle) 40 else 0
        val blobPenalty = if (v.isBlob) -40 else 0
        return base + playingBonus + adaptiveBonus + headerBonus + lifecycleBonus + blobPenalty
    }

    private fun pickStrongerEvidence(a: String?, b: String): String {
        val wa = evidenceWeights[a] ?: 0
        val wb = evidenceWeights[b] ?: 0
        return if (wb >= wa) b else (a ?: b)
    }

    private fun parseHeaders(obj: JSONObject?): Map<String, String> = MediaUrlHelpers.parseHeaders(obj)

    private fun guessStreamType(url: String): String = MediaUrlHelpers.guessStreamType(url)

    private fun defaultLabel(url: String, streamType: String): String = MediaUrlHelpers.defaultLabel(url, streamType)
}
