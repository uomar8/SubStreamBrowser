package com.substream.browser

import com.substream.browser.player.IptvParser
import org.junit.Assert.assertEquals
import org.junit.Test

/** AI-NOTE: Tests the pure `.m3u` channel-list parser (network `fetchFromUrl` is not covered). */
class IptvParserTest {
    @Test fun parsesNameGroupAndUrl() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 group-title="News",BBC One
            http://x/y.m3u8
            #EXTINF:-1,Plain
            http://x/z.m3u8
        """.trimIndent()
        val ch = IptvParser.parse(m3u)
        assertEquals(2, ch.size)
        assertEquals("BBC One", ch[0].name)
        assertEquals("News", ch[0].group)
        assertEquals("http://x/z.m3u8", ch[1].url)
    }

    @Test fun emptyInput() = assertEquals(0, IptvParser.parse("").size)
}
