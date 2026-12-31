package com.substream.browser.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackHeaderPolicyTest {
    @Test fun sameSiteAndSubdomain_preservesCookieAndAuth() {
        val headers = mapOf("Cookie" to "sid=1", "Authorization" to "Bearer t", "Referer" to "https://example.com/")
        val kept = PlaybackHeaderPolicy.filterForRedirect("example.com", "edge.cdn.example.com", headers)
        assertTrue("Cookie" in kept)
        assertTrue("Authorization" in kept)
    }

    @Test fun crossOrigin_stripsCookieAndAuth_keepsReferer() {
        val headers = mapOf("Cookie" to "sid=1", "Authorization" to "Bearer t", "Referer" to "https://example.com/")
        val filtered = PlaybackHeaderPolicy.filterForRedirect("cdn.example.com", "s3.amazonaws.com", headers)
        assertFalse("Cookie" in filtered)
        assertFalse("Authorization" in filtered)
        assertEquals("https://example.com/", filtered["Referer"])
    }
}
