package com.substream.browser.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InputSecurityGuardTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `blocks private IP and malformed blob URLs`() {
        assertTrue(InputSecurityGuard.isSafeWebMediaUrl("https://cdn.example.com/video.m3u8"))
        assertTrue(InputSecurityGuard.isSafeWebMediaUrl("blob:https://example.com/1234-5678"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("blob:httpevil.com/1234"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("blob:http://127.0.0.1:8080/1234"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("http://[::ffff:127.0.0.1]/v.mp4"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("http://0.0.0.0/v.mp4"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("http://user@127.0.0.1/v.mp4"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("http://127.0.0.1:8080/stream.mp4"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("http://localhost/test.mp4"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("http://192.168.1.10/video.mp4"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("http://10.0.0.1/video.mp4"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("file:///etc/passwd"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("javascript:alert(1)"))
    }

    @Test
    fun `validates infohashes and sanitizes child paths`() {
        assertTrue(InputSecurityGuard.isValidInfoHash("0123456789abcdef0123456789abcdef01234567"))
        assertTrue(InputSecurityGuard.isValidInfoHash("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"))
        assertFalse(InputSecurityGuard.isValidInfoHash("../escape"))
        assertFalse(InputSecurityGuard.isValidInfoHash("short"))

        val base = tmp.newFolder("downloads")
        val safe = InputSecurityGuard.safeChildFile(base, "../../etc/passwd")
        assertTrue(safe.parentFile?.canonicalFile == base.canonicalFile)
        val dotOnly = InputSecurityGuard.safeChildFile(base, "...")
        assertTrue(dotOnly.parentFile?.canonicalFile == base.canonicalFile)
        assertTrue(dotOnly.name == "_")
    }

    @Test
    fun `blocks alternate SSRF encodings and trailing dots`() {
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("http://localhost./v.mp4"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("http://127.0.0.1./v.mp4"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("http://0177.0.0.1/v.mp4"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("http://0x7f.0.0.1/v.mp4"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("http://0/v.mp4"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("http://[0:0:0:0:0:0:0:1]/v.mp4"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("http://[0::1]/v.mp4"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("http://127.0.0.1?x=1"))
        assertFalse(InputSecurityGuard.isSafeWebMediaUrl("http://127.0.0.1#frag"))
    }

    @Test
    fun `canonicalStreamKey lowercases scheme host and drops default ports`() {
        val a = InputSecurityGuard.canonicalStreamKey("HTTPS://CDN.Example.COM:443/live/stream.m3u8?b=2&t=99&a=1")
        val b = InputSecurityGuard.canonicalStreamKey("https://cdn.example.com/live/stream.m3u8?a=1&b=2")
        assertTrue("Expected equal keys, got a=$a b=$b", a == b)
        val c = InputSecurityGuard.canonicalStreamKey("HTTP://cdn.example.com:80/v.mp4")
        assertTrue("Expected port 80 dropped, got $c", c == "http://cdn.example.com/v.mp4")
    }

    @Test
    fun `LogSanitizer redacts uppercase schemes, ipv6, and proxy or api key headers`() {
        assertTrue(LogSanitizer.redactUrl("LOCAL:///tmp/a.srt") == "[local-file]")
        assertTrue(LogSanitizer.redactUrl("BLOB:https://example.com/1") == "[hidden-blob]")
        val redacted = LogSanitizer.redactUrls("Proxy-Authorization: Basic secret\nX-Api-Key=abc123\n2001:db8::1\ntexttrack://sub")
        assertFalse(redacted.contains("secret"))
        assertFalse(redacted.contains("abc123"))
        assertFalse(redacted.contains("2001:db8::1"))
        assertFalse(redacted.contains("texttrack://sub"))
    }
}
