package com.substream.browser.player

import org.junit.Assert.assertTrue
import org.junit.Test

class CastHlsRewriterTest {
    @Test fun rewriteHlsPlaylist_rewritesSegmentsKeyAndMap() {
        val playlist = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin?t=1"
            #EXT-X-MAP:URI="/cdn/init.mp4"
            #EXTINF:4.0,
            seg01.ts?sig=abc
        """.trimIndent()
        val out = CastHlsRewriter.rewriteHlsPlaylist(playlist, "https://edge.example.com/hls/master.m3u8") {
            "http://192.168.1.5:8080/proxy?u=$it"
        }
        assertTrue(out.contains("""URI="http://192.168.1.5:8080/proxy?u=https://edge.example.com/hls/key.bin?t=1""""))
        assertTrue(out.contains("""URI="http://192.168.1.5:8080/proxy?u=https://edge.example.com/cdn/init.mp4""""))
        assertTrue(out.contains("http://192.168.1.5:8080/proxy?u=https://edge.example.com/hls/seg01.ts?sig=abc"))
    }
}
