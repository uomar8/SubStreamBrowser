package com.substream.browser.data

import org.libtorrent4j.Priority
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer

sealed class Mp4Readiness {
    data object NotMp4 : Mp4Readiness()
    data class FastStart(val moovEndOffset: Long, val moovOffset: Long) : Mp4Readiness()
    data class TrailingMoov(val moovStartOffset: Long) : Mp4Readiness()
    data object NeedMoreHeadBytes : Mp4Readiness()
}

data class ContainerReadiness(val ready: Boolean, val durationSec: Double = 0.0)

object Mp4HeaderInspector {
    private val MP4_EXTS = setOf("mp4", "m4v", "mov")

    fun inspect(file: File, availableHeadBytes: Long): Mp4Readiness {
        if (!file.exists() || availableHeadBytes < 8L) return Mp4Readiness.NeedMoreHeadBytes
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                var pos = 0L
                var sawFtyp = false
                val header = ByteArray(16)
                val fileLen = raf.length()
                val limit = minOf(availableHeadBytes, fileLen)
                while (pos + 8L <= limit) {
                    raf.seek(pos)
                    if (raf.read(header, 0, 8) < 8) return@use Mp4Readiness.NeedMoreHeadBytes
                    var size = ByteBuffer.wrap(header, 0, 4).int.toLong() and 0xFFFFFFFFL
                    val type = String(header, 4, 4, Charsets.US_ASCII)
                    if (size == 1L) {
                        if (pos + 16L > limit) return@use Mp4Readiness.NeedMoreHeadBytes
                        if (raf.read(header, 8, 8) < 8) return@use Mp4Readiness.NeedMoreHeadBytes
                        size = ByteBuffer.wrap(header, 8, 8).long
                    } else if (size == 0L) {
                        size = fileLen - pos
                    }
                    if (size < 8L) break
                    when (type) {
                        "ftyp" -> sawFtyp = true
                        "moov" -> return@use Mp4Readiness.FastStart(moovEndOffset = pos + size, moovOffset = pos)
                        "mdat" -> if (sawFtyp) return@use Mp4Readiness.TrailingMoov(moovStartOffset = pos + size)
                    }
                    pos += size
                }
                if (sawFtyp) Mp4Readiness.NeedMoreHeadBytes else Mp4Readiness.NotMp4
            }
        }.getOrDefault(Mp4Readiness.NotMp4)
    }

    fun readMvhdDurationSec(file: File, moovOffset: Long, maxEnd: Long): Double = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            var pos = moovOffset + 8L
            val hdr = ByteArray(32)
            while (pos + 8L <= maxEnd && pos + 8L <= raf.length()) {
                raf.seek(pos)
                if (raf.read(hdr, 0, 8) < 8) break
                val boxSize = ByteBuffer.wrap(hdr, 0, 4).int.toLong() and 0xFFFFFFFFL
                val type = String(hdr, 4, 4, Charsets.US_ASCII)
                if (boxSize < 8L) break
                if (type == "mvhd" && pos + 28L <= raf.length()) {
                    raf.seek(pos + 8L)
                    val avail = raf.read(hdr, 0, 32)
                    if (avail < 20) break
                    val version = hdr[0].toInt() and 0xFF
                    return@use if (version == 1 && avail >= 32) {
                        val timescale = ByteBuffer.wrap(hdr, 20, 4).int.toLong() and 0xFFFFFFFFL
                        val duration = ByteBuffer.wrap(hdr, 24, 8).long
                        if (timescale > 0L && duration > 0L) duration.toDouble() / timescale.toDouble() else 0.0
                    } else {
                        val timescale = ByteBuffer.wrap(hdr, 12, 4).int.toLong() and 0xFFFFFFFFL
                        val duration = ByteBuffer.wrap(hdr, 16, 4).int.toLong() and 0xFFFFFFFFL
                        if (timescale > 0L && duration > 0L) duration.toDouble() / timescale.toDouble() else 0.0
                    }
                }
                pos += boxSize
            }
            0.0
        }
    }.getOrDefault(0.0)

    fun pinHeadTailPieces(handle: TorrentHandle, ti: TorrentInfo, fileIndex: Int, fileSize: Long) {
        val totalPieces = ti.numPieces()
        val headPiece = runCatching { ti.mapFile(fileIndex, 0L, 1).piece() }.getOrNull()
        val tailPiece = runCatching { ti.mapFile(fileIndex, maxOf(0L, fileSize - 1024L), 1).piece() }.getOrNull()
        if (headPiece != null && tailPiece != null && tailPiece >= headPiece) {
            val pinCount = ((tailPiece - headPiece + 1) / 100).coerceIn(2, 12)
            for (p in headPiece..minOf(totalPieces - 1, headPiece + pinCount - 1)) {
                runCatching { handle.piecePriority(p, Priority.TOP_PRIORITY); handle.setPieceDeadline(p, 0) }
            }
            for (p in maxOf(0, tailPiece - pinCount + 1)..minOf(totalPieces - 1, tailPiece)) {
                runCatching { handle.piecePriority(p, Priority.TOP_PRIORITY); handle.setPieceDeadline(p, 0) }
            }
        }
    }

    fun checkContainerReady(
        file: File,
        fileIndex: Int,
        fileSize: Long,
        ext: String,
        headPiece: Int?,
        tailPiece: Int?,
        handle: TorrentHandle,
        ti: TorrentInfo,
    ): ContainerReadiness {
        if (headPiece == null) return ContainerReadiness(ready = true)
        val pieceLen = ti.pieceLength().toLong().coerceAtLeast(16_384L)
        val totalPieces = ti.numPieces()
        var contiguousPieces = 0
        val maxScan = minOf(totalPieces - 1, headPiece + 16)
        for (p in headPiece..maxScan) {
            if (runCatching { handle.havePiece(p) }.getOrDefault(false)) contiguousPieces++ else break
        }
        if (contiguousPieces == 0) return ContainerReadiness(ready = false)
        if (ext !in MP4_EXTS) return ContainerReadiness(ready = true)
        val availHeadBytes = contiguousPieces * pieceLen
        return when (val r = inspect(file, availHeadBytes)) {
            is Mp4Readiness.NotMp4 -> ContainerReadiness(ready = true)
            is Mp4Readiness.FastStart -> {
                val endOffset = (r.moovEndOffset - 1L).coerceIn(0L, maxOf(0L, fileSize - 1L))
                val moovEndPiece = runCatching { ti.mapFile(fileIndex, endOffset, 1).piece() }.getOrDefault(headPiece)
                var allReady = true
                for (p in headPiece..minOf(totalPieces - 1, moovEndPiece)) {
                    if (!runCatching { handle.havePiece(p) }.getOrDefault(false)) {
                        runCatching { handle.piecePriority(p, Priority.TOP_PRIORITY); handle.setPieceDeadline(p, 0) }
                        allReady = false
                    }
                }
                val dur = if (allReady) readMvhdDurationSec(file, r.moovOffset, minOf(fileSize, r.moovEndOffset)) else 0.0
                ContainerReadiness(ready = allReady, durationSec = dur)
            }
            is Mp4Readiness.TrailingMoov -> {
                if (r.moovStartOffset >= fileSize) return ContainerReadiness(ready = true)
                val startPiece = runCatching {
                    ti.mapFile(fileIndex, r.moovStartOffset.coerceIn(0L, maxOf(0L, fileSize - 1L)), 1).piece()
                }.getOrDefault(tailPiece ?: headPiece)
                val endPiece = minOf(totalPieces - 1, tailPiece ?: startPiece)
                val cappedEnd = minOf(endPiece, startPiece + 24)
                var allReady = true
                for (p in startPiece..cappedEnd) {
                    if (!runCatching { handle.havePiece(p) }.getOrDefault(false)) {
                        runCatching { handle.piecePriority(p, Priority.TOP_PRIORITY); handle.setPieceDeadline(p, 0) }
                        allReady = false
                    }
                }
                val dur = if (allReady) readMvhdDurationSec(file, r.moovStartOffset, fileSize) else 0.0
                ContainerReadiness(ready = allReady, durationSec = dur)
            }
            is Mp4Readiness.NeedMoreHeadBytes -> {
                val nextPiece = headPiece + contiguousPieces
                if (nextPiece < totalPieces) {
                    runCatching { handle.piecePriority(nextPiece, Priority.TOP_PRIORITY); handle.setPieceDeadline(nextPiece, 0) }
                }
                ContainerReadiness(ready = false)
            }
        }
    }
}
