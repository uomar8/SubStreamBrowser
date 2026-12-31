package com.substream.browser.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-Kotlin work-stealing parallel HTTP Range downloader (4 MB slices across 4–6 workers)
 * with per-slice retries so fast connections pick up work from slow ones.
 * Falls back cleanly (returns false) if the server does not advertise Accept-Ranges: bytes
 * or if the file is < 10 MB.
 */
object ParallelRangeDownloader {

    private const val MIN_PARALLEL_BYTES = 10L * 1024L * 1024L
    private const val SLICE_BYTES = 4L * 1024L * 1024L

    suspend fun tryDownload(
        client: OkHttpClient,
        url: String,
        destPart: File,
        headers: Map<String, String> = emptyMap(),
        onProgress: (downloadedBytes: Long, totalBytes: Long, mbPerSec: Double) -> Unit,
    ): Boolean {
        val (totalLen, supportsRange) = probeContentLength(client, url, headers)
        if (!supportsRange || totalLen < MIN_PARALLEL_BYTES) return false

        RandomAccessFile(destPart, "rw").use { raf -> raf.setLength(totalLen) }
        val totalWritten = AtomicLong(0L)
        val startMs = System.currentTimeMillis()
        val lastReportMs = AtomicLong(0L)
        val totalSlices = ((totalLen + SLICE_BYTES - 1L) / SLICE_BYTES).toInt()
        val nextSlice = AtomicInteger(0)
        val workers = if (totalLen >= 50L * 1024L * 1024L) 6 else 4

        return runCatching {
            coroutineScope {
                val jobs = (0 until workers).map {
                    async(Dispatchers.IO) {
                        RandomAccessFile(destPart, "rw").use { raf ->
                            val bufSize = if (com.substream.browser.ai.DeviceAiProfiler.cachedProfile?.tier == com.substream.browser.ai.DeviceAiTier.LOW) 64 * 1024 else 128 * 1024
                            val buf = ByteArray(bufSize)
                            while (isActive) {
                                val sliceIdx = nextSlice.getAndIncrement()
                                if (sliceIdx >= totalSlices) break
                                val start = sliceIdx * SLICE_BYTES
                                val end = minOf(totalLen - 1L, start + SLICE_BYTES - 1L)
                                downloadSliceWithRetry(client, url, headers, raf, start, end, buf) { bytesRead ->
                                    val done = totalWritten.addAndGet(bytesRead.toLong())
                                    val now = System.currentTimeMillis()
                                    val prev = lastReportMs.get()
                                    if (now - prev >= 400L && lastReportMs.compareAndSet(prev, now)) {
                                        val sec = ((now - startMs).coerceAtLeast(500L)) / 1000.0
                                        val mbps = (done / (1024.0 * 1024.0)) / sec
                                        onProgress(done, totalLen, mbps)
                                    }
                                }
                            }
                        }
                    }
                }
                jobs.awaitAll()
            }
            if (totalWritten.get() >= totalLen) true else {
                runCatching { destPart.delete() }
                false
            }
        }.getOrElse { e ->
            runCatching { destPart.delete() }
            if (e is kotlinx.coroutines.CancellationException) throw e
            false
        }
    }

    private suspend fun downloadSliceWithRetry(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>,
        raf: RandomAccessFile,
        start: Long,
        end: Long,
        buf: ByteArray,
        onBytes: (Int) -> Unit,
    ) {
        var attempt = 0
        var offset = start
        while (offset <= end) {
            try {
                val rb = Request.Builder().url(url).header("Range", "bytes=$offset-$end")
                headers.forEach { (k, v) -> rb.header(k, v) }
                client.newCall(rb.build()).execute().use { resp ->
                    if (resp.code == 429 || resp.code == 503) {
                        val retryAfterMs = resp.header("Retry-After")?.trim()?.toLongOrNull()?.times(1000L)
                        throw RetryableHttpException(resp.code, retryAfterMs)
                    }
                    if (resp.code in 400..499 && resp.code != 408) {
                        throw PermanentHttpException("Permanent HTTP ${resp.code}")
                    }
                    if (resp.code != 206) error("Expected HTTP 206, got ${resp.code}")
                    val body = resp.body ?: error("Empty range body")
                    raf.seek(offset)
                    body.byteStream().use { input ->
                        while (offset <= end) {
                            kotlinx.coroutines.currentCoroutineContext().let { if (!it.isActive) throw kotlinx.coroutines.CancellationException() }
                            val read = input.read(buf)
                            if (read <= 0) break
                            raf.write(buf, 0, read)
                            offset += read
                            onBytes(read)
                        }
                    }
                    if (offset <= end) {
                        throw java.io.IOException("Truncated 206 range at $offset/$end")
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException || e is PermanentHttpException || attempt >= 2) throw e
                attempt++
                val waitMs = ((e as? RetryableHttpException)?.retryAfterMs ?: ((250L shl attempt) + (0..250).random())).coerceAtMost(15_000L)
                delay(waitMs)
            }
        }
    }

    private class PermanentHttpException(message: String) : java.io.IOException(message)
    private class RetryableHttpException(code: Int, val retryAfterMs: Long?) : java.io.IOException("Retryable HTTP $code")

    private fun probeContentLength(client: OkHttpClient, url: String, headers: Map<String, String>): Pair<Long, Boolean> {
        val hb = Request.Builder().url(url).head()
        headers.forEach { (k, v) -> hb.header(k, v) }
        val headRes = runCatching {
            client.newCall(hb.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val len = resp.header("Content-Length")?.toLongOrNull() ?: 0L
                val acceptRanges = resp.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                if (len > 0L && acceptRanges) len to true else null
            }
        }.getOrNull()
        if (headRes != null) return headRes
        val rb = Request.Builder().url(url).header("Range", "bytes=0-0")
        headers.forEach { (k, v) -> rb.header(k, v) }
        return runCatching {
            client.newCall(rb.build()).execute().use { resp ->
                if (resp.code != 206) return@use 0L to false
                val total = resp.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: 0L
                (total to (total > 0L))
            }
        }.getOrDefault(0L to false)
    }
}
