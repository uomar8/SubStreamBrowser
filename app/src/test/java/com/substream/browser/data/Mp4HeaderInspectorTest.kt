package com.substream.browser.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer

class Mp4HeaderInspectorTest {

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ByteBuffer.allocate(4).putInt(payload.size + 8).array())
        out.write(type.toByteArray(Charsets.US_ASCII))
        out.write(payload)
        return out.toByteArray()
    }

    private fun box64(type: String, payloadSize: Long): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ByteBuffer.allocate(4).putInt(1).array())
        out.write(type.toByteArray(Charsets.US_ASCII))
        out.write(ByteBuffer.allocate(8).putLong(payloadSize + 16L).array())
        return out.toByteArray()
    }

    private fun mvhdV0(timescale: Int, duration: Int): ByteArray {
        val payload = ByteArray(24)
        val bb = ByteBuffer.wrap(payload)
        bb.putInt(0) // version + flags
        bb.putInt(0) // creation_time
        bb.putInt(0) // modification_time
        bb.putInt(timescale)
        bb.putInt(duration)
        return box("mvhd", payload)
    }

    private fun mvhdV1(timescale: Int, duration: Long): ByteArray {
        val payload = ByteArray(32)
        val bb = ByteBuffer.wrap(payload)
        bb.putInt(0x01000000) // version 1
        bb.putLong(0L) // creation_time
        bb.putLong(0L) // modification_time
        bb.putInt(timescale)
        bb.putLong(duration)
        return box("mvhd", payload)
    }

    private fun withTempFile(bytes: ByteArray, block: (File) -> Unit) {
        val f = File.createTempFile("mp4test_", ".mp4")
        try {
            f.writeBytes(bytes)
            block(f)
        } finally {
            f.delete()
        }
    }

    @Test fun fastStart_detectedWithOffsets() {
        val ftyp = box("ftyp", ByteArray(8))
        val moov = box("moov", mvhdV0(timescale = 1000, duration = 60_000))
        val mdat = box("mdat", ByteArray(32))
        val bytes = ftyp + moov + mdat
        withTempFile(bytes) { f ->
            val r = Mp4HeaderInspector.inspect(f, bytes.size.toLong())
            assertTrue(r is Mp4Readiness.FastStart)
            val fs = r as Mp4Readiness.FastStart
            assertEquals(ftyp.size.toLong(), fs.moovOffset)
            assertEquals((ftyp.size + moov.size).toLong(), fs.moovEndOffset)
            val dur = Mp4HeaderInspector.readMvhdDurationSec(f, fs.moovOffset, fs.moovEndOffset)
            assertEquals(60.0, dur, 0.01)
        }
    }

    @Test fun trailingMoov_detectedWithExtended64BitMdat() {
        val ftyp = box("ftyp", ByteArray(8))
        val mdat = box64("mdat", 500_000L)
        val bytes = ftyp + mdat
        withTempFile(bytes) { f ->
            val r = Mp4HeaderInspector.inspect(f, bytes.size.toLong())
            assertTrue(r is Mp4Readiness.TrailingMoov)
            val tm = r as Mp4Readiness.TrailingMoov
            assertEquals(ftyp.size.toLong() + 500_016L, tm.moovStartOffset)
        }
    }

    @Test fun mvhdV1_reads64BitDuration() {
        val ftyp = box("ftyp", ByteArray(8))
        val moov = box("moov", mvhdV1(timescale = 90_000, duration = 90_000L * 125L))
        val bytes = ftyp + moov
        withTempFile(bytes) { f ->
            val dur = Mp4HeaderInspector.readMvhdDurationSec(f, ftyp.size.toLong(), bytes.size.toLong())
            assertEquals(125.0, dur, 0.01)
        }
    }

    @Test fun nonMp4_returnsNotMp4() {
        val mkvHeader = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0, 0, 0, 16, 0, 0, 0, 0)
        withTempFile(mkvHeader) { f ->
            assertEquals(Mp4Readiness.NotMp4, Mp4HeaderInspector.inspect(f, mkvHeader.size.toLong()))
        }
    }

    @Test fun truncatedFtyp_needsMoreHeadBytes() {
        val ftyp = box("ftyp", ByteArray(8))
        withTempFile(ftyp) { f ->
            assertEquals(Mp4Readiness.NeedMoreHeadBytes, Mp4HeaderInspector.inspect(f, ftyp.size.toLong()))
        }
    }
}
