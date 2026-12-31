package com.substream.browser.subtitle

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.substream.browser.model.SubtitleCue
import com.substream.browser.model.SubtitleDisplayMode
import java.io.File
import java.util.Locale

object SubtitleExporter {

    fun toVtt(cues: List<SubtitleCue>, mode: SubtitleDisplayMode): String = buildString {
        appendLine("WEBVTT")
        appendLine()
        for (cue in cues) {
            appendLine("${formatTime(cue.startMs, '.')} --> ${formatTime(cue.endMs, '.')}")
            appendLine(formatCueText(cue, mode))
            appendLine()
        }
    }

    fun toSrt(cues: List<SubtitleCue>, mode: SubtitleDisplayMode): String = buildString {
        cues.forEachIndexed { idx, cue ->
            appendLine(idx + 1)
            appendLine("${formatTime(cue.startMs, ',')} --> ${formatTime(cue.endMs, ',')}")
            appendLine(formatCueText(cue, mode))
            appendLine()
        }
    }

    fun shareSubtitles(
        context: Context,
        cues: List<SubtitleCue>,
        mode: SubtitleDisplayMode,
        targetLangCode: String,
        format: String,
    ) {
        val ext = if (format.equals("srt", ignoreCase = true)) "srt" else "vtt"
        val appCtx = context.applicationContext
        Thread {
            runCatching {
                val content = if (ext == "srt") toSrt(cues, mode) else toVtt(cues, mode)
                val outFile = File(File(appCtx.cacheDir, "exports").apply { mkdirs() }, "subtitles_${targetLangCode}.$ext")
                outFile.writeText(content)
                val uri = FileProvider.getUriForFile(
                    appCtx,
                    "${appCtx.packageName}.fileprovider",
                    outFile,
                )
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "Translated Subtitles ($targetLangCode.$ext)")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(shareIntent, "Export Subtitles (.$ext)")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                appCtx.startActivity(chooser)
            }
        }.start()
    }

    fun shareBookmarkedCsv(
        context: Context,
        cues: List<SubtitleCue>,
        targetLangCode: String,
    ) {
        val appCtx = context.applicationContext
        Thread {
            runCatching {
                val csv = buildString {
                    appendLine("Timestamp,Original,Translated")
                    for (cue in cues) {
                        val ts = formatTime(cue.startMs, '.')
                        val orig = csvEscape(cue.text.replace("\n", " "))
                        val trans = csvEscape((cue.translatedText ?: "").replace("\n", " "))
                        appendLine("$ts,$orig,$trans")
                    }
                }
                val outFile = File(File(appCtx.cacheDir, "exports").apply { mkdirs() }, "substream_saved_lines_${targetLangCode}.csv")
                outFile.writeText(csv)
                val uri = FileProvider.getUriForFile(
                    appCtx,
                    "${appCtx.packageName}.fileprovider",
                    outFile,
                )
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/csv"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "SubStream Saved Lines ($targetLangCode.csv)")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(shareIntent, "Export Saved Lines (.csv)")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                appCtx.startActivity(chooser)
            }
        }.start()
    }

    private fun csvEscape(s: String): String {
        val escaped = s.replace("\"", "\"\"")
        return "\"$escaped\""
    }

    private fun formatCueText(cue: SubtitleCue, mode: SubtitleDisplayMode): String {
        val trans = cue.translatedText
        return when {
            mode == SubtitleDisplayMode.TRANSLATED_ONLY && !trans.isNullOrBlank() -> trans
            mode == SubtitleDisplayMode.DUAL && !trans.isNullOrBlank() -> "${cue.text}\n$trans"
            else -> cue.text
        }
    }

    private fun formatTime(ms: Long, decimalSep: Char): String {
        val safe = ms.coerceAtLeast(0L)
        val hours = safe / 3_600_000L
        val mins = (safe % 3_600_000L) / 60_000L
        val secs = (safe % 60_000L) / 1_000L
        val millis = safe % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d%c%03d", hours, mins, secs, decimalSep, millis)
    }
}
