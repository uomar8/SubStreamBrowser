package com.substream.browser.player

import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.SubtitleDisplayMode
import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Lightweight CORS-enabled LAN HTTP server exporting active original/translated subtitle cues
 * as WebVTT (Google Cast, with U+200F RLM on Arabic lines) and SRT (DLNA, with UTF-8 BOM +
 * U+202B/U+202C RLE/PDF on Arabic lines).
 */
class LanSubtitleServer : Closeable {
    private val gen = AtomicInteger(0)
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var workerPool: java.util.concurrent.ThreadPoolExecutor? = null
    @Volatile private var vttBytes: ByteArray = EMPTY_VTT
    @Volatile private var srtBytes: ByteArray = EMPTY_SRT
    @Volatile private var currentPort: Int = 0

    data class PublishedTracks(val vttUrl: String, val srtUrl: String)

    @Synchronized
    fun publish(cues: List<SubtitleCue>, displayMode: SubtitleDisplayMode): String? =
        publishBoth(cues, displayMode)?.vttUrl

    @Synchronized
    fun publishBoth(cues: List<SubtitleCue>, displayMode: SubtitleDisplayMode): PublishedTracks? {
        if (cues.isEmpty()) return null
        val lanIp = findLanIpv4() ?: run {
            com.substream.browser.model.AiTrace.log("CAST_SUB_SKIP", "reason=no_lan_ipv4")
            return null
        }
        vttBytes = exportCuesToWebVtt(cues, displayMode).toByteArray(Charsets.UTF_8)
        srtBytes = exportCuesToSrt(cues, displayMode).toByteArray(Charsets.UTF_8)
        ensureStartedLocked()
        val port = currentPort
        if (port <= 0) return null
        val id = gen.incrementAndGet()
        return PublishedTracks(
            vttUrl = "http://$lanIp:$port/media/sub_$id.vtt",
            srtUrl = "http://$lanIp:$port/media/sub_$id.srt",
        )
    }

    private fun ensureStartedLocked() {
        val existing = serverSocket
        if (running.get() && existing != null && !existing.isClosed) return
        val server = ServerSocket(0)
        serverSocket = server
        val pool = java.util.concurrent.ThreadPoolExecutor(
            1, 6, 30L, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue(),
        )
        workerPool = pool
        currentPort = server.localPort
        running.set(true)
        thread(name = "SubStreamCastSub", isDaemon = true) {
            while (running.get() && !server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                try {
                    pool.execute {
                        client.use { sock ->
                            runCatching {
                                sock.soTimeout = 5_000
                                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                                val reqLine = reader.readLine() ?: return@runCatching
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                }
                                val parts = reqLine.split(' ')
                                val method = parts.getOrNull(0)?.uppercase(Locale.US).orEmpty()
                                val path = parts.getOrNull(1)?.substringBefore('?').orEmpty()
                                val out = sock.getOutputStream()
                                val cors = "Access-Control-Allow-Origin: *\r\n" +
                                    "Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n" +
                                    "Access-Control-Allow-Headers: Content-Type, Accept-Encoding, Range\r\n" +
                                    "Cache-Control: no-store\r\n"
                                if (method == "OPTIONS") {
                                    out.write("HTTP/1.1 204 No Content\r\n${cors}Content-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                                    com.substream.browser.model.AiTrace.log("CAST_SUB_HTTP", "OPTIONS 204")
                                } else {
                                    val isSrt = path.endsWith(".srt", ignoreCase = true)
                                    val body = if (isSrt) srtBytes else vttBytes
                                    val ct = if (isSrt) "text/srt; charset=utf-8" else "text/vtt; charset=utf-8"
                                    val hdr = "HTTP/1.1 200 OK\r\n" +
                                        "Content-Type: $ct\r\n" +
                                        "Content-Length: ${body.size}\r\n" +
                                        cors +
                                        "Connection: close\r\n\r\n"
                                    out.write(hdr.toByteArray())
                                    if (method != "HEAD") out.write(body)
                                    com.substream.browser.model.AiTrace.log("CAST_SUB_HTTP", "$method ${if (isSrt) "srt" else "vtt"} bytes=${body.size}")
                                }
                                out.flush()
                            }
                        }
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    runCatching { client.close() }
                }
            }
        }
    }

    @Synchronized
    override fun close() {
        running.set(false)
        currentPort = 0
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { workerPool?.shutdownNow() }
        workerPool = null
    }

    companion object {
        private val EMPTY_VTT = "WEBVTT\n\n".toByteArray(Charsets.UTF_8)
        private val EMPTY_SRT = "\uFEFF".toByteArray(Charsets.UTF_8)

        fun findLanIpv4(): String? = runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .sortedByDescending { it.name.startsWith("wlan", true) || it.name.startsWith("eth", true) }
            ifaces.flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
                ?.hostAddress
        }.getOrNull()

        fun containsArabic(text: String): Boolean =
            text.any { it in '\u0600'..'\u06FF' || it in '\u0750'..'\u077F' || it in '\u08A0'..'\u08FF' }

        private fun formatCueText(cue: SubtitleCue, displayMode: SubtitleDisplayMode): String = when (displayMode) {
            SubtitleDisplayMode.TRANSLATED_ONLY -> cue.translatedText?.takeIf { it.isNotBlank() } ?: cue.text
            SubtitleDisplayMode.ORIGINAL_ONLY -> cue.text
            SubtitleDisplayMode.DUAL -> {
                val tr = cue.translatedText?.takeIf { it.isNotBlank() }
                if (tr != null && tr != cue.text) "${cue.text}\n$tr" else cue.text
            }
            SubtitleDisplayMode.OFF -> ""
        }.trim()

        /** WebVTT for Google Cast: clean WEBVTT header (no BOM) + U+200F RLM on Arabic lines. */
        fun exportCuesToWebVtt(cues: List<SubtitleCue>, displayMode: SubtitleDisplayMode): String {
            val sb = StringBuilder(cues.size * 64 + 16)
            sb.append("WEBVTT\n\n")
            cues.forEachIndexed { idx, cue ->
                val raw = formatCueText(cue, displayMode)
                if (raw.isNotEmpty() && cue.endMs > cue.startMs) {
                    val bidi = raw.lineSequence().joinToString("\n") { line ->
                        if (containsArabic(line) && !line.startsWith('\u200F')) "\u200F$line" else line
                    }
                    sb.append(idx + 1).append('\n')
                    sb.append(fmtTime(cue.startMs, '.')).append(" --> ").append(fmtTime(cue.endMs, '.')).append('\n')
                    sb.append(bidi).append("\n\n")
                }
            }
            return sb.toString()
        }

        /** SRT for DLNA Smart TVs: UTF-8 BOM + U+202B (RLE) ... U+202C (PDF) on Arabic lines. */
        fun exportCuesToSrt(cues: List<SubtitleCue>, displayMode: SubtitleDisplayMode): String {
            val sb = StringBuilder(cues.size * 64 + 16)
            sb.append('\uFEFF')
            var num = 0
            cues.forEach { cue ->
                val raw = formatCueText(cue, displayMode)
                if (raw.isNotEmpty() && cue.endMs > cue.startMs) {
                    num++
                    val bidi = raw.lineSequence().joinToString("\n") { line ->
                        if (containsArabic(line) && !line.startsWith('\u202B')) "\u202B$line\u202C" else line
                    }
                    sb.append(num).append('\n')
                    sb.append(fmtTime(cue.startMs, ',')).append(" --> ").append(fmtTime(cue.endMs, ',')).append('\n')
                    sb.append(bidi).append("\n\n")
                }
            }
            return sb.toString()
        }

        private fun fmtTime(ms: Long, sep: Char): String {
            val total = ms.coerceAtLeast(0L)
            val h = total / 3_600_000L
            val m = (total % 3_600_000L) / 60_000L
            val s = (total % 60_000L) / 1_000L
            val milli = total % 1_000L
            return String.format(Locale.US, "%02d:%02d:%02d%c%03d", h, m, s, sep, milli)
        }
    }
}
