package com.substream.browser.demo

import com.substream.browser.model.SubtitleCue
import com.substream.browser.player.IptvChannel

/**
 * AI-NOTE: Fake, offline, URL-free data for UI tests / previews / screenshot tests (A10). No network, no real sites.
 * Add more samples here instead of hard-coding strings inside tests. Not used by shipped UI unless AppConfig.DEMO_MODE.
 */
object DemoData {
    val cues: List<SubtitleCue> = listOf(
        SubtitleCue(0, 1_000, 3_000, "Hello, world!", "مرحبا بالعالم!"),
        SubtitleCue(1, 3_500, 6_000, "[Anna]: This is a demo subtitle.", "[آنا]: هذه ترجمة تجريبية."),
        SubtitleCue(2, 6_500, 9_000, "Long lines should wrap nicely across two balanced lines on small phones."),
    )

    val iptvChannels: List<IptvChannel> = listOf(
        IptvChannel("Demo News", "News", "http://demo.invalid/news.m3u8"),
        IptvChannel("Demo Sports", "Sports", "http://demo.invalid/sports.m3u8"),
    )
}
