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

    private fun normalizeWord(word: String): String =
        word.lowercase().trim(',', '.', '?', '!', ';', ':', '"', '\'')
}
