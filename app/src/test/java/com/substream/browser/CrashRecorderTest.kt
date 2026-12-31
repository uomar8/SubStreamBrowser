package com.substream.browser

import com.substream.browser.data.CrashRecorder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** AI-NOTE: Regression for the stale "Last Crash" (old VerifyError) that kept appearing in newer debug reports. */
class CrashRecorderTest {
    @Test fun sameVersionIsKept() = assertTrue(CrashRecorder.isFromVersion("Version: 1.3.2\nTime: x\nboom", "1.3.2"))
    @Test fun olderVersionIsStale() = assertFalse(CrashRecorder.isFromVersion("Version: 1.1.0\nTime: x", "1.3.2"))
    @Test fun legacyCrashWithoutVersionIsStale() = assertFalse(CrashRecorder.isFromVersion("Time: x\nThread: main", "1.3.2"))
    @Test fun clipPreservingTailKeepsRootCauseAtEnd() {
        val head = "Version: 2.3.5\n" + "a".repeat(2500)
        val tail = "\nCaused by: java.lang.IllegalStateException: root cause"
        val clipped = CrashRecorder.clipPreservingTail(head + "b".repeat(5000) + tail, maxChars = 6000)
        assertTrue(clipped.startsWith("Version: 2.3.5"))
        assertTrue(clipped.contains("Caused by: java.lang.IllegalStateException: root cause"))
    }
}
