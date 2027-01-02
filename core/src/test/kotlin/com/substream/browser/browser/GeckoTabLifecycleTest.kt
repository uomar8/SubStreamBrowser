package com.substream.browser.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeckoTabLifecycleTest {
    @Test fun crashCircuitBreaker_tripsAfterTwoRecentCrashes() {
        assertTrue(GeckoTabLifecycle.shouldAutoRecoverCrash(20_000L, listOf(15_000L)))
        assertFalse(GeckoTabLifecycle.shouldAutoRecoverCrash(20_000L, listOf(10_000L, 18_000L)))
        assertTrue(GeckoTabLifecycle.shouldAutoRecoverCrash(40_000L, listOf(10_000L, 18_000L)))
    }

    @Test fun sameDocumentNavigation_ignoresFragmentChangesOnly() {
        assertTrue(GeckoTabLifecycle.isSameDocumentNavigation("https://site.test/v?id=1#t=10", "https://site.test/v?id=1#t=20"))
        assertFalse(GeckoTabLifecycle.isSameDocumentNavigation("https://site.test/v?id=1", "https://site.test/v?id=2"))
        assertFalse(GeckoTabLifecycle.isSameDocumentNavigation(null, "https://site.test/v"))
    }
}
