package com.substream.browser.subtitle

import com.substream.browser.model.SubtitleCue

/**
 * Cleans subtitle cues before display/translation:
 * - Strips noisy ASS override tags ({\an8}) and HTML tags (<i>, <font>, etc.)
 * - Optionally filters common watermark/VIP spam cues
 * - Balances long translated lines into clean 2-line blocks for mobile readability
 */
object SubtitleCleaner {

    private val ASS_TAG_RE = Regex("""\{\\[^}]*\}""")
    private val HTML_TAG_RE = Regex("""</?(?:i|b|u|font|c|v|ruby|rt|span|div)[^>]*>""", RegexOption.IGNORE_CASE)
    private val MULTI_SPACE_RE = Regex("""[ \t]{2,}""")

    private val AD_PATTERNS = listOf(
        Regex("""support us and become vip""", RegexOption.IGNORE_CASE),
        Regex("""become vip member""", RegexOption.IGNORE_CASE),
        Regex("""opensubtitles\.(?:org|com)""", RegexOption.IGNORE_CASE),
        Regex("""advertise your product""", RegexOption.IGNORE_CASE),
        Regex("""subtitles?\s+by\s+""", RegexOption.IGNORE_CASE),
        Regex("""sync(?:ed)?\s*(?:&|and)\s*correct(?:ions|ed)\s+by""", RegexOption.IGNORE_CASE),
        Regex("""captioning\s+provided\s+by""", RegexOption.IGNORE_CASE),
        Regex("""downloaded\s+from\s+""", RegexOption.IGNORE_CASE),
        Regex("""subscene\.com|yifysubtitles|subdl\.com|addic7ed""", RegexOption.IGNORE_CASE),
    )

    fun cleanText(raw: String): String {
        val noAss = ASS_TAG_RE.replace(raw, "")
        val noHtml = HTML_TAG_RE.replace(noAss, "")
            .replace("\\N", "\n")
            .replace("\\n", "\n")
        return noHtml.lines()
            .map { MULTI_SPACE_RE.replace(it.trim(), " ") }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    fun isSpamCue(text: String): Boolean {
        if (text.isBlank()) return true
        return AD_PATTERNS.any { it.containsMatchIn(text) }
    }

    fun cleanCues(cues: List<SubtitleCue>, removeAds: Boolean): List<SubtitleCue> {
        val cleaned = mutableListOf<SubtitleCue>()
        for (cue in cues) {
            val text = cleanText(cue.text)
            if (text.isBlank()) continue
            if (removeAds && isSpamCue(text)) continue
            cleaned.add(
                cue.copy(
                    index = cleaned.size,
                    text = text,
                ),
            )
        }
        return cleaned
    }

    private val SPEAKER_PREFIX_RE = Regex("""^(\[[^\]]{1,24}\]\s*:?\s*|\([^)]{1,24}\)\s*:?\s*|[A-Z][A-Z0-9 ._-]{1,18}:\s+)""")

    /**
     * Separates an optional speaker tag (e.g. "[John]: ", "MARIA: ") from dialogue so
     * translators keep the speaker prefix intact instead of mangling it.
     */
    fun splitSpeakerPrefix(text: String): Pair<String, String> {
        val m = SPEAKER_PREFIX_RE.find(text) ?: return "" to text
        val prefix = m.value
        val body = text.substring(prefix.length).trim()
        return if (body.isNotEmpty()) prefix to body else "" to text
    }

    /**
     * Fixes overlapping timestamps and ultra-short flashing cues (< 700ms).
     * Returns the fixed cue list and the number of cues repaired.
     */
    fun lintTimings(cues: List<SubtitleCue>): Pair<List<SubtitleCue>, Int> {
        if (cues.isEmpty()) return cues to 0
        val sorted = cues.sortedBy { it.startMs }
        val out = ArrayList<SubtitleCue>(sorted.size)
        var fixedCount = 0
        for (i in sorted.indices) {
            val cur = sorted[i]
            val nextStart = if (i + 1 < sorted.size) sorted[i + 1].startMs else Long.MAX_VALUE
            var start = cur.startMs.coerceAtLeast(0L)
            var end = cur.endMs.coerceAtLeast(start + 250L)
            var changed = (start != cur.startMs || end != cur.endMs)

            // Resolve overlap strictly by shortening prev.endMs — NEVER push next.startMs forward/late
            if (nextStart < Long.MAX_VALUE && end > nextStart) {
                end = (nextStart - 20L).coerceAtLeast(start + 250L)
                changed = true
            }
            // Extend ultra-short flashing cues (< 700ms) when room exists
            if (end - start < 700L) {
                val maxEnd = if (nextStart < Long.MAX_VALUE) (nextStart - 40L) else (start + 1400L)
                val extended = (start + 1200L).coerceAtMost(maxEnd)
                if (extended > end) {
                    end = extended
                    changed = true
                }
            }
            if (changed) fixedCount++
            out.add(cur.copy(index = i, startMs = start, endMs = end))
        }
        return out to fixedCount
    }

    /**
     * Scales subtitle timestamps for frame-rate drift conversion (e.g. 23.976 <-> 25.0 fps).
     */
    fun convertFps(cues: List<SubtitleCue>, fromFps: Double, toFps: Double): List<SubtitleCue> {
        if (cues.isEmpty() || fromFps <= 0.0 || toFps <= 0.0) return cues
        val factor = fromFps / toFps
        return cues.mapIndexed { idx, cue ->
            val newStart = (cue.startMs * factor).toLong().coerceAtLeast(0L)
            val newEnd = (cue.endMs * factor).toLong().coerceAtLeast(newStart + 250L)
            cue.copy(index = idx, startMs = newStart, endMs = newEnd)
        }
    }

    /**
     * Wraps a single long translated line (> maxLineChars) into two visually balanced lines
     * at the word boundary closest to the middle. Works for both LTR and RTL (Arabic) scripts.
     */
    fun balanceLines(text: String, maxLineChars: Int = 44): String {
        val trimmed = text.trim()
        if (trimmed.contains('\n') || trimmed.length <= maxLineChars) return trimmed
        val words = trimmed.split(' ').filter { it.isNotEmpty() }
        if (words.size < 4) return trimmed

        val mid = trimmed.length / 2
        var bestSplit = -1
        var bestDist = Int.MAX_VALUE
        var runningLen = 0
        for (i in 0 until words.size - 1) {
            runningLen += words[i].length + if (i > 0) 1 else 0
            val dist = kotlin.math.abs(runningLen - mid)
            if (dist < bestDist) {
                bestDist = dist
                bestSplit = i + 1
            }
        }
        if (bestSplit <= 0 || bestSplit >= words.size) return trimmed
        val line1 = words.subList(0, bestSplit).joinToString(" ")
        val line2 = words.subList(bestSplit, words.size).joinToString(" ")
        return "$line1\n$line2"
    }
}
