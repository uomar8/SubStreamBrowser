package com.substream.browser.subtitle

data class BatchParseResult(
    val translated: Map<Int, String>,
    val failedIds: List<Int>,
)

/**
 * Pure-Kotlin strict parser for batched on-device LLM subtitle translations.
 * Supports `<id>text</id>` tags (primary) and `[id] text` fallback, strips preambles/fences,
 * rejects empty or repetition-looping outputs, and reports exact `failedIds` for per-cue fallback.
 */
object LlmBatchOutputParser {
    private val THINK_REGEX = Regex("""<think>.*?(?:</think>|$)""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val TAG_REGEX = Regex("""<(\d+)>(.*?)</\1>""", RegexOption.DOT_MATCHES_ALL)
    private val BRACKET_REGEX = Regex("""^\s*\[(\d+)]\s*(.+)$""", RegexOption.MULTILINE)
    private val REPEAT_REGEX = Regex("""(.{8,}?)\1{3,}""")

    fun parse(rawOutput: String, expectedIds: List<Int>): BatchParseResult {
        val expectedSet = expectedIds.toSet()
        val found = linkedMapOf<Int, String>()
        val cleaned = THINK_REGEX.replace(rawOutput, "").trim()

        for (m in TAG_REGEX.findAll(cleaned)) {
            val id = m.groupValues[1].toIntOrNull() ?: continue
            val text = m.groupValues[2].trim()
            if (id in expectedSet && isUsableTranslation(text)) {
                found[id] = text
            }
        }
        if (found.size < expectedIds.size) {
            for (m in BRACKET_REGEX.findAll(cleaned)) {
                val id = m.groupValues[1].toIntOrNull() ?: continue
                if (id !in expectedSet || id in found) continue
                val text = m.groupValues[2].trim()
                if (isUsableTranslation(text)) found[id] = text
            }
        }
        val failed = expectedIds.filterNot { it in found }
        return BatchParseResult(translated = found, failedIds = failed)
    }

    private fun isUsableTranslation(text: String): Boolean {
        if (text.isEmpty()) return false
        if (REPEAT_REGEX.containsMatchIn(text)) return false
        return true
    }
}
