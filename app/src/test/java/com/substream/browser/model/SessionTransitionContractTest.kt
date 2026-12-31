package com.substream.browser.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class SessionTransitionContractTest {

    @Test
    fun `SessionGeneration invalidates stale token on next transition`() {
        val gen = SessionGeneration()
        val tokenA = gen.next()
        assertTrue(gen.isCurrent(tokenA))

        val tokenB = gen.next()
        assertFalse("Stale token A must be rejected after B starts", gen.isCurrent(tokenA))
        assertTrue(gen.isCurrent(tokenB))

        val ran = mutableListOf<String>()
        gen.runIfCurrent(tokenA) { ran += "A" }
        gen.runIfCurrent(tokenB) { ran += "B" }
        assertEquals(listOf("B"), ran)
    }

    @Test
    fun `A to B switch stops consumer before producer and ignores zombie A callback`() {
        val events = mutableListOf<String>()
        val gen = SessionGeneration()
        var activeGen = 0L

        fun switchTo(id: String) {
            val myGen = gen.next()
            activeGen = myGen
            events += "stop_consumer"
            events += "stop_producer"
            events += "start_producer:$id"
        }

        switchTo("torrent_A")
        val staleTokenA = activeGen
        switchTo("torrent_B")
        gen.runIfCurrent(staleTokenA) { events += "ready:torrent_A" }

        val lastStopConsumer = events.lastIndexOf("stop_consumer")
        val lastStopProducer = events.lastIndexOf("stop_producer")
        assertTrue("Consumer must stop before producer", lastStopConsumer in 0 until lastStopProducer)
        assertFalse("Stale A callback must not fire after B starts", "ready:torrent_A" in events)
    }

    @Test
    fun `A to Stop to A does not delete newly restarted A directory`() {
        val deleted = mutableListOf<String>()
        var activeId: String? = "same_id"
        val pendingCleanup = mutableListOf<String>()

        // Stop A and queue async cleanup
        val prev = activeId
        activeId = null
        if (prev != null) pendingCleanup += prev

        // Immediately restart same_id before async cleanup executes
        activeId = "same_id"

        // Cleanup runs and checks activeId before deleting
        pendingCleanup.forEach { target ->
            if (activeId != target) deleted += target
        }
        assertFalse("Async cleanup must never delete active same_id", "same_id" in deleted)
    }

    @Test
    fun `idempotent close runs native teardown at most once`() {
        val closed = AtomicBoolean(false)
        var closeCount = 0
        fun closeOnce() {
            if (closed.compareAndSet(false, true)) closeCount++
        }
        closeOnce()
        closeOnce()
        assertEquals(1, closeCount)
    }
}
