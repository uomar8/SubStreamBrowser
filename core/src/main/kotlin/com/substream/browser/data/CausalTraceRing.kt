package com.substream.browser.data

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceArray

/**
 * Fixed-size, lock-free ring buffer emitting pipe-delimited causal events:
 * `#EVT t_ms|sid:gen|sub|op|dur|kv`.
 * Uses immutable [Event] references in an [AtomicReferenceArray] to prevent torn multi-field reads.
 */
class CausalTraceRing(private val capacity: Int = 96) {

    data class Event(
        val tMs: Long,
        val sid: Int,
        val gen: Int,
        val sub: String,
        val op: String,
        val durMs: Long,
        val kv: String,
    )

    private val slots = AtomicReferenceArray<Event?>(capacity)
    private val cursor = AtomicInteger(0)

    fun record(
        tMs: Long,
        sid: Int,
        gen: Int,
        sub: String,
        op: String,
        durMs: Long = 0L,
        kv: String = "",
    ) {
        val idx = (cursor.getAndIncrement() and Int.MAX_VALUE) % capacity
        slots.set(idx, Event(tMs = tMs, sid = sid, gen = gen, sub = sub, op = op, durMs = durMs, kv = kv))
    }

    fun clear() {
        for (i in 0 until capacity) slots.set(i, null)
        cursor.set(0)
    }

    fun formatEvents(limit: Int = 64, sanitizer: (String) -> String = LogSanitizer::redactUrls): List<String> {
        val total = cursor.get() and Int.MAX_VALUE
        if (total == 0) return emptyList()
        val count = minOf(minOf(total, capacity), limit.coerceAtLeast(1))
        val out = ArrayList<String>(count + 1)
        out += "#EVT t_ms|sid:gen|sub|op|dur|kv"
        val start = total - count
        for (i in start until total) {
            val ev = slots.get(i % capacity) ?: continue
            val safeKv = if (ev.kv.isEmpty()) "" else sanitizer(ev.kv).take(160)
            out += "${ev.tMs}|${ev.sid}:${ev.gen}|${ev.sub}|${ev.op}|${ev.durMs}|$safeKv"
        }
        return out
    }
}
