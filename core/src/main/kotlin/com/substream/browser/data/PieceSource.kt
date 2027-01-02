package com.substream.browser.data

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Narrow pure-Kotlin piece-streaming contract decoupled from libtorrent4j/Android for Layer 2 testing. */
interface PieceSource {
    val sessionId: Int
    val totalSize: Long
    /** Returns bytes read into [dst] at [offset], or -1 if cancelled/expired/unavailable. */
    fun readAt(offset: Long, dst: ByteArray, length: Int): Int
}

/**
 * Pure-Kotlin loopback HTTP/1.1 Range proxy used by Layer 2 deterministic race tests.
 * Validates HTTP Range framing, session isolation (410 Gone on evicted route), and clean socket teardown.
 */
class LoopbackRangeProxy : Closeable {

    private val routes = ConcurrentHashMap<String, PieceSource>()
    private val evictedKeys = object : LinkedHashMap<String, Boolean>(64, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
            size > MAX_EVICTED_KEYS
    }
    private val activeClients = AtomicInteger(0)
    private val pool = Executors.newCachedThreadPool()
    private val serverSocket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
    val port: Int = serverSocket.localPort
    @Volatile private var closed = false

    companion object {
        private const val MAX_EVICTED_KEYS = 1024
    }

    init {
        pool.execute {
            while (!closed && !serverSocket.isClosed) {
                val sock = runCatching { serverSocket.accept() }.getOrNull() ?: break
                activeClients.incrementAndGet()
                pool.execute {
                    try {
                        handleClient(sock)
                    } finally {
                        activeClients.decrementAndGet()
                        runCatching { sock.close() }
                    }
                }
            }
        }
    }

    fun register(key: String, source: PieceSource): String {
        synchronized(evictedKeys) { evictedKeys.remove(key) }
        routes[key] = source
        return "http://127.0.0.1:$port/$key"
    }

    fun evictIfMatch(key: String, source: PieceSource): Boolean {
        val removed = routes.remove(key, source)
        if (removed) synchronized(evictedKeys) { evictedKeys[key] = true }
        return removed
    }

    fun activeClientCount(): Int = activeClients.get()

    private fun handleClient(sock: Socket) {
        sock.soTimeout = 5_000
        val reader = sock.getInputStream().bufferedReader(Charsets.UTF_8)
        val reqLine = reader.readLine() ?: return
        val parts = reqLine.split(' ')
        if (parts.size < 2) return
        val method = parts[0].uppercase()
        val key = parts[1].trimStart('/').substringBefore('?')
        var rangeHeader: String? = null
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            if (line.startsWith("Range:", ignoreCase = true)) {
                rangeHeader = line.substringAfter(':').trim()
            }
        }
        val out = sock.getOutputStream()
        val entry = routes[key]
        if (entry == null) {
            val isEvicted = synchronized(evictedKeys) { evictedKeys.containsKey(key) }
            val code = if (isEvicted) "410 Gone" else "404 Not Found"
            out.write("HTTP/1.1 $code\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.UTF_8))
            out.flush()
            return
        }
        val total = entry.totalSize
        val parsed = HttpRangeParser.parseByteRange(rangeHeader, total)
        val (start, end) = when (parsed) {
            is RangeParseResult.Valid -> parsed.start to parsed.endInclusive
            RangeParseResult.FullContent -> 0L to (total - 1L).coerceAtLeast(0L)
            RangeParseResult.Unsatisfiable -> {
                out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$total\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.UTF_8))
                out.flush()
                return
            }
        }
        val len = end - start + 1L
        val status = if (parsed is RangeParseResult.Valid) "206 Partial Content" else "200 OK"
        val cr = if (parsed is RangeParseResult.Valid) "Content-Range: bytes $start-$end/$total\r\n" else ""
        out.write(
            ("HTTP/1.1 $status\r\nAccept-Ranges: bytes\r\nETag: \"sid-${entry.sessionId}\"\r\n" +
                "Cache-Control: no-store\r\n${cr}Content-Length: $len\r\nConnection: close\r\n\r\n").toByteArray(Charsets.UTF_8),
        )
        out.flush()
        if (method == "HEAD") return

        val buf = ByteArray(16 * 1024)
        var pos = start
        while (pos <= end && !closed && routes[key] === entry) {
            val want = minOf(buf.size.toLong(), end - pos + 1L).toInt()
            val n = entry.readAt(pos, buf, want)
            if (n <= 0) break
            // Re-verify ownership before writing bytes to prevent stale A->B leakage.
            if (routes[key] !== entry) break
            runCatching { out.write(buf, 0, n) }.onFailure { break }
            pos += n
        }
        runCatching { out.flush() }
    }

    override fun close() {
        closed = true
        routes.clear()
        runCatching { serverSocket.close() }
        pool.shutdownNow()
    }
}
