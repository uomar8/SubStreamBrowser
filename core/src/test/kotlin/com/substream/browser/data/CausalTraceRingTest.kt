package com.substream.browser.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CausalTraceRingTest {

    @Test
    fun recordAndFormat_preservesOrderAndWrapsAtCapacity() {
        val ring = CausalTraceRing(capacity = 4)
        for (i in 1..6) {
            ring.record(tMs = i * 100L, sid = 2, gen = i, sub = "LT", op = "OP_$i", durMs = i.toLong(), kv = "k=$i")
        }
        val lines = ring.formatEvents()
        assertEquals("#EVT t_ms|sid:gen|sub|op|dur|kv", lines[0])
        assertEquals(5, lines.size) // header + 4 newest
        assertTrue(lines[1].contains("300|2:3|LT|OP_3|3|k=3"))
        assertTrue(lines[4].contains("600|2:6|LT|OP_6|6|k=6"))
    }

    @Test
    fun formatEvents_redactsSensitiveKvValues() {
        val ring = CausalTraceRing(capacity = 8)
        ring.record(tMs = 42L, sid = 1, gen = 1, sub = "PRX", op = "REQ", durMs = 5L, kv = "url=https://secret.example/v.mp4?token=abc")
        val lines = ring.formatEvents()
        assertTrue(lines.none { it.contains("token=abc") || it.contains("secret.example") })
    }
}
