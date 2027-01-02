package com.substream.browser.subtitle

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class TimedCue(
    val startSec: Double,
    val endSec: Double,
    val text: String,
)

data class DualLineOutput(
    val skipped: Boolean,
    val src: String,
    val tr: String,
)

/**
 * Pure-Kotlin helpers for Gemma 4 Direct Audio Pro:
 * - Parses single-pass `[SKIP]` / `SRC:` / `TR:` dual-line responses
 * - Splits `TR:` into readable sub-cues snapped to deepest Silero/energy VAD valleys
 */
object VadValleyCueAligner {

    private const val FRAME_SEC = 0.032 // 512 samples @ 16 kHz

    fun parseDualLineOutput(raw: String): DualLineOutput {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.equals("[SKIP]", ignoreCase = true) || (trimmed.contains("[SKIP]", ignoreCase = true) && trimmed.length <= 16)) {
            return DualLineOutput(skipped = true, src = "", tr = "")
        }
        val normalized = trimmed
            .replace(Regex("""\s*\|\s*(?=(?:SRC|TR)\s*:)""", RegexOption.IGNORE_CASE), "\n")
        var src = ""
        var tr = ""
        for (line in normalized.lines()) {
            val l = line.trim()
            when {
                l.startsWith("SRC:", ignoreCase = true) -> {
                    val v = l.substringAfter(':').trim()
                    if (v.isNotEmpty()) src = v
                }
                l.startsWith("TR:", ignoreCase = true) -> {
                    val v = l.substringAfter(':').trim()
                    if (v.isNotEmpty()) tr = v
                }
            }
        }
        if (tr.isEmpty()) {
            val nonSrc = normalized.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("SRC:", ignoreCase = true) }
            tr = nonSrc.joinToString(" ").ifEmpty { normalized }
        }
        val labelRe = Regex("""\b(?:SRC|TR)\s*:\s*""", RegexOption.IGNORE_CASE)
        val cleanSrc = src.replace(labelRe, "").replace(Regex("""(\|\s*){2,}"""), "| ").trim(' ', '|')
        val cleanTr = tr.replace(labelRe, "").replace(Regex("""(\|\s*){2,}"""), "| ").trim(' ', '|')
        if (cleanTr.isEmpty() || cleanTr.equals("[SKIP]", ignoreCase = true)) {
            return DualLineOutput(skipped = true, src = "", tr = "")
        }
        return DualLineOutput(skipped = false, src = cleanSrc, tr = cleanTr)
    }

    private val NORM_RE = Regex("""[^\p{L}\p{N}\s]""")
    private val WS_RE = Regex("""\s+""")

    /**
     * Detects stuck LLM echo loops (exact/high-overlap repeats against recent cues,
     * or repeated identical segments inside a single response).
     */
    fun isRepetitiveHallucination(
        candidate: String,
        recentOutputs: List<String>,
    ): Boolean {
        val norm = candidate.replace("|", " ").replace(NORM_RE, " ").replace(WS_RE, " ").trim().lowercase()
        if (norm.length < 3) return false
        val parts = candidate.split('|').map { it.replace(NORM_RE, " ").replace(WS_RE, " ").trim().lowercase() }.filter { it.length >= 4 }
        if (parts.size >= 2 && parts.distinct().size < parts.size) return true
        val candTokens = norm.split(' ').filter { it.length >= 2 }.toSet()
        for (prev in recentOutputs) {
            val prevNorm = prev.replace("|", " ").replace(NORM_RE, " ").replace(WS_RE, " ").trim().lowercase()
            if (prevNorm.isEmpty()) continue
            if (norm == prevNorm) return true
            if (candTokens.size >= 3) {
                val prevTokens = prevNorm.split(' ').filter { it.length >= 2 }.toSet()
                if (prevTokens.size >= 3) {
                    val inter = candTokens.intersect(prevTokens).size
                    val union = candTokens.union(prevTokens).size
                    if (union > 0 && inter.toDouble() / union.toDouble() >= 0.78) return true
                }
            }
        }
        return false
    }

    data class AlignedResult(
        val cues: List<TimedCue>,
        val speechStartSec: Double,
        val speechEndSec: Double,
        val leadTrimMs: Long,
    )

    fun align(
        translatedText: String,
        clipStartSec: Double,
        clipEndSec: Double,
        vadProbs: FloatArray,
        maxCharsPerCue: Int = 46,
        minCueSec: Double = 1.1,
    ): List<TimedCue> = alignWithStats(translatedText, clipStartSec, clipEndSec, vadProbs, maxCharsPerCue, minCueSec).cues

    fun alignWithStats(
        translatedText: String,
        clipStartSec: Double,
        clipEndSec: Double,
        vadProbs: FloatArray,
        maxCharsPerCue: Int = 46,
        minCueSec: Double = 1.1,
    ): AlignedResult {
        val parts = splitIntoReadableClauses(translatedText, maxCharsPerCue)
        if (vadProbs.isEmpty()) {
            val single = parts.ifEmpty { listOf(translatedText.replace("|", " ").trim()) }
            val dur = max(0.25, clipEndSec - clipStartSec)
            val totalChars = single.sumOf { it.length }.coerceAtLeast(1)
            var t = clipStartSec
            val cues = single.mapIndexed { i, txt ->
                val end = if (i == single.lastIndex) clipEndSec else min(clipEndSec, t + dur * txt.length / totalChars)
                TimedCue(t, max(t + 0.1, end), txt).also { t = it.endSec }
            }
            return AlignedResult(cues, clipStartSec, clipEndSec, 0L)
        }

        // Symmetric 3-frame triangular smoothing [0.25, 0.5, 0.25] preserves true silence gradient
        val smoothed = FloatArray(vadProbs.size) { i ->
            val prev = if (i > 0) vadProbs[i - 1] else vadProbs[i]
            val next = if (i < vadProbs.lastIndex) vadProbs[i + 1] else vadProbs[i]
            (0.25f * prev + 0.5f * vadProbs[i] + 0.25f * next).coerceIn(0f, 1f)
        }

        // Adaptive threshold relative to noise floor (handles steady low BGM cleanly)
        val sorted = smoothed.sortedArray()
        val floor = sorted[(sorted.size * 0.15).toInt().coerceIn(0, sorted.lastIndex)]
        val peak = sorted.last()
        val activeThresh = max(0.30f, min(0.55f, floor + 0.35f * (peak - floor)))

        val firstSpeech = smoothed.indexOfFirst { it >= activeThresh }
        val lastSpeech = smoothed.indexOfLast { it >= activeThresh }
        val hasActive = firstSpeech >= 0 && lastSpeech >= firstSpeech
        val trimLo = if (hasActive) max(0, firstSpeech - 2) else 0
        val trimHi = if (hasActive) min(smoothed.lastIndex, lastSpeech + 3) else smoothed.lastIndex

        val effStartSec = (clipStartSec + trimLo * FRAME_SEC).coerceIn(clipStartSec, clipEndSec)
        val effEndSec = (clipStartSec + (trimHi + 1) * FRAME_SEC).coerceIn(min(clipEndSec, effStartSec + 0.25), clipEndSec)
        val leadTrimMs = ((effStartSec - clipStartSec) * 1000.0).toLong().coerceAtLeast(0L)

        if (parts.size <= 1) {
            return AlignedResult(
                cues = listOf(TimedCue(effStartSec, effEndSec, translatedText.replace("|", " ").trim())),
                speechStartSec = effStartSec,
                speechEndSec = effEndSec,
                leadTrimMs = leadTrimMs,
            )
        }

        val activeSlice = smoothed.copyOfRange(trimLo, trimHi + 1)
        val cumSpeech = DoubleArray(activeSlice.size)
        var acc = 0.0
        for (i in activeSlice.indices) {
            acc += activeSlice[i].toDouble()
            cumSpeech[i] = acc
        }
        val useProportionalFallback = acc <= 1e-6
        val totalSpeech = max(1e-6, acc)

        val totalChars = parts.sumOf { it.length }.coerceAtLeast(1)
        val starts = DoubleArray(parts.size)
        val ends = DoubleArray(parts.size)
        starts[0] = effStartSec
        var charsSoFar = 0
        val searchRadius = 22
        val pauseFrames = 25 // ~800ms interior silence gap

        for (p in 0 until parts.lastIndex) {
            charsSoFar += parts[p].length
            val ratio = charsSoFar.toDouble() / totalChars.toDouble()
            var idealFrame = if (useProportionalFallback) {
                (ratio * activeSlice.lastIndex).toInt().coerceIn(0, activeSlice.lastIndex)
            } else {
                val targetSpeech = ratio * totalSpeech
                cumSpeech.indexOfFirst { it >= targetSpeech }.let { if (it < 0) activeSlice.lastIndex else it }
            }

            val lo = max(1, idealFrame - searchRadius)
            val hi = min(activeSlice.lastIndex - 1, idealFrame + searchRadius)
            var bestFrame = idealFrame
            var bestScore = Double.POSITIVE_INFINITY
            val invRad = 1.0 / searchRadius.toDouble()
            for (f in lo..hi) {
                val normDist = (f - idealFrame) * invRad
                val score = activeSlice[f].toDouble() + 0.08 * normDist * normDist
                if (score < bestScore) {
                    bestScore = score
                    bestFrame = f
                }
            }

            // Detect interior silence pause (> 800ms) around bestFrame so cues never stretch across silence
            var gapStart = bestFrame
            while (gapStart > 0 && activeSlice[gapStart] < activeThresh) gapStart--
            var gapEnd = bestFrame
            while (gapEnd < activeSlice.lastIndex && activeSlice[gapEnd] < activeThresh) gapEnd++
            val gapLen = gapEnd - gapStart - 1

            val remainingPartsAfter = parts.lastIndex - p
            val effectiveMinCue = min(minCueSec, (effEndSec - effStartSec) / parts.size.toDouble())
            if (gapLen >= pauseFrames) {
                val prevEnd = (effStartSec + (gapStart + 1) * FRAME_SEC).coerceIn(starts[p] + min(0.4, effectiveMinCue), effEndSec - remainingPartsAfter * 0.25)
                val nextStart = (effStartSec + gapEnd * FRAME_SEC).coerceIn(prevEnd, effEndSec - remainingPartsAfter * 0.25)
                ends[p] = prevEnd
                starts[p + 1] = nextStart
            } else {
                val minBound = starts[p] + effectiveMinCue
                val maxBound = max(minBound, effEndSec - remainingPartsAfter * effectiveMinCue)
                val cutSec = (effStartSec + bestFrame * FRAME_SEC).coerceIn(minBound, maxBound)
                ends[p] = cutSec
                starts[p + 1] = cutSec
            }
        }
        ends[parts.lastIndex] = effEndSec

        return AlignedResult(
            cues = parts.indices.map { i -> TimedCue(starts[i], max(starts[i] + 0.1, ends[i]), parts[i]) },
            speechStartSec = effStartSec,
            speechEndSec = effEndSec,
            leadTrimMs = leadTrimMs,
        )
    }

    private fun splitIntoReadableClauses(raw: String, maxChars: Int): List<String> {
        val explicit = raw.split("|").map { it.trim() }.filter { it.isNotEmpty() }
        val result = mutableListOf<String>()
        for (chunk in explicit) {
            if (chunk.length <= maxChars) {
                result += chunk
                continue
            }
            val sub = chunk.split(Regex("(?<=[،.؟!؛,])\\s+"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (sub.size > 1) {
                result += sub
            } else {
                val words = chunk.split(" ").filter { it.isNotEmpty() }
                if (words.size >= 2) {
                    val mid = words.size / 2
                    result += words.take(mid).joinToString(" ")
                    result += words.drop(mid).joinToString(" ")
                } else {
                    result += chunk
                }
            }
        }
        return result
    }
}
