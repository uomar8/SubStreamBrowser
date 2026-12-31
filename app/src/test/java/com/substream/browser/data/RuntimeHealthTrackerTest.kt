package com.substream.browser.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeHealthTrackerTest {

    @Test fun healthDelta_computesSignedDeltasAndLeakWarning() {
        val base = HealthSnapshot(0L, javaHeapMb = 60, nativeHeapMb = 200, fdCount = 80, threadCount = 30, thermalStatus = "NONE")
        val stable = HealthSnapshot(1000L, javaHeapMb = 72, nativeHeapMb = 240, fdCount = 90, threadCount = 35, thermalStatus = "LIGHT")
        val leaking = HealthSnapshot(2000L, javaHeapMb = 90, nativeHeapMb = 350, fdCount = 130, threadCount = 55, thermalStatus = "SEVERE")

        val okDelta = HealthDelta(base, stable, peakNativeMb = 245, peakFdCount = 95, peakThreads = 36)
        assertEquals(12, okDelta.deltaJavaMb)
        assertEquals(40, okDelta.deltaNativeMb)
        assertEquals(10, okDelta.deltaFdCount)
        assertFalse(okDelta.hasLeakWarning())
        assertTrue(okDelta.formatCompact().contains("MB (+40)"))

        val badDelta = HealthDelta(base, leaking, peakNativeMb = 350, peakFdCount = 130, peakThreads = 55)
        assertTrue(badDelta.hasLeakWarning())
    }

    @Test fun healthDelta_handlesNegativeDrop() {
        val base = HealthSnapshot(0L, javaHeapMb = 100, nativeHeapMb = 500, fdCount = 100, threadCount = 40)
        val after = HealthSnapshot(1000L, javaHeapMb = 80, nativeHeapMb = 320, fdCount = 85, threadCount = 32)
        val d = HealthDelta(base, after, peakNativeMb = 500, peakFdCount = 100, peakThreads = 40)
        assertEquals(-180, d.deltaNativeMb)
        assertFalse(d.hasLeakWarning())
        assertTrue(d.formatCompact().contains("MB (-180)"))
    }
}
