package com.substream.browser.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LogSanitizerLeakCanaryTest {

    @Test
    fun redactUrls_stripsAllTorrentAndNetworkCanaries() {
        val hex40 = "0123456789abcdef0123456789abcdef01234567"
        val base32 = "MFRGGZDFMZTWQ2LKNNWG23TPOBYXE43U"
        val v2Hash = "1220" + "deadbeef".repeat(8)
        val raw = listOf(
            "magnet:?xt=urn:btih:$hex40&tr=udp://tracker.canary.invalid:6969/announce",
            "key=${hex40}_1",
            "key=320a8309_1",
            "btih:$hex40",
            "btih:$base32",
            "btmh:$v2Hash",
            "peer=203.0.113.42:51413",
            "peer6=[2001:db8::1]:8080",
            "peer_v6_loop=::1",
            "peer_ll=fe80::1%wlan0",
            "peer_mapped=::ffff:192.0.2.128",
            "Cookie: sid=CANARY_COOKIE_99",
            "Authorization: Bearer CANARY_BEARER_88",
            "tracker=udp://tracker.canary.invalid:6969/announce",
        ).joinToString("\n")

        val scrubbed = LogSanitizer.redactUrls(raw)
        val forbidden = listOf(
            hex40,
            "320a8309",
            base32,
            v2Hash,
            "tracker.canary.invalid",
            "203.0.113.42",
            "2001:db8::1",
            "::1",
            "fe80::1",
            "192.0.2.128",
            "CANARY_COOKIE_99",
            "CANARY_BEARER_88",
        )
        for (canary in forbidden) {
            assertFalse("Canary leaked in scrubbed log: $canary\n$scrubbed", canary in scrubbed)
        }
        assertTrue("Short key suffix should remain for debugging", "key=[hidden-ih]_1" in scrubbed)
    }

    @Test
    fun redactUrls_preservesTimestampsAndDurations() {
        val cases = listOf(
            "11:59:32 PLAYER_READY",
            "11:59:32.859 TORRENT_OPEN: gen=12",
            "01-01 11:59:32.866 E/BLASTBufferQueue",
            "cue=00:02:20 -> 00:02:21",
            "android.hardware.neuralnetworks@1.0::IDevice",
        )
        for (c in cases) {
            val out = LogSanitizer.redactUrls(c)
            assertFalse("False IP redaction on '$c' -> '$out'", "[hidden-ip]" in out)
            assertEquals(c, out)
        }
    }
}
