package com.substream.browser.subtitle

/**
 * Pure-Kotlin boundary deduplicator for overlapping Whisper audio chunks.
 * Trims the longest matching 1..6 word overlap between the tail of the previous cue and head of the next.
 */
object WhisperCueDeduplicator {
    private val WS = Regex("""\s+""")

    fun trimLeadingOverlap(previousText: String, nextText: String, maxOverlapWords: Int = 6): String {
        val prevWords = previousText.trim().split(WS).filter { it.isNotEmpty() }
        val nextWords = nextText.trim().split(WS).filter { it.isNotEmpty() }
        if (prevWords.isEmpty() || nextWords.isEmpty()) return nextText.trim()

        val limit = minOf(maxOverlapWords, prevWords.size, nextWords.size)
        for (k in limit downTo 1) {
            val prevTail = prevWords.takeLast(k).map { normalizeWord(it) }
            val nextHead = nextWords.take(k).map { normalizeWord(it) }
            if (prevTail == nextHead) {
                return nextWords.drop(k).joinToString(" ")
            }
        }
        return nextText.trim()
    }

    data class TimedDedupResult(val text: String, val startMs: Long, val trimmedRatio: Double)

    /**
     * Trims overlapping leading words AND advances [nextStartMs] proportionally,
     * clamped to >= [previousEndMs] so deduplicated cues never fire early.
     */
    fun trimLeadingOverlapTimed(
        previousText: String,
        previousEndMs: Long,
        nextText: String,
        nextStartMs: Long,
        nextEndMs: Long,
        maxOverlapWords: Int = 6,
    ): TimedDedupResult {
        val prevWords = previousText.trim().split(WS).filter { it.isNotEmpty() }
        val nextWords = nextText.trim().split(WS).filter { it.isNotEmpty() }
        if (prevWords.isEmpty() || nextWords.isEmpty()) {
            return TimedDedupResult(nextText.trim(), nextStartMs.coerceAtLeast(previousEndMs), 0.0)
        }
        val limit = minOf(maxOverlapWords, prevWords.size, nextWords.size)
        for (k in limit downTo 1) {
            val prevTail = prevWords.takeLast(k).map { normalizeWord(it) }
            val nextHead = nextWords.take(k).map { normalizeWord(it) }
            if (prevTail == nextHead) {
                val ratio = k.toDouble() / nextWords.size.toDouble()
                val dur = (nextEndMs - nextStartMs).coerceAtLeast(0L)
                val advanced = nextStartMs + (dur * ratio).toLong()
                val clamped = maxOf(advanced, previousEndMs).coerceAtMost(nextEndMs.coerceAtLeast(previousEndMs))
                return TimedDedupResult(nextWords.drop(k).joinToString(" "), clamped, ratio)
            }
        }
        return TimedDedupResult(nextText.trim(), nextStartMs.coerceAtLeast(previousEndMs), 0.0)
    }

    data class SplitCue(val startMs: Long, val endMs: Long, val text: String)

    private val CLAUSE_SPLIT_RE = Regex("""(?<=[,.;:!?،؛؟])\s+""")

    /**
     * Splits any Whisper segment exceeding [maxDurationMs] or [maxChars] at punctuation
     * or word boundaries, allocating timestamps proportionally by character count.
     */
    fun splitLongSegment(
        startMs: Long,
        endMs: Long,
        text: String,
        maxDurationMs: Long = 6_500L,
        maxChars: Int = 84,
    ): List<SplitCue> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()
        val totalDur = (endMs - startMs).coerceAtLeast(1L)
        if (totalDur <= maxDurationMs && clean.length <= maxChars) {
            return listOf(SplitCue(startMs, endMs, clean))
        }
        val pieces = mutableListOf<String>()
        val targetParts = maxOf(
            ((totalDur + maxDurationMs - 1L) / maxDurationMs).toInt(),
            (clean.length + maxChars - 1) / maxChars,
            2,
        )
        val idealLen = (clean.length / targetParts).coerceIn(20, maxChars)
        fun pushSplit(chunk: String) {
            val trimmed = chunk.trim()
            if (trimmed.isEmpty()) return
            if (trimmed.length <= maxChars) {
                pieces += trimmed
                return
            }
            val words = trimmed.split(WS).filter { it.isNotEmpty() }
            if (words.size <= 1) {
                pieces += trimmed.chunked(maxChars)
                return
            }
            val cur = StringBuilder()
            for (w in words) {
                val nextLen = if (cur.isEmpty()) w.length else cur.length + 1 + w.length
                if (cur.isNotEmpty() && nextLen > idealLen.coerceAtMost(maxChars)) {
                    pieces += cur.toString()
                    cur.setLength(0)
                }
                if (cur.isNotEmpty()) cur.append(' ')
                cur.append(w)
            }
            if (cur.isNotEmpty()) pieces += cur.toString()
        }
        val clauses = clean.split(CLAUSE_SPLIT_RE).map { it.trim() }.filter { it.isNotEmpty() }
        if (clauses.size >= targetParts) {
            val merged = StringBuilder()
            for (cl in clauses) {
                val candLen = if (merged.isEmpty()) cl.length else merged.length + 1 + cl.length
                if (merged.isNotEmpty() && candLen > idealLen.coerceAtMost(maxChars)) {
                    pushSplit(merged.toString())
                    merged.setLength(0)
                }
                if (merged.isNotEmpty()) merged.append(' ')
                merged.append(cl)
            }
            if (merged.isNotEmpty()) pushSplit(merged.toString())
        } else {
            pushSplit(clean)
        }
        if (pieces.size <= 1) return listOf(SplitCue(startMs, endMs, clean))
        val totalChars = pieces.sumOf { it.length }.coerceAtLeast(1)
        var cursor = startMs
        return pieces.mapIndexed { idx, part ->
            val partDur = if (idx == pieces.lastIndex) {
                (endMs - cursor).coerceAtLeast(1L)
            } else {
                ((totalDur * part.length.toLong()) / totalChars.toLong()).coerceIn(1L, maxDurationMs)
            }
            val nextEnd = if (idx == pieces.lastIndex) endMs else (cursor + partDur).coerceAtMost(endMs)
            val cue = SplitCue(cursor, nextEnd, part)
            cursor = nextEnd
            cue
        }
    }

    private fun normalizeWord(word: String): String =
        word.lowercase().trim(',', '.', '?', '!', ';', ':', '"', '\'')
}
