package com.substream.browser.subtitle

import java.nio.ByteBuffer
import java.nio.ByteOrder

data class WavMetadata(
    val audioFormat: Int,
    val channels: Int,
    val sampleRate: Int,
    val bitsPerSample: Int,
    val dataOffset: Int,
    val dataSize: Int,
) {
    val frameBytes: Int get() = (channels * (bitsPerSample / 8)).coerceAtLeast(1)
    val bytesPerSec: Int get() = (sampleRate * frameBytes).coerceAtLeast(1)
    val durationMs: Long get() = ((dataSize.toLong() * 1000L) / bytesPerSec.toLong()).coerceAtLeast(0L)
}

/**
 * Strict Microsoft RIFF/WAVE parser with zero `dataOffset = 44` guessing.
 * Honors mandatory 2-byte even chunk padding (`size + (size and 1)`) and
 * `0xFFFFFFFF` streaming sentinels, and fails explicitly if `fmt ` or `data` is missing.
 */
object WavParser {

    fun parseHeader(bytes: ByteArray): Result<WavMetadata> {
        if (bytes.size < 12) return Result.failure(IllegalArgumentException("WAV truncated (< 12 bytes)"))
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun tagAt(pos: Int): String = String(bytes, pos, 4, Charsets.US_ASCII)
        if (tagAt(0) != "RIFF" || tagAt(8) != "WAVE") {
            return Result.failure(IllegalArgumentException("Not a RIFF/WAVE header"))
        }

        var offset = 12
        var fmtFound = false
        var audioFormat = 0
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0

        while (offset + 8 <= bytes.size) {
            val id = tagAt(offset)
            val rawSize = buf.getInt(offset + 4).toLong() and 0xFFFFFFFFL
            val payloadStart = offset + 8

            when (id) {
                "fmt " -> {
                    if (rawSize < 16L || payloadStart + 16 > bytes.size) {
                        return Result.failure(IllegalArgumentException("Truncated fmt chunk"))
                    }
                    audioFormat = buf.getShort(payloadStart).toInt() and 0xFFFF
                    channels = buf.getShort(payloadStart + 2).toInt() and 0xFFFF
                    sampleRate = buf.getInt(payloadStart + 4)
                    bitsPerSample = buf.getShort(payloadStart + 14).toInt() and 0xFFFF
                    if (channels <= 0 || sampleRate <= 0 || bitsPerSample <= 0) {
                        return Result.failure(IllegalArgumentException("Invalid fmt parameters"))
                    }
                    fmtFound = true
                }
                "data" -> {
                    if (!fmtFound) return Result.failure(IllegalArgumentException("data chunk before fmt"))
                    val available = (bytes.size - payloadStart).toLong()
                    val actualSize = if (rawSize == 0xFFFFFFFFL || rawSize > available) available else rawSize
                    return Result.success(
                        WavMetadata(audioFormat, channels, sampleRate, bitsPerSample, payloadStart, actualSize.toInt()),
                    )
                }
            }
            val next = payloadStart + rawSize + (rawSize and 1L)
            if (next <= offset || next > bytes.size) break
            offset = next.toInt()
        }
        return Result.failure(IllegalArgumentException("Missing required WAV 'data' chunk"))
    }

    /** Writes a clean canonical 44-byte RIFF/WAVE PCM file trimmed to [maxMs]. */
    fun buildCanonicalWav(sourceBytes: ByteArray, meta: WavMetadata, maxMs: Long): ByteArray {
        val frameBytes = meta.frameBytes
        val bytesPerSec = meta.bytesPerSec
        val wantBytes = ((bytesPerSec.toLong() * maxMs) / 1000L).toInt().coerceIn(0, meta.dataSize)
        val alignedLen = (wantBytes / frameBytes) * frameBytes
        val out = ByteArray(44 + alignedLen)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        out[0] = 'R'.code.toByte(); out[1] = 'I'.code.toByte(); out[2] = 'F'.code.toByte(); out[3] = 'F'.code.toByte()
        bb.putInt(4, 36 + alignedLen)
        out[8] = 'W'.code.toByte(); out[9] = 'A'.code.toByte(); out[10] = 'V'.code.toByte(); out[11] = 'E'.code.toByte()
        out[12] = 'f'.code.toByte(); out[13] = 'm'.code.toByte(); out[14] = 't'.code.toByte(); out[15] = ' '.code.toByte()
        bb.putInt(16, 16)
        bb.putShort(20, meta.audioFormat.toShort())
        bb.putShort(22, meta.channels.toShort())
        bb.putInt(24, meta.sampleRate)
        bb.putInt(28, bytesPerSec)
        bb.putShort(32, frameBytes.toShort())
        bb.putShort(34, meta.bitsPerSample.toShort())
        out[36] = 'd'.code.toByte(); out[37] = 'a'.code.toByte(); out[38] = 't'.code.toByte(); out[39] = 'a'.code.toByte()
        bb.putInt(40, alignedLen)
        if (alignedLen > 0 && meta.dataOffset + alignedLen <= sourceBytes.size) {
            System.arraycopy(sourceBytes, meta.dataOffset, out, 44, alignedLen)
        }
        return out
    }
}
