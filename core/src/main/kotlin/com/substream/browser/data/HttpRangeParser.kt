package com.substream.browser.data

sealed interface RangeParseResult {
    data class Valid(val start: Long, val endInclusive: Long) : RangeParseResult
    data object FullContent : RangeParseResult
    data object Unsatisfiable : RangeParseResult
}

/** Pure-Kotlin HTTP `Range: bytes=...` parser supporting open-ended, closed, and suffix ranges. */
object HttpRangeParser {
    fun parseByteRange(header: String?, totalLength: Long): RangeParseResult {
        if (header.isNullOrBlank()) return RangeParseResult.FullContent
        if (totalLength <= 0L) return RangeParseResult.Unsatisfiable
        val trimmed = header.trim()
        if (!trimmed.startsWith("bytes=", ignoreCase = true)) return RangeParseResult.FullContent
        val spec = trimmed.substringAfter('=').substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return RangeParseResult.Unsatisfiable
        val startPart = spec.substring(0, dash).trim()
        val endPart = spec.substring(dash + 1).trim()
        return when {
            startPart.isEmpty() -> {
                val suffix = endPart.toLongOrNull()?.takeIf { it > 0L } ?: return RangeParseResult.Unsatisfiable
                RangeParseResult.Valid((totalLength - suffix).coerceAtLeast(0L), totalLength - 1L)
            }
            endPart.isEmpty() -> {
                val start = startPart.toLongOrNull() ?: return RangeParseResult.Unsatisfiable
                if (start !in 0 until totalLength) RangeParseResult.Unsatisfiable
                else RangeParseResult.Valid(start, totalLength - 1L)
            }
            else -> {
                val start = startPart.toLongOrNull() ?: return RangeParseResult.Unsatisfiable
                val end = endPart.toLongOrNull() ?: return RangeParseResult.Unsatisfiable
                if (start < 0L || start > end || start >= totalLength) RangeParseResult.Unsatisfiable
                else RangeParseResult.Valid(start, end.coerceAtMost(totalLength - 1L))
            }
        }
    }
}
