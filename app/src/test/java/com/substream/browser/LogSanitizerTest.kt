package com.substream.browser

import com.substream.browser.data.LogSanitizer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Test

/** AI-NOTE: Privacy invariant (AGENTS.md #5) — URLs must NEVER survive redaction. */
class LogSanitizerTest {
    @Test fun redactsHttpUrlInsideText() {
        val out = LogSanitizer.redactUrls("loading https://secret.example.com/path/video.m3u8?token=abc now")
        assertFalse(out.contains("secret.example.com"))
        assertFalse(out.contains("token"))
    }

    @Test fun keepsExtensionHintOnly() {
        assertEquals("[hidden-url:.mp4]", LogSanitizer.redactUrl("https://a.b/c/d.mp4?x=1"))
    }

    @Test fun nullAndBlank() {
        assertEquals("[none]", LogSanitizer.redactUrl(null))
        assertEquals("[none]", LogSanitizer.redactUrl("  "))
    }

    @Test fun localAndBlob() {
        assertEquals("[local-file]", LogSanitizer.redactUrl("local://x"))
        assertEquals("[hidden-blob]", LogSanitizer.redactUrl("blob:https://a/b"))
    }

    @Test fun redactsTimedtextPath() {
        assertFalse(LogSanitizer.redactUrls("GET /api/timedtext?v=SECRET&lang=en").contains("SECRET"))
    }
}
