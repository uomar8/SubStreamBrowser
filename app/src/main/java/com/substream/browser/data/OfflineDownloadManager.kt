package com.substream.browser.data

import android.content.Context
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.SubtitleDisplayMode
import com.substream.browser.model.VideoStream
import com.substream.browser.subtitle.SubtitleExporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

data class OfflineDownloadItem(
    val id: String,
    val title: String,
    val videoPath: String,
    val subtitlePath: String? = null,
    val sizeBytes: Long = 0L,
    val progress: Float = 1f,
    val isDownloading: Boolean = false,
    val statusText: String = "Ready offline",
    val createdAtMs: Long = System.currentTimeMillis(),
)

/**
 * Downloads MP4/MKV or HLS (.m3u8) streams + translated .VTT subtitles for 100% offline viewing.
 * Automatically strips fake JPEG/PNG/GIF prefixes from obfuscated HLS segments so they save
 * as a single clean, playable MPEG-TS (.ts) file.
 */
class OfflineDownloadManager(
    context: Context,
    private val httpClient: OkHttpClient,
) {
    private val dir = File(context.applicationContext.filesDir, "offline_downloads")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()

    private val _downloads = MutableStateFlow<List<OfflineDownloadItem>>(emptyList())
    val downloads: StateFlow<List<OfflineDownloadItem>> = _downloads.asStateFlow()
    private val idSeq = java.util.concurrent.atomic.AtomicLong(0)
    private val activeUrls = java.util.concurrent.ConcurrentHashMap<String, String>()

    init {
        scope.launch { refreshFromDisk() }
    }

    fun refreshFromDisk() {
        if (!dir.exists()) dir.mkdirs()
        val activeIds = activeJobs.keys.toSet()
        dir.listFiles()?.filter { it.isFile && it.name.endsWith(".part") }?.forEach { pf ->
            val baseId = pf.name.removeSuffix(".part").substringBeforeLast('.')
            if (baseId !in activeIds) runCatching { pf.delete() }
        }
        val diskItems = dir.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in listOf("mp4", "ts", "mkv", "webm") }
            ?.sortedByDescending { it.lastModified() }
            ?.mapNotNull { vf ->
                val id = vf.nameWithoutExtension
                if (id in activeIds) return@mapNotNull null
                val subFile = File(dir, "$id.vtt").takeIf { it.exists() }
                OfflineDownloadItem(
                    id = id,
                    title = id.substringAfter('_', id).replace('_', ' '),
                    videoPath = vf.absolutePath,
                    subtitlePath = subFile?.absolutePath,
                    sizeBytes = vf.length(),
                    progress = 1f,
                    isDownloading = false,
                    statusText = if (subFile != null) "Offline · Video + Subtitles" else "Offline · Video only",
                    createdAtMs = vf.lastModified(),
                )
            }
            .orEmpty()

        val activeItems = _downloads.value.filter { it.id in activeIds }
        _downloads.value = activeItems + diskItems
    }

    fun startDownload(
        video: VideoStream,
        title: String,
        cues: List<SubtitleCue>,
        displayMode: SubtitleDisplayMode,
    ): String {
        activeUrls[video.url]?.let { existingId ->
            if (activeJobs[existingId]?.isActive == true) return existingId
        }
        val safeTitle = title.replace(Regex("[^A-Za-z0-9\\u0600-\\u06FF _-]"), "")
            .trim()
            .replace(Regex("\\s+"), "_")
            .take(40)
            .ifBlank { "Video" }
        val id = "${System.currentTimeMillis()}_${idSeq.incrementAndGet()}_$safeTitle"
        val isHls = video.streamType == "hls" || video.url.contains(".m3u8", ignoreCase = true)
        val ext = when {
            isHls -> "ts"
            video.streamType in listOf("mp4", "mkv", "webm") -> video.streamType
            else -> "mp4"
        }
        val outVideoFile = InputSecurityGuard.safeChildFile(dir, "$id.$ext", "video.$ext")
        val partVideoFile = File(outVideoFile.parentFile, "${outVideoFile.name}.part")
        val outSubFile = if (cues.isNotEmpty()) {
            InputSecurityGuard.safeChildFile(dir, "$id.vtt", "sub.vtt").also { f ->
                runCatching { f.writeText(SubtitleExporter.toVtt(cues, displayMode)) }
            }
        } else null

        val initial = OfflineDownloadItem(
            id = id,
            title = safeTitle.replace('_', ' '),
            videoPath = outVideoFile.absolutePath,
            subtitlePath = outSubFile?.absolutePath,
            progress = 0f,
            isDownloading = true,
            statusText = "Starting download...",
        )
        _downloads.update { listOf(initial) + it }
        activeUrls[video.url] = id

        lateinit var job: kotlinx.coroutines.Job
        job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                if (isHls) {
                    downloadHls(id, video, partVideoFile)
                } else {
                    downloadDirect(id, video, partVideoFile)
                }
                if (!partVideoFile.renameTo(outVideoFile)) {
                    partVideoFile.copyTo(outVideoFile, overwrite = true)
                    partVideoFile.delete()
                }
                updateItem(id) {
                    it.copy(
                        sizeBytes = outVideoFile.length(),
                        progress = 1f,
                        isDownloading = false,
                        statusText = if (outSubFile != null) "Offline · Video + Subtitles" else "Offline · Ready",
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                runCatching { partVideoFile.delete() }
                runCatching { outVideoFile.delete() }
                runCatching { outSubFile?.delete() }
                throw e
            } catch (e: Exception) {
                runCatching { partVideoFile.delete() }
                runCatching { outVideoFile.delete() }
                runCatching { outSubFile?.delete() }
                updateItem(id) {
                    it.copy(
                        subtitlePath = null,
                        sizeBytes = 0L,
                        progress = 0f,
                        isDownloading = false,
                        statusText = "Failed: ${e.message?.take(60) ?: "error"}",
                    )
                }
            } finally {
                activeJobs.remove(id, job)
                activeUrls.remove(video.url, id)
            }
        }
        activeJobs[id] = job
        job.start()
        return id
    }

    fun exportToPublicDownloads(context: Context, item: OfflineDownloadItem): Result<String> = runCatching {
        val srcVideo = File(item.videoPath)
        require(srcVideo.exists()) { "Video file missing" }
        val resolver = context.applicationContext.contentResolver
        val baseName = item.title.replace(Regex("[^A-Za-z0-9\\u0600-\\u06FF _-]"), "").trim().ifBlank { "SubStreamVideo" }
        val videoName = "$baseName.${srcVideo.extension.ifBlank { "mp4" }}"
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Downloads.DISPLAY_NAME, videoName)
                put(android.provider.MediaStore.Downloads.RELATIVE_PATH, "${android.os.Environment.DIRECTORY_DOWNLOADS}/SubStream")
            }
            val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Could not create public download")
            resolver.openOutputStream(uri)?.use { out -> srcVideo.inputStream().use { it.copyTo(out) } }
            item.subtitlePath?.let { File(it) }?.takeIf { it.exists() }?.let { subFile ->
                val subValues = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.DISPLAY_NAME, "$baseName.vtt")
                    put(android.provider.MediaStore.Downloads.RELATIVE_PATH, "${android.os.Environment.DIRECTORY_DOWNLOADS}/SubStream")
                }
                resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, subValues)?.let { subUri ->
                    resolver.openOutputStream(subUri)?.use { out -> subFile.inputStream().use { it.copyTo(out) } }
                }
            }
            "Downloads/SubStream/$videoName"
        } else {
            @Suppress("DEPRECATION")
            val pubDir = File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "SubStream").apply { mkdirs() }
            srcVideo.copyTo(File(pubDir, videoName), overwrite = true)
            item.subtitlePath?.let { File(it) }?.takeIf { it.exists() }?.copyTo(File(pubDir, "$baseName.vtt"), overwrite = true)
            "Downloads/SubStream/$videoName"
        }
    }

    fun cancelOrDelete(id: String) {
        activeJobs.remove(id)?.cancel()
        val item = _downloads.value.firstOrNull { it.id == id }
        com.substream.browser.model.AiTrace.log("OFFLINE_DL", "cancelOrDelete id=$id existed=${item != null}")
        _downloads.update { list -> list.filterNot { it.id == id } }
        if (item != null) {
            scope.launch {
                runCatching { File(item.videoPath).delete() }
                item.subtitlePath?.let { runCatching { File(it).delete() } }
            }
        }
    }

    private fun updateItem(id: String, transform: (OfflineDownloadItem) -> OfflineDownloadItem) {
        _downloads.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    private fun buildRequest(url: String, headers: Map<String, String>): Request {
        val b = Request.Builder().url(url).header("Accept", "*/*")
        headers.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) b.header(k, v)
        }
        return b.build()
    }

    private suspend fun downloadDirect(id: String, video: VideoStream, outFile: File) {
        val parallelOk = ParallelRangeDownloader.tryDownload(
            client = httpClient,
            url = video.url,
            destPart = outFile,
            headers = video.headers,
        ) { done, tot, mbps ->
            val prog = if (tot > 0L) (done.toFloat() / tot).coerceIn(0f, 0.99f) else 0f
            val mb = done / (1024.0 * 1024.0)
            updateItem(id) {
                it.copy(
                    sizeBytes = done,
                    progress = prog,
                    statusText = String.format(java.util.Locale.US, "Downloading %.1f MB (%.1f MB/s)...", mb, mbps),
                )
            }
        }
        if (parallelOk) return
        httpClient.newCall(buildRequest(video.url, video.headers)).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val body = resp.body ?: error("Empty body")
            val total = body.contentLength()
            var copied = 0L
            var lastUiMs = 0L
            body.byteStream().use { input ->
                FileOutputStream(outFile).use { output ->
                    val buf = ByteArray(65536)
                    while (kotlinx.coroutines.currentCoroutineContext().let { kotlinx.coroutines.Job::class; true }) {
                        if (!kotlinx.coroutines.currentCoroutineContext().let { ctx -> ctx[kotlinx.coroutines.Job]?.isActive != false }) {
                            throw kotlinx.coroutines.CancellationException()
                        }
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        copied += n
                        val now = System.currentTimeMillis()
                        if (now - lastUiMs > 350L) {
                            lastUiMs = now
                            val prog = if (total > 0L) (copied.toFloat() / total).coerceIn(0f, 0.99f) else 0f
                            val mb = copied / (1024.0 * 1024.0)
                            updateItem(id) {
                                it.copy(
                                    sizeBytes = copied,
                                    progress = prog,
                                    statusText = String.format(java.util.Locale.US, "Downloading %.1f MB...", mb),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun downloadHls(id: String, video: VideoStream, outFile: File) {
        var playlistUrl = video.url
        var playlistText = video.syntheticPlaylistBody?.takeIf { it.contains("#EXTM3U") }
            ?: fetchText(playlistUrl, video.headers)

        // If master playlist, pick highest-bandwidth variant
        if (playlistText.contains("#EXT-X-STREAM-INF:")) {
            val variantUrl = pickBestVariantUrl(playlistText, playlistUrl)
            if (variantUrl != null) {
                val origHost = runCatching { java.net.URI(video.url).host.orEmpty() }.getOrDefault("")
                val varHost = runCatching { java.net.URI(variantUrl).host.orEmpty() }.getOrDefault("")
                val variantHeaders = PlaybackHeaderPolicy.filterForRedirect(origHost, varHost, video.headers)
                playlistUrl = variantUrl
                playlistText = fetchText(playlistUrl, variantHeaders)
            }
        }

        val segmentUrls = playlistText.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { resolveRelative(playlistUrl, it) }

        if (segmentUrls.isEmpty()) error("No HLS segments found")

        var totalBytes = 0L
        FileOutputStream(outFile).use { output ->
            segmentUrls.forEachIndexed { idx, segUrl ->
                if (kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive == false) {
                    throw kotlinx.coroutines.CancellationException()
                }
                val plHost = runCatching { java.net.URI(playlistUrl).host.orEmpty() }.getOrDefault("")
                val segHost = runCatching { java.net.URI(segUrl).host.orEmpty() }.getOrDefault("")
                val segHeaders = PlaybackHeaderPolicy.filterForRedirect(plHost, segHost, video.headers)
                val segBytes = fetchBytes(segUrl, segHeaders)
                val tsOffset = findTsSyncStart(segBytes)
                val start = if (tsOffset in 0 until segBytes.size) tsOffset else 0
                output.write(segBytes, start, segBytes.size - start)
                totalBytes += (segBytes.size - start)
                if (idx % 3 == 0 || idx == segmentUrls.lastIndex) {
                    val prog = ((idx + 1).toFloat() / segmentUrls.size).coerceIn(0f, 0.99f)
                    val mb = totalBytes / (1024.0 * 1024.0)
                    updateItem(id) {
                        it.copy(
                            sizeBytes = totalBytes,
                            progress = prog,
                            statusText = String.format(
                                java.util.Locale.US,
                                "HLS %d/%d chunks (%.1f MB)",
                                idx + 1,
                                segmentUrls.size,
                                mb,
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun fetchText(url: String, headers: Map<String, String>): String {
        httpClient.newCall(buildRequest(url, headers)).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            return resp.body?.string().orEmpty()
        }
    }

    private fun fetchBytes(url: String, headers: Map<String, String>): ByteArray {
        httpClient.newCall(buildRequest(url, headers)).execute().use { resp ->
            if (!resp.isSuccessful) error("Chunk HTTP ${resp.code}")
            return resp.body?.bytes() ?: ByteArray(0)
        }
    }

    private fun pickBestVariantUrl(master: String, baseUrl: String): String? {
        val lines = master.lines().map { it.trim() }
        var bestBw = -1L
        var bestUrl: String? = null
        var pendingBw = 0L
        for (line in lines) {
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                val m = Regex("BANDWIDTH=(\\d+)").find(line)
                pendingBw = m?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
            } else if (line.isNotEmpty() && !line.startsWith("#") && pendingBw >= 0L) {
                val abs = resolveRelative(baseUrl, line)
                if (abs != null && pendingBw >= bestBw) {
                    bestBw = pendingBw
                    bestUrl = abs
                }
                pendingBw = -1L
            }
        }
        return bestUrl
    }

    private fun resolveRelative(base: String, rel: String): String? = runCatching {
        URI(base).resolve(rel).toString()
    }.getOrNull()

    private fun findTsSyncStart(bytes: ByteArray): Int {
        if (bytes.size < 4) return 0
        if (bytes[0] == 0x47.toByte()) return 0
        val maxScan = minOf(bytes.size - 188 * 3 - 1, 2 * 1024 * 1024)
        for (i in 1..maxScan) {
            if (bytes[i] == 0x47.toByte() &&
                bytes[i + 188] == 0x47.toByte() &&
                bytes[i + 376] == 0x47.toByte() &&
                bytes[i + 564] == 0x47.toByte()
            ) {
                return i
            }
        }
        return 0
    }
}
