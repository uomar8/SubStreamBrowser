package com.substream.browser.subtitle

import com.substream.browser.model.SubtitleCue
import java.io.File
import java.security.MessageDigest

data class CachedWhisperSession(
    val cues: List<SubtitleCue>,
    val coveredEndMs: Long,
    val translatedLang: String? = null,
)

/**
 * AI-NOTE: Pure-Kotlin disk cache (zero org.json dependency) for Whisper/Direct Audio Pro cues +
 * translations per (videoKey, targetLangCode). Prevents re-running ASR or double-translating on rewind/reopen.
 */
class WhisperSubtitleCache(private val cacheDir: File) {

    fun load(videoKey: String, targetLangCode: String): CachedWhisperSession? {
        val file = fileFor(videoKey, targetLangCode)
        if (!file.exists()) return null
        return runCatching {
            val lines = file.readLines()
            if (lines.isEmpty()) return null
            val headerParts = lines[0].split('|')
            val coveredEndMs = headerParts[0].toLongOrNull() ?: return null
            val cachedLang = headerParts.getOrNull(1)?.takeIf { it.isNotBlank() }
            val cues = buildList {
                for (i in 1 until lines.size) {
                    val parts = lines[i].split('\t')
                    if (parts.size < 3) continue
                    val startMs = parts[0].toLongOrNull() ?: continue
                    val endMs = parts[1].toLongOrNull() ?: continue
                    val text = unescape(parts[2])
                    if (text.isBlank()) continue
                    val tr = parts.getOrNull(3)?.let { unescape(it) }?.ifBlank { null }
                    add(SubtitleCue(index = size, startMs = startMs, endMs = endMs, text = text, translatedText = tr))
                }
            }
            CachedWhisperSession(cues = cues, coveredEndMs = coveredEndMs, translatedLang = cachedLang)
        }.getOrNull()
    }

    fun save(videoKey: String, targetLangCode: String, cues: List<SubtitleCue>, coveredEndMs: Long) {
        if (cues.isEmpty() && coveredEndMs <= 0L) return
        runCatching {
            cacheDir.mkdirs()
            val sb = StringBuilder()
            sb.append(coveredEndMs).append('|').append(targetLangCode.trim().lowercase()).append('\n')
            cues.forEach { c ->
                sb.append(c.startMs).append('\t')
                    .append(c.endMs).append('\t')
                    .append(escape(c.text)).append('\t')
                    .append(escape(c.translatedText.orEmpty())).append('\n')
            }
            fileFor(videoKey, targetLangCode).writeText(sb.toString())
        }
    }

    private fun escape(s: String): String =
        s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "")

    private fun unescape(s: String): String =
        s.replace("\\n", "\n").replace("\\t", "\t").replace("\\\\", "\\")

    private fun fileFor(videoKey: String, targetLangCode: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$videoKey|$targetLangCode".toByteArray())
            .take(12)
            .joinToString("") { "%02x".format(it) }
        return File(cacheDir, "whisper_$digest.tsv")
    }
}
