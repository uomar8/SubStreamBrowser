package com.substream.browser.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.settings_pack
import java.io.File
import java.util.Locale

/**
 * Sequential-download BitTorrent & Magnet streaming manager powered by libtorrent4j.
 * Streams magnet links, .torrent URLs, and local .torrent files, prioritizes inside
 * subtitles first, and exposes all video + subtitle files inside the torrent.
 */
class TorrentStreamManager(
    context: Context,
    private val httpClient: OkHttpClient,
) {

    private val saveDir = File(context.applicationContext.filesDir, "torrent_streams").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val session = SessionManager()
    private val httpServer = TorrentHttpServer()
    @Volatile private var started = false
    @Volatile var stopSeedingOnComplete: Boolean = true
    @Volatile private var activeJob: kotlinx.coroutines.Job? = null
    @Volatile private var activeHandle: TorrentHandle? = null
    @Volatile private var activeSourceUri: String? = null
    @Volatile private var pendingSourceUri: String? = null
    @Volatile private var selectedVideoIndex: Int = -1
    @Volatile private var userSelectedVideo: Boolean = false
    @Volatile private var activeOnReady: ((TorrentReadyFile) -> Unit)? = null
    private val readyVideoUrls = java.util.concurrent.ConcurrentHashMap<Int, Pair<File, String>>()
    private val sessionGen = com.substream.browser.model.SessionGeneration()
    private val dirLock = Any()
    @Volatile private var listenerRegistered = false
    @Volatile private var activeDirId: String? = null

    private val _active = MutableStateFlow<TorrentSessionState?>(null)
    val active: StateFlow<TorrentSessionState?> = _active.asStateFlow()

    fun stopActiveSession(preserveDirId: String? = null, reason: String = "stop") {
        val prevGen = sessionGen.current()
        sessionGen.next()
        activeJob?.cancel()
        activeJob = null
        activeSourceUri = null
        selectedVideoIndex = -1
        userSelectedVideo = false
        activeOnReady = null
        readyVideoUrls.clear()
        val prevId = synchronized(dirLock) {
            val prev = _active.value?.id
            activeDirId = preserveDirId
            prev
        }
        val hadHandle = activeHandle != null
        // Consumer -> Producer order: wake/clear HTTP waiters before removing libtorrent handle
        httpServer.clear()
        activeHandle?.let { h -> runCatching { if (h.isValid) session.remove(h) } }
        activeHandle = null
        _active.value = null
        com.substream.browser.model.AiTrace.lastTorrentStatus = ""
        if (!prevId.isNullOrBlank() || hadHandle) {
            com.substream.browser.model.AiTrace.log("TORRENT_STOP", "gen=$prevGen reason=$reason")
        }
        if (!prevId.isNullOrBlank() && prevId != preserveDirId) {
            scope.launch {
                synchronized(dirLock) {
                    if (activeDirId == prevId || _active.value?.id == prevId) return@launch
                    runCatching { File(saveDir, prevId).deleteRecursively() }
                    runCatching { File(saveDir, "$prevId.torrent").delete() }
                }
            }
        }
    }

    fun selectVideoFile(fileIndex: Int) {
        val myGen = sessionGen.current()
        val h = activeHandle ?: return
        val ti = runCatching { h.torrentFile() }.getOrNull() ?: return
        val files = ti.files()
        if (fileIndex !in 0 until files.numFiles()) return
        val ext = files.filePath(fileIndex).substringAfterLast('.', "").lowercase(Locale.US)
        if (ext !in VIDEO_EXTS) return
        if (!sessionGen.isCurrent(myGen)) return
        selectedVideoIndex = fileIndex
        userSelectedVideo = true
        _active.update { cur -> cur?.copy(files = cur.files.map { f -> f.copy(isSelected = f.index == fileIndex) }) }
        scope.launch {
            for (i in 0 until files.numFiles()) {
                if (!sessionGen.isCurrent(myGen)) return@launch
                val fExt = files.filePath(i).substringAfterLast('.', "").lowercase(Locale.US)
                if (fExt in VIDEO_EXTS) {
                    runCatching { h.filePriority(i, if (i == fileIndex) Priority.TOP_PRIORITY else Priority.LOW) }
                }
            }
            if (sessionGen.isCurrent(myGen)) {
                Mp4HeaderInspector.pinHeadTailPieces(h, ti, fileIndex, files.fileSize(fileIndex))
            }
        }
        val cached = readyVideoUrls[fileIndex]
        if (cached != null && sessionGen.isCurrent(myGen)) {
            val (file, proxyUrl) = cached
            val title = files.filePath(fileIndex).substringAfterLast('/')
            activeOnReady?.invoke(
                TorrentReadyFile(file = file, title = title, isVideo = true, isPrimary = true, streamUrl = proxyUrl, videoCount = _active.value?.videoCount ?: 1, shouldAutoPlay = true),
            )
        }
    }

    private fun ensureStarted() {
        if (started) return
        synchronized(this) {
            if (started) return
            val sp = SettingsPack().apply {
                setBoolean(settings_pack.bool_types.enable_dht.swigValue(), true)
                setBoolean(settings_pack.bool_types.enable_lsd.swigValue(), true)
                setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), true)
                setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), true)
                setBoolean(settings_pack.bool_types.enable_outgoing_utp.swigValue(), true)
                setBoolean(settings_pack.bool_types.enable_incoming_utp.swigValue(), true)
            }
            if (!listenerRegistered) {
                session.addListener(object : org.libtorrent4j.AlertListener {
                    override fun types(): IntArray = intArrayOf(org.libtorrent4j.alerts.AlertType.PIECE_FINISHED.swig())
                    override fun alert(alert: org.libtorrent4j.alerts.Alert<*>?) {
                        val pa = alert as? org.libtorrent4j.alerts.PieceFinishedAlert ?: return
                        httpServer.notifyPieceFinished(pa.handle().infoHash().toHex(), pa.pieceIndex())
                    }
                })
                listenerRegistered = true
            }
            session.start(SessionParams(sp))
            started = true
        }
    }

    fun startMagnet(magnetUri: String, onFileReady: (TorrentReadyFile) -> Unit) {
        if (!magnetUri.startsWith("magnet:", ignoreCase = true)) return
        val rawBtih = magnetUri.substringAfter("btih:", "").substringBefore('&').trim()
        val id = if (InputSecurityGuard.isValidInfoHash(rawBtih)) rawBtih else System.currentTimeMillis().toString()
        stopActiveSession(preserveDirId = id)
        activeOnReady = onFileReady; activeSourceUri = pendingSourceUri
        val myGen = sessionGen.current()
        ensureStarted()
        val metaCache = InputSecurityGuard.safeChildFile(saveDir, "$id.torrent", "magnet.torrent")
        com.substream.browser.model.AiTrace.nextSessionId(); com.substream.browser.model.AiTrace.log("TORRENT_OPEN", "type=magnet gen=$myGen cached=${metaCache.exists()}")
        val statusMsg = if (metaCache.exists()) "Resuming cached torrent…" else "Connecting to trackers & DHT peers…"
        com.substream.browser.model.AiTrace.lastTorrentStatus = "magnet gen=$myGen: $statusMsg"
        _active.value = TorrentSessionState(
            id = id,
            title = "Magnet Stream",
            statusText = statusMsg,
        )

        activeJob = scope.launch {
            runCatching {
                val tiBytes = if (metaCache.exists() && metaCache.length() > 0L) {
                    metaCache.readBytes()
                } else {
                    val enriched = buildString {
                        append(magnetUri)
                        PUBLIC_BEST_TRACKERS.forEach { tr ->
                            val enc = java.net.URLEncoder.encode(tr, "UTF-8")
                            if (!magnetUri.contains(enc, ignoreCase = true)) append("&tr=").append(enc)
                        }
                    }
                    session.fetchMagnet(enriched, 45, saveDir)?.also { bytes ->
                        if (bytes.isNotEmpty()) runCatching { metaCache.writeBytes(bytes) }
                    }
                }
                if (sessionGen.current() != myGen) return@launch
                if (tiBytes == null || tiBytes.isEmpty()) error("Timed out fetching magnet metadata")
                val ti = TorrentInfo.bdecode(tiBytes)
                startTorrentInfo(id, ti, myGen, onFileReady)
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                if (sessionGen.current() == myGen) {
                    val errMsg = "Torrent error: ${err.message}"
                    com.substream.browser.model.AiTrace.lastTorrentStatus = errMsg
                    com.substream.browser.model.AiTrace.log("TORRENT_ERR", "magnet gen=$myGen ${err.javaClass.simpleName}: ${err.message?.take(100)}")
                    _active.update { it?.copy(statusText = errMsg) }
                }
            }
        }
    }

    fun startTorrentUrl(
        torrentUrl: String,
        headers: Map<String, String> = emptyMap(),
        onFileReady: (TorrentReadyFile) -> Unit,
    ) {
        val id = torrentUrl.hashCode().toUInt().toString(16)
        stopActiveSession(preserveDirId = id)
        activeOnReady = onFileReady; activeSourceUri = pendingSourceUri
        val myGen = sessionGen.current()
        ensureStarted()
        val metaCache = File(saveDir, "$id.torrent")
        com.substream.browser.model.AiTrace.nextSessionId(); com.substream.browser.model.AiTrace.log("TORRENT_OPEN", "type=url gen=$myGen cached=${metaCache.exists()}")
        _active.value = TorrentSessionState(
            id = id,
            title = "Torrent Download",
            statusText = if (metaCache.exists()) "Resuming cached torrent…" else "Downloading .torrent metadata…",
        )

        activeJob = scope.launch {
            runCatching {
                val bytes = if (metaCache.exists() && metaCache.length() > 0L) {
                    metaCache.readBytes()
                } else {
                    val req = Request.Builder().url(torrentUrl).apply {
                        var hasUa = false
                        headers.forEach { (k, v) ->
                            if (k.isNotBlank() && v.isNotBlank()) {
                                if (k.equals("User-Agent", ignoreCase = true)) hasUa = true
                                header(k, v)
                            }
                        }
                        if (!hasUa) header("User-Agent", "Mozilla/5.0 (Android 15; Mobile) SubStreamBrowser/2.2")
                    }.build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        resp.body?.bytes() ?: error("Empty .torrent file")
                    }.also { downloaded ->
                        if (downloaded.isNotEmpty()) runCatching { metaCache.writeBytes(downloaded) }
                    }
                }
                if (sessionGen.current() != myGen) return@launch
                val ti = TorrentInfo.bdecode(bytes)
                startTorrentInfo(id, ti, myGen, onFileReady)
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                if (sessionGen.current() == myGen) {
                    com.substream.browser.model.AiTrace.log("TORRENT_ERR", "url gen=$myGen ${err.javaClass.simpleName}: ${err.message?.take(100)}")
                    _active.update { it?.copy(statusText = "Torrent error: ${err.message}") }
                }
            }
        }
    }

    fun startTorrentBytes(
        bytes: ByteArray,
        fallbackTitle: String = "Torrent Stream",
        onFileReady: (TorrentReadyFile) -> Unit,
    ) {
        val ti = runCatching { TorrentInfo.bdecode(bytes) }.getOrNull()
        val id = ti?.infoHash()?.toHex() ?: System.currentTimeMillis().toString()
        stopActiveSession(preserveDirId = id)
        activeOnReady = onFileReady; activeSourceUri = pendingSourceUri
        val myGen = sessionGen.current()
        ensureStarted()
        com.substream.browser.model.AiTrace.nextSessionId(); com.substream.browser.model.AiTrace.log("TORRENT_OPEN", "type=file gen=$myGen bytes=${bytes.size}")
        _active.value = TorrentSessionState(id = id, title = fallbackTitle, statusText = "Loading .torrent metadata…")

        activeJob = scope.launch {
            runCatching {
                val info = ti ?: TorrentInfo.bdecode(bytes)
                if (sessionGen.current() != myGen) return@launch
                startTorrentInfo(id, info, myGen, onFileReady)
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                if (sessionGen.current() == myGen) {
                    com.substream.browser.model.AiTrace.log("TORRENT_ERR", "file gen=$myGen ${err.javaClass.simpleName}: ${err.message?.take(100)}")
                    _active.update { it?.copy(statusText = "Torrent error: ${err.message}") }
                }
            }
        }
    }

    private suspend fun startTorrentInfo(
        id: String,
        ti: TorrentInfo,
        myGen: Long,
        onFileReady: (TorrentReadyFile) -> Unit,
    ) {
        if (sessionGen.current() != myGen) return
        com.substream.browser.model.AiTrace.log("TORRENT_META", "gen=$myGen files=${ti.numFiles()} pieces=${ti.numPieces()} size=${ti.totalSize() / (1024L * 1024L)}MB")
        val torrentDir = File(saveDir, id).apply { mkdirs() }
        val existing = session.find(ti.infoHash())
        if (existing != null && existing.isValid) {
            runCatching { existing.resume() }
        } else {
            session.download(ti, torrentDir)
        }
        val handle = session.find(ti.infoHash()) ?: error("Torrent handle unavailable")
        if (sessionGen.current() != myGen) {
            runCatching { handle.pause() }
            return
        }
        activeHandle = handle
        if (!ti.isPrivate) {
            PUBLIC_BEST_TRACKERS.forEach { trackerUrl ->
                runCatching { handle.addTracker(org.libtorrent4j.AnnounceEntry(trackerUrl)) }
            }
        }
        handle.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)
        // Prioritize all inside subtitle files AND head/tail pieces of video files (for MP4 moov / WebM cues)
        val files = ti.files()
        for (i in 0 until files.numFiles()) {
            val ext = files.filePath(i).substringAfterLast('.', "").lowercase(Locale.US)
            if (ext in SUBTITLE_EXTS) {
                runCatching { handle.filePriority(i, Priority.TOP_PRIORITY) }
            } else if (ext in VIDEO_EXTS) {
                Mp4HeaderInspector.pinHeadTailPieces(handle, ti, i, files.fileSize(i))
            }
        }
        monitorHandle(id, ti.name(), torrentDir, handle, myGen, onFileReady)
    }

    private suspend fun monitorHandle(
        id: String,
        name: String,
        torrentDir: File,
        handle: TorrentHandle,
        myGen: Long,
        onFileReady: (TorrentReadyFile) -> Unit,
    ) {
        val notifiedPaths = mutableSetOf<String>()
        var waitLogged = false
        while (sessionGen.current() == myGen && kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive == true && handle.isValid) {
            val st = handle.status()
            val progress = st.progress()
            val rateKb = st.downloadPayloadRate() / 1024
            val peers = st.numPeers()
            val ti = handle.torrentFile()
            var primaryFile: File? = null
            var primaryReady = false
            var primaryHeadReady = false
            var primaryTailReady = false
            var primaryBufProgress = if (st.isFinished) 1f else 0f
            var primaryDoneMb = 0L
            var primaryThreshMb = 8L
            var videoCount = 0
            val fileEntries = mutableListOf<TorrentFileEntry>()
            if (ti != null) {
                val files = ti.files()
                val fileProg = runCatching { handle.fileProgress() }.getOrNull()
                var largestIdx = -1
                var bestSize = 0L
                for (i in 0 until files.numFiles()) {
                    val rel = files.filePath(i)
                    safeTorrentChild(torrentDir, rel) ?: continue
                    val ext = rel.substringAfterLast('.', "").lowercase(Locale.US)
                    val sz = files.fileSize(i)
                    if (ext in VIDEO_EXTS) {
                        videoCount++
                        if (sz > bestSize) {
                            bestSize = sz
                            largestIdx = i
                        }
                    }
                }
                val selIdx = selectedVideoIndex
                val primaryIdx = if (selIdx in 0 until files.numFiles()) selIdx else largestIdx
                if (primaryIdx >= 0) {
                    if (selectedVideoIndex < 0) selectedVideoIndex = primaryIdx
                    primaryFile = safeTorrentChild(torrentDir, files.filePath(primaryIdx))
                }
                if (primaryIdx == -1 && !waitLogged) {
                    waitLogged = true
                    runCatching { handle.pause() }
                    com.substream.browser.model.AiTrace.log("TORRENT_NO_VIDEO", "gen=$myGen files=${files.numFiles()}")
                }
                for (i in 0 until files.numFiles()) {
                    if (sessionGen.current() != myGen) return
                    val rel = files.filePath(i)
                    val file = safeTorrentChild(torrentDir, rel) ?: continue
                    val ext = rel.substringAfterLast('.', "").lowercase(Locale.US)
                    val sz = files.fileSize(i)
                    val doneBytes = fileProg?.getOrNull(i) ?: 0L
                    val displayName = rel.substringAfterLast('/')
                    if (ext in VIDEO_EXTS || ext in SUBTITLE_EXTS) {
                        fileEntries += TorrentFileEntry(
                            index = i,
                            name = displayName,
                            sizeBytes = sz,
                            doneBytes = doneBytes,
                            isVideo = ext in VIDEO_EXTS,
                            isSubtitle = ext in SUBTITLE_EXTS,
                            isSelected = i == primaryIdx,
                            isReady = readyVideoUrls.containsKey(i) || (ext in SUBTITLE_EXTS && sz > 0L && doneBytes >= sz),
                        )
                    }
                    if (ext in VIDEO_EXTS && file.exists()) {
                        val isPrimary = i == primaryIdx
                        val headPiece = runCatching { ti.mapFile(i, 0L, 1).piece() }.getOrNull()
                        val tailPiece = runCatching { ti.mapFile(i, maxOf(0L, sz - 1024L), 1).piece() }.getOrNull()
                        val headReady = if (headPiece == null) true else runCatching { handle.havePiece(headPiece) }.getOrDefault(false).also {
                            if (!it) runCatching { handle.piecePriority(headPiece, Priority.TOP_PRIORITY); handle.setPieceDeadline(headPiece, 0) }
                        }
                        val cr = if (!headReady) ContainerReadiness(ready = false) else Mp4HeaderInspector.checkContainerReady(
                            file = file,
                            fileIndex = i,
                            fileSize = sz,
                            ext = ext,
                            headPiece = headPiece,
                            tailPiece = tailPiece,
                            handle = handle,
                            ti = ti,
                        )
                        val containerReady = cr.ready
                        val threshold = if (cr.durationSec > 0.0) {
                            minOf(sz, ((sz.toDouble() / cr.durationSec).toLong() * 3L).coerceIn(2_000_000L, 12_000_000L))
                        } else {
                            minOf(sz, 3_000_000L)
                        }
                        val tailReady = if (tailPiece == null) true else runCatching { handle.havePiece(tailPiece) }.getOrDefault(false)
                        val bytesReady = doneBytes >= threshold.coerceAtLeast(1L)
                        if (isPrimary) {
                            if (bytesReady && !containerReady && !waitLogged) {
                                waitLogged = true
                                com.substream.browser.model.AiTrace.log("TORRENT_WAIT", "gen=$myGen bytes=${doneBytes / (1024L * 1024L)}MB head=$headReady container=$containerReady tail=$tailReady")
                            }
                            primaryHeadReady = headReady
                            primaryTailReady = containerReady
                        }
                        val videoBuffered = st.isFinished || (bytesReady && headReady && containerReady)
                        if (isPrimary) {
                            primaryReady = videoBuffered
                            primaryDoneMb = doneBytes / (1024L * 1024L)
                            primaryThreshMb = maxOf(1L, threshold / (1024L * 1024L))
                            primaryBufProgress = if (videoBuffered) 1f else (doneBytes.toFloat() / threshold.coerceAtLeast(1L).toFloat()).coerceIn(0f, 0.99f)
                        }
                        if (videoBuffered && notifiedPaths.add(file.absolutePath)) {
                            com.substream.browser.model.AiTrace.log("TORRENT_READY", "primary=$isPrimary count=$videoCount bytes=${doneBytes / (1024L * 1024L)}MB head=$headReady tail=$tailReady")
                            val mime = when (ext) { "mkv" -> "video/x-matroska"; "webm" -> "video/webm"; else -> "video/mp4" }
                            if (sessionGen.current() != myGen) return
                            val entryKey = "${id}_$i"
                            val httpEntry = TorrentHttpServer.Entry(file, i, sz, handle, ti, mime)
                            val proxyUrl = runCatching { httpServer.register(entryKey, httpEntry) }.getOrNull()
                            if (sessionGen.current() != myGen) {
                                httpServer.unregisterIfMatch(entryKey, httpEntry)
                                return
                            }
                            if (proxyUrl != null) readyVideoUrls[i] = file to proxyUrl
                            onFileReady(
                                TorrentReadyFile(
                                    file = file,
                                    title = displayName,
                                    isVideo = true,
                                    isPrimary = isPrimary,
                                    streamUrl = proxyUrl,
                                    videoCount = videoCount,
                                    shouldAutoPlay = isPrimary && (videoCount <= 1 || userSelectedVideo),
                                ),
                            )
                        }
                    } else if (ext in SUBTITLE_EXTS && file.exists() && sz > 0L && doneBytes >= sz) {
                        if (notifiedPaths.add(file.absolutePath)) {
                            if (sessionGen.current() != myGen) return
                            onFileReady(
                                TorrentReadyFile(
                                    file = file,
                                    title = displayName,
                                    isVideo = false,
                                    lang = inferSubLang(displayName),
                                    format = ext,
                                ),
                            )
                        }
                    }
                }
            }
            if (sessionGen.current() != myGen) return
            if (st.isFinished && stopSeedingOnComplete) {
                handle.pause()
            }
            val statusLine = when {
                ti != null && primaryFile == null -> "No video file in torrent (${ti.numFiles()} files)"
                videoCount > 1 && !userSelectedVideo -> "$videoCount videos in torrent — pick one below · $rateKb KB/s · $peers peers"
                st.isFinished -> "Complete · 100%"
                primaryReady -> "Starting playback… · $rateKb KB/s · $peers peers"
                else -> "Buffering ${(primaryBufProgress * 100).toInt()}% ($primaryDoneMb/$primaryThreshMb MB) · $rateKb KB/s · $peers peers"
            }
            if (com.substream.browser.model.AiTrace.debugEnabled) {
                com.substream.browser.model.AiTrace.lastTorrentStatus =
                    "ready=$primaryReady · count=$videoCount · prog=${(progress * 100).toInt()}% · buf=${(primaryBufProgress * 100).toInt()}% (${primaryDoneMb}/${primaryThreshMb}MB, head=$primaryHeadReady, tail=$primaryTailReady) · rate=${rateKb}KB/s · peers=$peers"
            }
            _active.value = TorrentSessionState(
                id = id,
                title = name,
                progress = progress,
                bufferProgress = primaryBufProgress,
                downloadRateKb = rateKb,
                numPeers = peers,
                videoFilePath = primaryFile?.absolutePath,
                statusText = statusLine,
                isReadyToPlay = primaryReady,
                sourceUri = activeSourceUri.orEmpty(),
                videoCount = videoCount,
                files = fileEntries.sortedWith(compareByDescending<TorrentFileEntry> { it.isVideo }.thenBy { it.name.lowercase(Locale.US) }),
            )
            if (st.isFinished) break
            delay(1000L)
        }
    }

    fun openStream(
        uriOrMagnet: String,
        contentResolver: android.content.ContentResolver,
        repository: MediaSessionRepository,
        onPrimaryReady: (() -> Unit)? = null,
        onToast: (String) -> Unit,
    ) {
        if (activeSourceUri == uriOrMagnet && _active.value != null) {
            val cur = _active.value
            if (cur?.isReadyToPlay == true && (cur.videoCount <= 1 || userSelectedVideo)) onPrimaryReady?.invoke()
            else if ((cur?.videoCount ?: 0) > 1) onToast("Pick a video from the torrent below")
            else onToast("Already buffering…")
            return
        }
        val localBytes = if (!uriOrMagnet.startsWith("magnet:", ignoreCase = true) &&
            !uriOrMagnet.startsWith("http://", ignoreCase = true) &&
            !uriOrMagnet.startsWith("https://", ignoreCase = true)
        ) {
            val bytes = runCatching { contentResolver.openInputStream(android.net.Uri.parse(uriOrMagnet))?.use { it.readBytes() } }.getOrNull()
            if (bytes == null || bytes.isEmpty()) {
                onToast("Could not read .torrent file")
                return
            }
            bytes
        } else null
        repository.clearTorrentPlaybackMedia()
        val onReady: (TorrentReadyFile) -> Unit = { ready ->
            if (ready.isVideo) {
                val activate = ready.shouldAutoPlay || ready.videoCount <= 1
                com.substream.browser.model.AiTrace.log("LINK_TORRENT_TO_REPO", "video primary=${ready.isPrimary} count=${ready.videoCount} auto=${ready.shouldAutoPlay} ext=${ready.file.extension.ifBlank { "mp4" }} proxy=${ready.streamUrl != null}")
                repository.addManualVideo(
                    url = ready.streamUrl ?: "file://${ready.file.absolutePath}",
                    label = ready.title,
                    streamType = ready.file.extension.ifBlank { "mp4" },
                    makeActive = activate,
                )
                if (ready.shouldAutoPlay) {
                    onToast("Torrent video ready: ${ready.title}")
                    onPrimaryReady?.invoke()
                } else if (ready.isPrimary && ready.videoCount > 1) {
                    onToast("Found ${ready.videoCount} videos — pick one in Picker")
                }
            } else {
                runCatching {
                    val decoded = com.substream.browser.subtitle.SubtitleCharsetDecoder.decodeBytes(ready.file.readBytes())
                    com.substream.browser.model.AiTrace.log("LINK_TORRENT_TO_REPO", "sub fmt=${ready.format} lang=${ready.lang} chars=${decoded.length}")
                    repository.addLocalSubtitle(ready.title, ready.format, decoded, lang = ready.lang, autoSelect = false, source = "torrent-sub")
                }.onFailure { err ->
                    com.substream.browser.model.AiTrace.log("LINK_TORRENT_SUB_ERR", "${err.javaClass.simpleName}: ${err.message?.take(80)}")
                }
            }
        }
        onToast("Starting torrent stream…")
        pendingSourceUri = uriOrMagnet
        when {
            uriOrMagnet.startsWith("magnet:", ignoreCase = true) -> startMagnet(uriOrMagnet, onReady)
            uriOrMagnet.startsWith("http://", ignoreCase = true) || uriOrMagnet.startsWith("https://", ignoreCase = true) ->
                startTorrentUrl(uriOrMagnet, emptyMap(), onReady)
            localBytes != null -> startTorrentBytes(localBytes, "Local Torrent", onReady)
        }
        pendingSourceUri = null
        _active.update { it?.copy(sourceUri = uriOrMagnet) }
    }

    fun stopAll() {
        stopActiveSession()
        httpServer.close()
        synchronized(this) {
            runCatching { if (started) session.stop() }
            started = false
        }
        _active.value = null
    }

    companion object {
        private val VIDEO_EXTS get() = TorrentStreamHelpers.VIDEO_EXTS
        private val SUBTITLE_EXTS get() = TorrentStreamHelpers.SUBTITLE_EXTS
        private val PUBLIC_BEST_TRACKERS get() = TorrentStreamHelpers.PUBLIC_BEST_TRACKERS
        private fun safeTorrentChild(baseDir: File, rel: String): File? = TorrentStreamHelpers.safeTorrentChild(baseDir, rel)
        private fun inferSubLang(name: String): String = TorrentStreamHelpers.inferSubLang(name)
    }
}
