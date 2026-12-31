package com.substream.browser.subtitle

import com.substream.browser.model.SubtitleCue
import java.io.File
import java.security.MessageDigest

data class CachedWhisperSession(
    val cues: List<SubtitleCue>,
    val coveredEndMs: Long,
)

/**
 * AI-NOTE: Pure-Kotlin disk cache (zero org.json dependency) for Whisper-generated cues +
 * translations per (videoKey, targetLangCode). Prevents re-running Whisper.cpp on rewind/reopen.
 */
class WhisperSubtitleCache(private val cacheDir: File) {

    init {
        cacheDir.mkdirs()
    }

    fun load(videoKey: String, targetLangCode: String): CachedWhisperSession? {
        val file = fileFor(videoKey, targetLangCode)
        if (!file.exists()) return null
        return runCatching {
            val lines = file.readLines()
            if (lines.isEmpty()) return null
            val coveredEndMs = lines[0].toLongOrNull() ?: return null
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
            CachedWhisperSession(cues = cues, coveredEndMs = coveredEndMs)
        }.getOrNull()
    }

    fun save(videoKey: String, targetLangCode: String, cues: List<SubtitleCue>, coveredEndMs: Long) {
        if (cues.isEmpty() && coveredEndMs <= 0L) return
        runCatching {
            val sb = StringBuilder()
            sb.append(coveredEndMs).append('\n')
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
