package com.substream.browser.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import kotlin.math.min

/**
 * Wraps an HTTP [DataSource] and transparently strips fake image/junk headers
 * (e.g. JPEG/PNG/GIF files of arbitrary size prepended by streaming sites to disguise
 * HLS .ts segments as .jpg/.png) before the first MPEG-TS 0x47 sync byte.
 *
 * Uses a fast 4 KB probe for normal streams, and a streaming 64 KB sliding window
 * (up to 2 MB) when an image magic header (JPEG/PNG/GIF/BMP/WebP) is detected at byte 0.
 */
@OptIn(UnstableApi::class)
class TsSyncStrippingDataSource(
    private val upstream: DataSource,
    private val onHeaderStripped: ((strippedBytes: Int) -> Unit)? = null,
    private val onUnknownSegmentHeader: ((diagnostic: String) -> Unit)? = null,
) : DataSource {

    companion object {
        private const val FAST_PROBE_SIZE = 4096
        private const val CHUNK_SIZE = 65536
        private const val MAX_IMAGE_SKIP_BYTES = 4 * 1024 * 1024 // 4 MB max fake image prefix
        private const val TS_PACKET_SIZE = 188
        private const val TS_SYNC_BYTE: Byte = 0x47
        private const val OVERLAP_BYTES = TS_PACKET_SIZE * 3 + 1 // 565 bytes

        // Cache stripped prefix length per segment URI so byte-range retries remain TS-aligned
        private val strippedOffsetCache = java.util.concurrent.ConcurrentHashMap<String, Long>()
    }

    private var probeBuf: ByteArray? = null
    private var probePos: Int = 0
    private var probeEnd: Int = 0

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        probeBuf = null
        probePos = 0
        probeEnd = 0

        val uriKey = dataSpec.uri.toString()

        // If ExoPlayer retries/seeks into a segment whose fake prefix we already measured, shift the byte offset transparently
        if (dataSpec.position > 0L) {
            val cachedStrip = strippedOffsetCache[uriKey] ?: 0L
            if (cachedStrip > 0L) {
                val shiftedSpec = dataSpec.buildUpon()
                    .setPosition(dataSpec.position + cachedStrip)
                    .build()
                return upstream.open(shiftedSpec)
            }
            return upstream.open(dataSpec)
        }

        val upstreamLen = upstream.open(dataSpec)

        // Step 1: Fast 4 KB initial probe
        val firstBuf = ByteArray(FAST_PROBE_SIZE)
        val firstFilled = readFully(firstBuf, 0, FAST_PROBE_SIZE)
        if (firstFilled == 0) {
            return upstreamLen
        }

        // Fast path: already a clean MPEG-TS, text playlist/subtitle, MP4, or WebM/MKV
        if (isKnownCleanHeader(firstBuf, firstFilled)) {
            probeBuf = firstBuf
            probePos = 0
            probeEnd = firstFilled
            return upstreamLen
        }

        // Check if fake prefix is small (fits within first 4 KB)
        val fastOffset = findTsSyncOffset(firstBuf, firstFilled, startOffset = 1)
        if (fastOffset > 0) {
            rememberStripOffset(uriKey, fastOffset.toLong())
            probeBuf = firstBuf
            probePos = fastOffset
            probeEnd = firstFilled
            onHeaderStripped?.invoke(fastOffset)
            return adjustLength(upstreamLen, fastOffset.toLong())
        }

        // Step 2: If byte 0 is a fake image header (JPEG/PNG/GIF/BMP/WebP), stream-scan up to 4 MB
        val imageKind = detectImageHeader(firstBuf, firstFilled)
        if (imageKind == null) {
            probeBuf = firstBuf
            probePos = 0
            probeEnd = firstFilled
            val hex = toHex(firstBuf, 0, min(16, firstFilled))
            onUnknownSegmentHeader?.invoke("probe=${firstFilled}B hex=$hex")
            return upstreamLen
        }

        // Sliding window: [overlap from previous chunk | new chunk]
        var window = ByteArray(OVERLAP_BYTES + CHUNK_SIZE)
        System.arraycopy(firstBuf, 0, window, 0, firstFilled)
        var winLen = firstFilled
        var baseOffset = 0L // stream byte offset corresponding to window[0]

        var eoiStreamPos = -1L
        var afterEoiHex = ""

        while (baseOffset + winLen < MAX_IMAGE_SKIP_BYTES) {
            val space = window.size - winLen
            val n = readFully(window, winLen, space)
            if (n == 0) break
            winLen += n

            // Track JPEG EOI (FF D9) for diagnostics if TS sync isn't found
            if (imageKind == "JPEG" && eoiStreamPos < 0L) {
                val eoiLocal = findJpegEoi(window, winLen)
                if (eoiLocal >= 0) {
                    eoiStreamPos = baseOffset + eoiLocal
                    val afterStart = eoiLocal + 2
                    if (afterStart < winLen) {
                        afterEoiHex = toHex(window, afterStart, min(16, winLen - afterStart))
                    }
                }
            }

            // Look for 4 consecutive MPEG-TS 0x47 sync bytes spaced 188 bytes apart
            val tsLocal = findTsSyncOffset(window, winLen, startOffset = if (baseOffset == 0L) 1 else 0)
            if (tsLocal >= 0) {
                val totalStripped = baseOffset + tsLocal
                rememberStripOffset(uriKey, totalStripped)
                probeBuf = window
                probePos = tsLocal
                probeEnd = winLen
                onHeaderStripped?.invoke(totalStripped.toInt())
                return adjustLength(upstreamLen, totalStripped)
            }

            // Slide window forward keeping OVERLAP_BYTES so we never miss a sync sequence across chunks
            if (winLen > OVERLAP_BYTES) {
                val discard = winLen - OVERLAP_BYTES
                System.arraycopy(window, discard, window, 0, OVERLAP_BYTES)
                baseOffset += discard
                winLen = OVERLAP_BYTES
            }
        }

        // No MPEG-TS sync found within scan limit — reopen upstream at offset 0 so no bytes are lost
        val headHex = toHex(firstBuf, 0, min(16, firstFilled))
        val diag = buildString {
            append("img=$imageKind scanned=${baseOffset + winLen}B head=$headHex")
            if (eoiStreamPos >= 0L) append(" eoiAt=$eoiStreamPos afterEoi=$afterEoiHex")
        }
        onUnknownSegmentHeader?.invoke(diag)
        probeBuf = null
        probePos = 0
        probeEnd = 0
        runCatching { upstream.close() }
        return upstream.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val buf = probeBuf
        if (buf != null && probePos < probeEnd) {
            val toCopy = min(length, probeEnd - probePos)
            System.arraycopy(buf, probePos, buffer, offset, toCopy)
            probePos += toCopy
            if (probePos >= probeEnd) {
                probeBuf = null
            }
            return toCopy
        }
        return upstream.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): MutableMap<String, MutableList<String>> = upstream.responseHeaders

    override fun close() {
        probeBuf = null
        probePos = 0
        probeEnd = 0
        upstream.close()
    }

    private fun readFully(buf: ByteArray, startOffset: Int, maxLen: Int): Int {
        var total = 0
        while (total < maxLen) {
            val r = upstream.read(buf, startOffset + total, maxLen - total)
            if (r == C.RESULT_END_OF_INPUT || r <= 0) break
            total += r
        }
        return total
    }

    private fun rememberStripOffset(uriKey: String, offset: Long) {
        if (strippedOffsetCache.size >= 256) {
            val it = strippedOffsetCache.keys.iterator()
            var removed = 0
            while (it.hasNext() && removed < 32) {
                it.next()
                it.remove()
                removed++
            }
        }
        strippedOffsetCache[uriKey] = offset
    }

    private fun adjustLength(upstreamLen: Long, stripped: Long): Long {
        return if (upstreamLen == C.LENGTH_UNSET.toLong()) {
            C.LENGTH_UNSET.toLong()
        } else {
            (upstreamLen - stripped).coerceAtLeast(0L)
        }
    }

    private fun detectImageHeader(buf: ByteArray, len: Int): String? {
        if (len < 4) return null
        // JPEG: FF D8 FF
        if (buf[0] == 0xFF.toByte() && buf[1] == 0xD8.toByte() && buf[2] == 0xFF.toByte()) return "JPEG"
        // PNG: 89 50 4E 47
        if (buf[0] == 0x89.toByte() && buf[1] == 0x50.toByte() && buf[2] == 0x4E.toByte() && buf[3] == 0x47.toByte()) return "PNG"
        // GIF: GIF8
        if (matchesAscii(buf, len, 0, "GIF8")) return "GIF"
        // BMP: BM
        if (buf[0] == 0x42.toByte() && buf[1] == 0x4D.toByte()) return "BMP"
        // WebP: RIFF....WEBP
        if (len >= 12 && matchesAscii(buf, len, 0, "RIFF") && matchesAscii(buf, len, 8, "WEBP")) return "WEBP"
        return null
    }

    private fun findJpegEoi(buf: ByteArray, len: Int): Int {
        for (i in 2 until len - 1) {
            if (buf[i] == 0xFF.toByte() && buf[i + 1] == 0xD9.toByte()) {
                return i
            }
        }
        return -1
    }

    private fun findTsSyncOffset(buf: ByteArray, len: Int, startOffset: Int): Int {
        val maxOffset4 = len - (TS_PACKET_SIZE * 3 + 1)
        if (maxOffset4 >= startOffset) {
            for (i in startOffset..maxOffset4) {
                if (buf[i] == TS_SYNC_BYTE &&
                    buf[i + TS_PACKET_SIZE] == TS_SYNC_BYTE &&
                    buf[i + TS_PACKET_SIZE * 2] == TS_SYNC_BYTE &&
                    buf[i + TS_PACKET_SIZE * 3] == TS_SYNC_BYTE
                ) {
                    return i
                }
            }
        }
        val maxOffset3 = len - (TS_PACKET_SIZE * 2 + 1)
        if (maxOffset3 >= startOffset) {
            for (i in startOffset..maxOffset3) {
                if (buf[i] == TS_SYNC_BYTE &&
                    buf[i + TS_PACKET_SIZE] == TS_SYNC_BYTE &&
                    buf[i + TS_PACKET_SIZE * 2] == TS_SYNC_BYTE
                ) {
                    return i
                }
            }
        }
        return -1
    }

    private fun isKnownCleanHeader(buf: ByteArray, len: Int): Boolean {
        if (len >= TS_PACKET_SIZE + 1 && buf[0] == TS_SYNC_BYTE && buf[TS_PACKET_SIZE] == TS_SYNC_BYTE) return true
        val start = if (len >= 3 && buf[0] == 0xEF.toByte() && buf[1] == 0xBB.toByte() && buf[2] == 0xBF.toByte()) 3 else 0
        if (matchesAscii(buf, len, start, "#EXTM3U") ||
            matchesAscii(buf, len, start, "<MPD") ||
            matchesAscii(buf, len, start, "<?xml") ||
            matchesAscii(buf, len, start, "WEBVTT")
        ) return true
        if (len >= 8 && (
                matchesAscii(buf, len, 4, "ftyp") ||
                matchesAscii(buf, len, 4, "styp") ||
                matchesAscii(buf, len, 4, "moof") ||
                matchesAscii(buf, len, 4, "moov")
            )
        ) return true
        // WebM / Matroska EBML header 1A 45 DF A3
        if (len >= 4 && buf[0] == 0x1A.toByte() && buf[1] == 0x45.toByte() && buf[2] == 0xDF.toByte() && buf[3] == 0xA3.toByte()) return true
        return false
    }

    private fun matchesAscii(buf: ByteArray, len: Int, offset: Int, text: String): Boolean {
        if (offset + text.length > len) return false
        for (i in text.indices) {
            if (buf[offset + i].toInt().toChar() != text[i]) return false
        }
        return true
    }

    private fun toHex(buf: ByteArray, offset: Int, count: Int): String {
        val end = min(buf.size, offset + count)
        return buildString {
            for (i in offset until end) {
                if (i > offset) append(' ')
                append("%02X".format(buf[i]))
            }
        }
    }

    class Factory(
        private val upstreamFactory: DataSource.Factory,
        private val onHeaderStripped: ((strippedBytes: Int) -> Unit)? = null,
        private val onUnknownSegmentHeader: ((diagnostic: String) -> Unit)? = null,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource {
            return TsSyncStrippingDataSource(
                upstream = upstreamFactory.createDataSource(),
                onHeaderStripped = onHeaderStripped,
                onUnknownSegmentHeader = onUnknownSegmentHeader,
            )
        }
    }
}
