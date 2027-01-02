package com.substream.browser.data

import org.libtorrent4j.Priority
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * Localhost HTTP/1.1 Range server for actively-downloading libtorrent files.
 * Combines LibreTorrent's 416/ETag/DLNA headers with Torream's 20-piece forward
 * priority window and 503 Retry-After response so ExoPlayer seeks & retries cleanly.
 */
internal class TorrentHttpServer {

    companion object {
        private const val PIECE_PRIORITY_WINDOW = 32
        private const val PIECE_WAIT_TIMEOUT_MS = 25_000L
    }

    data class Entry(
        val file: File,
        val fileIndex: Int,
        val totalSize: Long,
        val handle: TorrentHandle,
        val torrentInfo: TorrentInfo,
        val mimeType: String,
    ) {
        val infoHashHex: String = runCatching { torrentInfo.infoHash().toHex() }.getOrDefault("")
        val pieceWaiters = ConcurrentHashMap<Int, CopyOnWriteArrayList<CompletableFuture<Boolean>>>()
    }

    private val entries = ConcurrentHashMap<String, Entry>()
    private val loggedOpenKeys = ConcurrentHashMap.newKeySet<String>()
    private val activeSockets = ConcurrentHashMap.newKeySet<Socket>()
    private var pool = newPool()
    private val authToken: String = ByteArray(16).let { b ->
        java.security.SecureRandom().nextBytes(b)
        b.joinToString("") { "%02x".format(it) }
    }
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var port: Int = 0

    private fun newPool() = java.util.concurrent.ThreadPoolExecutor(
        2, 12, 30L, TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue(),
    )

    @Synchronized
    fun ensureStarted(): Int {
        if (port > 0 && serverSocket?.isClosed == false) return port
        if (pool.isShutdown) pool = newPool()
        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        serverSocket = ss
        port = ss.localPort
        try {
            pool.execute {
                while (!ss.isClosed) {
                    val sock = runCatching { ss.accept() }.getOrNull() ?: break
                    try {
                        activeSockets.add(sock)
                        pool.execute {
                            try {
                                runCatching { handleClient(sock) }
                            } finally {
                                activeSockets.remove(sock)
                            }
                        }
                    } catch (_: java.util.concurrent.RejectedExecutionException) {
                        activeSockets.remove(sock)
                        runCatching {
                            sock.getOutputStream().write("HTTP/1.1 503 Service Unavailable\r\nRetry-After: 1\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            sock.close()
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            runCatching { ss.close() }
            serverSocket = null
            port = 0
            throw t
        }
        return port
    }

    fun register(key: String, entry: Entry): String {
        val p = ensureStarted()
        entries[key] = entry
        val ext = entry.file.extension.ifBlank { "mp4" }
        return "http://127.0.0.1:$p/$key.$ext?t=$authToken"
    }

    fun notifyPieceFinished(infoHashHex: String, pieceIndex: Int) {
        entries.values.forEach { entry ->
            if (entry.infoHashHex.equals(infoHashHex, ignoreCase = true)) {
                entry.pieceWaiters.remove(pieceIndex)?.forEach { it.complete(true) }
            }
        }
    }

    fun unregisterIfMatch(key: String, entry: Entry) {
        if (entries.remove(key, entry)) {
            loggedOpenKeys.remove(key)
            com.substream.browser.model.AiTrace.recordEvent("PRX", "HTTP_UNREGISTER", kv = "key=$key")
            entry.pieceWaiters.values.forEach { list -> list.forEach { it.complete(false) } }
            entry.pieceWaiters.clear()
        }
    }

    fun clear() {
        entries.values.forEach { entry ->
            entry.pieceWaiters.values.forEach { list -> list.forEach { it.complete(false) } }
            entry.pieceWaiters.clear()
        }
        entries.clear()
        loggedOpenKeys.clear()
    }

    @Synchronized
    fun close() {
        clear()
        activeSockets.toList().forEach { runCatching { it.close() } }
        activeSockets.clear()
        runCatching { serverSocket?.close() }
        serverSocket = null
        port = 0
        runCatching { pool.shutdownNow() }
    }

    private fun handleClient(sock: Socket) {
        sock.use { s ->
            s.soTimeout = 30_000
            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
            val reqLine = reader.readLine() ?: return
            val parts = reqLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val rawPath = parts[1].trimStart('/')
            val queryStr = rawPath.substringAfter('?', "")
            val queryToken = queryStr.split('&').firstOrNull { it.startsWith("t=") }?.substringAfter("t=")
            val pathKey = rawPath.substringBefore('?').substringBeforeLast('.')
            var rangeHeader: String? = null
            var headerToken: String? = null
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Range:", ignoreCase = true)) {
                    rangeHeader = line.substringAfter(':').trim()
                } else if (line.startsWith("X-SubStream-Token:", ignoreCase = true)) {
                    headerToken = line.substringAfter(':').trim()
                }
            }
            val out = s.getOutputStream()
            if (queryToken != authToken && headerToken != authToken) {
                out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            val entry = entries[pathKey]
            if (entry == null || entry.totalSize <= 0L) {
                com.substream.browser.model.AiTrace.log("TORRENT_HTTP_ERR", "404 key=$pathKey missing=${entry == null}")
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            val total = entry.totalSize
            val parsedRange = HttpRangeParser.parseByteRange(rangeHeader, total)
            if (parsedRange is RangeParseResult.Unsatisfiable) {
                com.substream.browser.model.AiTrace.log("TORRENT_HTTP_ERR", "416 key=$pathKey range=$rangeHeader total=$total")
                out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$total\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                return
            }
            val start = if (parsedRange is RangeParseResult.Valid) parsedRange.start else 0L
            val end = if (parsedRange is RangeParseResult.Valid) parsedRange.endInclusive else total - 1L
            val isPartial = parsedRange is RangeParseResult.Valid
            // Wait for the initial requested piece BEFORE sending HTTP headers; return 503 Retry-After on timeout
            if (method != "HEAD" && !waitForPiece(pathKey, entry, start, min(65536L, end - start + 1L).toInt())) {
                com.substream.browser.model.AiTrace.log("TORRENT_HTTP_503", "key=$pathKey timeout start=$start")
                out.write("HTTP/1.1 503 Service Unavailable\r\nRetry-After: 1\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
                return
            }
            if (loggedOpenKeys.add(pathKey)) {
                com.substream.browser.model.AiTrace.log("TORRENT_HTTP_OPEN", "key=$pathKey method=$method range=${rangeHeader ?: "full"}")
            }
            val contentLen = (end - start + 1L).coerceAtLeast(0L)
            val hdr = buildString {
                append(if (isPartial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                append("Content-Type: ${entry.mimeType}\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Content-Length: $contentLen\r\n")
                append("ETag: \"${pathKey}\"\r\n")
                append("Cache-Control: no-store\r\n")
                append("transferMode.dlna.org: Streaming\r\n")
                append("contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0\r\n")
                if (isPartial) append("Content-Range: bytes $start-$end/$total\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(hdr.toByteArray())
            if (method == "HEAD") {
                out.flush()
                return
            }
            val hwTier = com.substream.browser.ai.DeviceAiProfiler.cachedProfile?.tier
            val sendBuf = when (hwTier) {
                com.substream.browser.ai.DeviceAiTier.LOW -> 131_072
                com.substream.browser.ai.DeviceAiTier.HIGH -> 524_288
                else -> 262_144
            }
            val copyBufSize = if (hwTier == com.substream.browser.ai.DeviceAiTier.LOW) 65_536 else 131_072
            runCatching { s.sendBufferSize = sendBuf }
            RandomAccessFile(entry.file, "r").use { raf ->
                val buf = ByteArray(copyBufSize)
                var pos = start
                while (pos <= end && !s.isClosed && entries[pathKey] === entry) {
                    val toRead = min(buf.size.toLong(), end - pos + 1L).toInt()
                    if (!waitForPiece(pathKey, entry, pos, toRead)) {
                        if (entry.handle.isValid && entries[pathKey] === entry) {
                            val st = runCatching { entry.handle.status() }.getOrNull()
                            val piece = runCatching { entry.torrentInfo.mapFile(entry.fileIndex, pos, 1).piece() }.getOrDefault(-1)
                            val peers = st?.numPeers() ?: -1
                            val dlKbps = (st?.downloadPayloadRate() ?: 0) / 1024
                            com.substream.browser.model.AiTrace.log(
                                "TORRENT_HTTP_ERR",
                                "key=$pathKey stream_timeout pos=$pos piece=$piece peers=$peers dlKbps=$dlKbps",
                            )
                        }
                        break
                    }
                    raf.seek(pos)
                    val n = raf.read(buf, 0, toRead)
                    if (n <= 0 || entries[pathKey] !== entry) break
                    out.write(buf, 0, n)
                    pos += n
                }
                out.flush()
            }
        }
    }

    private fun waitForPiece(pathKey: String, entry: Entry, pos: Long, len: Int): Boolean {
        val h = entry.handle
        if (!h.isValid) return false
        if (runCatching { h.status().isFinished }.getOrDefault(false)) return true
        val startPiece = runCatching { entry.torrentInfo.mapFile(entry.fileIndex, pos, 1).piece() }.getOrNull() ?: return true
        val endPiece = runCatching { entry.torrentInfo.mapFile(entry.fileIndex, (pos + len - 1).coerceAtMost(entry.totalSize - 1L), 1).piece() }.getOrNull() ?: startPiece
        val maxPiece = entry.torrentInfo.numPieces() - 1
        for (p in startPiece..min(maxPiece, endPiece + PIECE_PRIORITY_WINDOW)) {
            runCatching {
                h.piecePriority(p, if (p <= endPiece + 2) Priority.TOP_PRIORITY else Priority.SIX)
                h.setPieceDeadline(p, (p - startPiece) * 150)
            }
        }
        val deadlineMs = System.currentTimeMillis() + PIECE_WAIT_TIMEOUT_MS
        while (h.isValid && entries[pathKey] === entry) {
            var missingPiece = -1
            for (p in startPiece..endPiece) {
                if (!runCatching { h.havePiece(p) }.getOrDefault(false)) {
                    missingPiece = p
                    break
                }
            }
            if (missingPiece < 0) return true
            val remaining = deadlineMs - System.currentTimeMillis()
            if (remaining <= 0L) return false
            val fut = CompletableFuture<Boolean>()
            val list = entry.pieceWaiters.computeIfAbsent(missingPiece) { CopyOnWriteArrayList() }
            list.add(fut)
            try {
                if (entry.pieceWaiters[missingPiece] !== list) continue // list was cleared/detached: re-register, avoid missed wakeup
                if (runCatching { h.havePiece(missingPiece) }.getOrDefault(false)) continue
                val woke = runCatching { fut.get(remaining, TimeUnit.MILLISECONDS) }.getOrDefault(false)
                if (!woke && entries[pathKey] !== entry) return false
            } finally {
                list.remove(fut)
            }
        }
        return false
    }
}
