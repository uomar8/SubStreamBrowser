package com.substream.browser.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class LoopbackRangeProxyTest {

    private class SeededPieceSource(
        override val sessionId: Int,
        override val totalSize: Long,
        private val enteredGate: CountDownLatch? = null,
        private val gate: CountDownLatch? = null,
        private val gateOffset: Long = -1L,
    ) : PieceSource {
        override fun readAt(offset: Long, dst: ByteArray, length: Int): Int {
            if (gate != null && offset >= gateOffset) {
                enteredGate?.countDown()
                gate.await(2, TimeUnit.SECONDS)
            }
            for (i in 0 until length) {
                dst[i] = ((sessionId * 31 + (offset + i).toInt()) and 0xFF).toByte()
            }
            return length
        }
    }

    @Test
    fun rapidSessionSwitches_50Cycles_zeroCrossSessionByteLeakAnd410OnEvicted() {
        LoopbackRangeProxy().use { proxy ->
            for (cycle in 1..50) {
                val key = "stream_$cycle"
                val srcA = SeededPieceSource(sessionId = cycle * 2, totalSize = 65_536L)
                val urlStr = proxy.register(key, srcA)

                // Verify Range 206 bytes match Session A deterministically.
                val conn = (URI(urlStr).toURL().openConnection() as HttpURLConnection).apply {
                    setRequestProperty("Range", "bytes=1024-2047")
                }
                assertEquals(206, conn.responseCode)
                val body = conn.inputStream.use { it.readBytes() }
                conn.disconnect()
                assertEquals(1024, body.size)
                for (i in body.indices) {
                    val expected = ((srcA.sessionId * 31 + (1024 + i)) and 0xFF).toByte()
                    assertEquals("Byte mismatch at cycle=$cycle idx=$i", expected, body[i])
                }

                // Evict Session A and verify 410 Gone (not 200 or stale bytes).
                assertTrue(proxy.evictIfMatch(key, srcA))
                val staleConn = URI(urlStr).toURL().openConnection() as HttpURLConnection
                assertEquals(410, staleConn.responseCode)
                staleConn.disconnect()
            }
            assertEquals(0, proxy.activeClientCount())
        }
    }

    @Test
    fun delayedReadFromEvictedSessionA_neverLeaksIntoSessionB() {
        LoopbackRangeProxy().use { proxy ->
            val entered = CountDownLatch(1)
            val gate = CountDownLatch(1)
            val srcA = SeededPieceSource(sessionId = 1, totalSize = 32_768L, enteredGate = entered, gate = gate, gateOffset = 0L)
            val srcB = SeededPieceSource(sessionId = 99, totalSize = 32_768L)
            val url = proxy.register("shared", srcA)

            val exec = Executors.newSingleThreadExecutor()
            try {
                val futureA = exec.submit<ByteArray> {
                    val c = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                        setRequestProperty("Range", "bytes=0-1023")
                    }
                    c.inputStream.use { it.readBytes() }.also { c.disconnect() }
                }
                // Wait until A is definitely inside readAt() past headers, then switch to B.
                assertTrue("Timed out waiting for Session A to enter readAt()", entered.await(3, TimeUnit.SECONDS))
                assertTrue(proxy.evictIfMatch("shared", srcA))
                proxy.register("shared", srcB)
                gate.countDown()

                val bytesA = futureA.get(3, TimeUnit.SECONDS)
                // Because routes[key] !== srcA, A must abort cleanly without serving B's bytes.
                assertEquals(0, bytesA.size)

                // Now B reads cleanly and gets only session 99 bytes.
                val cB = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                    setRequestProperty("Range", "bytes=0-255")
                }
                assertEquals(206, cB.responseCode)
                val bytesB = cB.inputStream.use { it.readBytes() }
                cB.disconnect()
                assertEquals(256, bytesB.size)
                assertEquals(((99 * 31) and 0xFF).toByte(), bytesB[0])
            } finally {
                gate.countDown()
                exec.shutdownNow()
            }
        }
    }

    @Test
    fun headRequest_returnsHeadersWithoutReadingBytes_andSetsNoStoreEtag() {
        var readCalls = 0
        val src = object : PieceSource {
            override val sessionId = 7
            override val totalSize = 4096L
            override fun readAt(offset: Long, dst: ByteArray, length: Int): Int {
                readCalls++
                return length
            }
        }
        LoopbackRangeProxy().use { proxy ->
            val url = proxy.register("head_test", src)
            val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
            }
            assertEquals(200, conn.responseCode)
            assertEquals(4096L, conn.contentLengthLong)
            assertEquals("bytes", conn.getHeaderField("Accept-Ranges"))
            assertEquals("\"sid-7\"", conn.getHeaderField("ETag"))
            assertEquals("no-store", conn.getHeaderField("Cache-Control"))
            assertEquals("close", conn.getHeaderField("Connection"))
            assertEquals(0, readCalls)
            conn.disconnect()
        }
    }

    @Test
    fun boundaryAndOpenEndedRanges_matchHttpContract() {
        val total = 4096L
        LoopbackRangeProxy().use { proxy ->
            val url = proxy.register("bounds", SeededPieceSource(sessionId = 3, totalSize = total))

            // Open-ended bytes=4000-
            val c1 = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                setRequestProperty("Range", "bytes=4000-")
            }
            assertEquals(206, c1.responseCode)
            assertEquals("bytes 4000-4095/4096", c1.getHeaderField("Content-Range"))
            assertEquals(96, c1.inputStream.use { it.readBytes().size })
            c1.disconnect()

            // Last single byte bytes=(total-1)-
            val c2 = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                setRequestProperty("Range", "bytes=4095-")
            }
            assertEquals(206, c2.responseCode)
            assertEquals(1, c2.inputStream.use { it.readBytes().size })
            c2.disconnect()

            // Oversized end clamps to total - 1
            val c3 = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                setRequestProperty("Range", "bytes=4090-999999")
            }
            assertEquals(206, c3.responseCode)
            assertEquals(6, c3.inputStream.use { it.readBytes().size })
            c3.disconnect()

            // Start >= total returns 416
            val c4 = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                setRequestProperty("Range", "bytes=4096-")
            }
            assertEquals(416, c4.responseCode)
            assertEquals("bytes */4096", c4.getHeaderField("Content-Range"))
            c4.disconnect()
        }
    }

    @Test
    fun concurrentRangeReadsAndClientRst_doNotCorruptOrKillSource() {
        val total = 131_072L
        val src = SeededPieceSource(sessionId = 11, totalSize = total)
        LoopbackRangeProxy().use { proxy ->
            val url = proxy.register("conc", src)
            val exec = Executors.newFixedThreadPool(3)
            try {
                val offsets = listOf(0L, total / 2L, total - 4096L)
                val futures = offsets.map { off ->
                    exec.submit {
                        val c = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                            setRequestProperty("Range", "bytes=$off-${off + 4095L}")
                        }
                        assertEquals(206, c.responseCode)
                        val data = c.inputStream.use { it.readBytes() }
                        c.disconnect()
                        assertEquals(4096, data.size)
                        for (i in data.indices) {
                            val expected = ((11 * 31 + (off + i).toInt()) and 0xFF).toByte()
                            assertEquals(expected, data[i])
                        }
                    }
                }
                futures.forEach { it.get(5, TimeUnit.SECONDS) }

                // Abrupt TCP RST mid-stream must leave route alive for next read.
                java.net.Socket("127.0.0.1", proxy.port).use { raw ->
                    raw.setSoLinger(true, 0)
                    raw.getOutputStream().write("GET /conc HTTP/1.1\r\nHost: 127.0.0.1\r\nRange: bytes=0-65535\r\n\r\n".toByteArray())
                    raw.getOutputStream().flush()
                    raw.getInputStream().read(ByteArray(128))
                }

                val check = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                    setRequestProperty("Range", "bytes=0-15")
                }
                assertEquals(206, check.responseCode)
                assertEquals(16, check.inputStream.use { it.readBytes().size })
                check.disconnect()
            } finally {
                exec.shutdownNow()
            }
        }
    }
}
