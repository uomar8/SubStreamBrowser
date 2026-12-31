package com.substream.browser.subtitle

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Pure-Kotlin subtitle byte decoder:
 * Decodes UTF-8 (with BOM stripping) and falls back cleanly to Windows-1256 (Arabic) or ISO-8859-1
 * when legacy .srt/.ass files contain non-UTF-8 bytes.
 */
object SubtitleCharsetDecoder {

    private val WIN_1256: Charset = Charset.forName("windows-1256")
    private val ISO_8859_1: Charset = Charsets.ISO_8859_1

    fun decodeBytes(bytes: ByteArray, forcedCharset: String = "auto"): String {
        if (bytes.isEmpty()) return ""
        val hasUtf8Bom = bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        val slice = if (hasUtf8Bom) bytes.copyOfRange(3, bytes.size) else bytes

        if (!forcedCharset.equals("auto", ignoreCase = true)) {
            val cs = runCatching { Charset.forName(forcedCharset) }.getOrNull() ?: Charsets.UTF_8
            return String(slice, cs)
        }

        val utf8 = runCatching {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(slice))
                .toString()
        }.getOrNull()
        if (utf8 != null) return utf8

        val highBytes = slice.count { (it.toInt() and 0xFF) in 0xC1..0xFA }
        return if (highBytes >= 4) String(slice, WIN_1256) else String(slice, ISO_8859_1)
    }
}
