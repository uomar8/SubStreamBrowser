package com.substream.browser.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RedirectHeaderPolicyTest {
    @Test fun crossOrigin_stripsAuthAndCookie_keepsUserAgentAndRange() {
        val req = Request.Builder()
            .url("https://origin.example.com/video.mp4")
            .header("Authorization", "Bearer secret")
            .header("Cookie", "sid=123")
            .header("User-Agent", "SubStream")
            .header("Range", "bytes=0-100")
            .build()
        val next = RedirectHeaderPolicy.buildRedirectRequest(req, "https://cdn.other.net/v.mp4".toHttpUrl())
        assertNull(next.header("Authorization"))
        assertNull(next.header("Cookie"))
        assertEquals("SubStream", next.header("User-Agent"))
        assertEquals("bytes=0-100", next.header("Range"))
    }

    @Test fun sameHost_preservesAuthAndCookie() {
        val req = Request.Builder()
            .url("https://origin.example.com/a")
            .header("Authorization", "Bearer secret")
            .header("Cookie", "sid=123")
            .build()
        val next = RedirectHeaderPolicy.buildRedirectRequest(req, "https://origin.example.com/b".toHttpUrl())
        assertEquals("Bearer secret", next.header("Authorization"))
        assertEquals("sid=123", next.header("Cookie"))
    }
}
