package com.substream.browser.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeckoPromptShieldTokenTest {
    @Test fun confirmThenDismiss_completesExactlyOnce() {
        val seen = mutableListOf<String>()
        var finished = 0
        val token = PendingPromptToken(
            completeFn = { seen.add(it) },
            dismissFactory = { "DISMISS" },
            onFinished = { finished++ },
        )
        assertTrue(token.confirm("OK"))
        assertFalse(token.dismiss())
        assertTrue(token.isCompleted)
        assertEquals(listOf("OK"), seen)
        assertEquals(1, finished)
    }

    @Test fun dismissAll_completesAllPendingWithoutDuplicates() {
        val results = mutableListOf<String>()
        val registry = mutableSetOf<PendingPromptToken<String>>()
        repeat(5) {
            val t = PendingPromptToken(
                completeFn = { results.add(it) },
                dismissFactory = { "DISMISS" },
                onFinished = { done -> registry.remove(done) },
            )
            registry.add(t)
        }
        registry.toList().forEach { it.dismiss() }
        assertTrue(registry.isEmpty())
        assertEquals(5, results.size)
        assertTrue(results.all { it == "DISMISS" })
    }
}
