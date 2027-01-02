package com.substream.browser.player

import java.net.URI

/**
 * Pure-Kotlin sorted interval set tracking already-translated media ranges
 * so seeking backward or reloading an expired signed URL costs zero AI compute.
 */
class CoveredIntervals {
    private val ranges = mutableListOf<LongRange>()

    fun markCovered(startMs: Long, endMs: Long) {
        if (endMs <= startMs) return
        val s = startMs.coerceAtLeast(0L)
        val e = endMs.coerceAtLeast(s)
        var mergedStart = s
        var mergedEnd = e
        val next = mutableListOf<LongRange>()
        var inserted = false
        for (r in ranges) {
            when {
                r.last < mergedStart - 1L -> next += r
                r.first > mergedEnd + 1L -> {
                    if (!inserted) {
                        next += mergedStart..mergedEnd
                        inserted = true
                    }
                    next += r
                }
                else -> {
                    mergedStart = minOf(mergedStart, r.first)
                    mergedEnd = maxOf(mergedEnd, r.last)
                }
            }
        }
        if (!inserted) next += mergedStart..mergedEnd
        ranges.clear()
        ranges.addAll(next)
    }

    fun isCovered(positionMs: Long): Boolean = ranges.any { positionMs in it }

    /** Returns the furthest contiguous covered timestamp starting at or before [fromMs]. */
    fun contiguousEndFrom(fromMs: Long): Long =
        ranges.firstOrNull { fromMs in it }?.last ?: fromMs

    fun snapshot(): List<LongRange> = ranges.toList()

    fun clear() = ranges.clear()

    companion object {
        /**
         * Strips expiring CDN query params (`?token=...&expires=...`) so cached
         * subtitle intervals survive signed-URL reloads after long pauses.
         */
        fun canonicalMediaKey(rawUrl: String, durationMs: Long = 0L): String {
            val base = runCatching {
                val u = URI(rawUrl.trim())
                val host = (u.host ?: "").lowercase()
                val path = (u.rawPath ?: "").trimEnd('/')
                if (host.isNotEmpty()) "$host$path" else rawUrl.substringBefore('?')
            }.getOrElse { rawUrl.substringBefore('?') }
            return if (durationMs > 0L) "$base|d=${durationMs / 1000L}" else base
        }
    }
}
