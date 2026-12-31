package com.substream.browser.data

import org.junit.Assert.assertEquals
import org.junit.Test

class TorrentHttpRangeTest {
    @Test fun parseByteRange_handlesAllStandardForms() {
        assertEquals(RangeParseResult.FullContent, HttpRangeParser.parseByteRange(null, 1000L))
        assertEquals(RangeParseResult.Valid(0L, 99L), HttpRangeParser.parseByteRange("bytes=0-99", 1000L))
        assertEquals(RangeParseResult.Valid(500L, 999L), HttpRangeParser.parseByteRange("bytes=500-", 1000L))
        assertEquals(RangeParseResult.Valid(800L, 999L), HttpRangeParser.parseByteRange("bytes=-200", 1000L))
        assertEquals(RangeParseResult.Valid(0L, 999L), HttpRangeParser.parseByteRange("bytes=0-9999", 1000L))
        assertEquals(RangeParseResult.Unsatisfiable, HttpRangeParser.parseByteRange("bytes=1000-", 1000L))
        assertEquals(RangeParseResult.Unsatisfiable, HttpRangeParser.parseByteRange("bytes=500-100", 1000L))
        assertEquals(RangeParseResult.Unsatisfiable, HttpRangeParser.parseByteRange("bytes=-0", 1000L))
    }
}
