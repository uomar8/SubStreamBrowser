package com.substream.browser.model

import java.util.concurrent.atomic.AtomicLong

/**
 * Monotonic generation counter for fencing async callbacks, background disk cleanups,
 * and cross-engine session transitions so stale work from session A cannot corrupt session B.
 */
class SessionGeneration {
    private val counter = AtomicLong(0L)

    fun current(): Long = counter.get()

    fun next(): Long = counter.incrementAndGet()

    fun isCurrent(token: Long): Boolean = counter.get() == token

    inline fun runIfCurrent(token: Long, block: () -> Unit) {
        if (isCurrent(token)) block()
    }
}
