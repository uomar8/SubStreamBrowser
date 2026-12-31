package com.substream.browser.subtitle

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.substream.browser.model.SubtitleCue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 100% Free, On-Device Offline AI Translator powered by Google ML Kit (~30 MB per language pack).
 *
 * - Runs completely offline on-device (~10-30ms per cue, zero rate limits, zero API keys).
 * - Supports on-demand model download, status checks, and model deletion in Settings.
 * - Supports custom glossary term locking just like [KeylessGoogleTranslator].
 */
class OfflineMlKitTranslator {

    private val modelManager: RemoteModelManager = RemoteModelManager.getInstance()

    companion object {
        fun mapToMlKitLang(code: String?): String? {
            val clean = code?.lowercase()?.substringBefore('-')?.trim().orEmpty()
            return when (clean) {
                "ar" -> TranslateLanguage.ARABIC
                "en" -> TranslateLanguage.ENGLISH
                "es" -> TranslateLanguage.SPANISH
                "fr" -> TranslateLanguage.FRENCH
                "de" -> TranslateLanguage.GERMAN
                "ja" -> TranslateLanguage.JAPANESE
                "ko" -> TranslateLanguage.KOREAN
                "zh" -> TranslateLanguage.CHINESE
                "tr" -> TranslateLanguage.TURKISH
                "ru" -> TranslateLanguage.RUSSIAN
                "pt" -> TranslateLanguage.PORTUGUESE
                "hi" -> TranslateLanguage.HINDI
                "id" -> TranslateLanguage.INDONESIAN
                "it" -> TranslateLanguage.ITALIAN
                "ur" -> TranslateLanguage.URDU
                "fa" -> TranslateLanguage.PERSIAN
                else -> TranslateLanguage.fromLanguageTag(clean)
            }
        }
    }

    suspend fun getDownloadedLanguageCodes(): Set<String> = withContext(Dispatchers.IO) {
        runCatching {
            val models = modelManager.getDownloadedModels(TranslateRemoteModel::class.java).awaitResult()
            models.map { it.language }.toSet()
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrDefault(emptySet())
    }

    suspend fun isModelDownloaded(langCode: String): Boolean {
        val mlLang = mapToMlKitLang(langCode) ?: return false
        return mlLang in getDownloadedLanguageCodes()
    }

    suspend fun downloadModel(langCode: String) = withContext(Dispatchers.IO) {
        val mlLang = mapToMlKitLang(langCode) ?: error("Unsupported offline language: $langCode")
        val model = TranslateRemoteModel.Builder(mlLang).build()
        val conditions = DownloadConditions.Builder().build()
        modelManager.download(model, conditions).awaitResult()
    }

    suspend fun deleteModel(langCode: String) = withContext(Dispatchers.IO) {
        val mlLang = mapToMlKitLang(langCode) ?: return@withContext
        val model = TranslateRemoteModel.Builder(mlLang).build()
        modelManager.deleteDownloadedModel(model).awaitResult()
    }

    suspend fun translateSingleLine(
        text: String,
        targetLangCode: String,
        sourceLangCode: String = "en",
    ): String = withContext(Dispatchers.IO) {
        val clean = text.trim()
        if (clean.isEmpty()) return@withContext ""
        val src = mapToMlKitLang(sourceLangCode) ?: TranslateLanguage.ENGLISH
        val dst = mapToMlKitLang(targetLangCode) ?: error("Unsupported offline target language: $targetLangCode")
        if (src == dst) return@withContext clean

        val options = TranslatorOptions.Builder()
            .setSourceLanguage(src)
            .setTargetLanguage(dst)
            .build()
        val client = Translation.getClient(options)
        try {
            client.downloadModelIfNeeded(DownloadConditions.Builder().build()).awaitResult()
            client.translate(clean).awaitResult().trim()
        } finally {
            runCatching { client.close() }
        }
    }

    suspend fun translateCues(
        cues: List<SubtitleCue>,
        targetLangCode: String,
        sourceLangCode: String = "en",
        priorityTimeMs: Long = 0L,
        glossary: Map<String, String> = emptyMap(),
        onProgress: suspend (done: Int, total: Int, updated: List<SubtitleCue>) -> Unit = { _, _, _ -> },
    ): List<SubtitleCue> = withContext(Dispatchers.IO) {
        val src = mapToMlKitLang(sourceLangCode) ?: TranslateLanguage.ENGLISH
        val dst = mapToMlKitLang(targetLangCode) ?: error("Unsupported offline target language: $targetLangCode")
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(src)
            .setTargetLanguage(dst)
            .build()
        val client = Translation.getClient(options)
        try {
            client.downloadModelIfNeeded(DownloadConditions.Builder().build()).awaitResult()
            val working = cues.toMutableList()
            val prioritized = working.indices.sortedBy { idx ->
                val cue = working[idx]
                val delta = cue.startMs - priorityTimeMs
                if (delta >= -2000L) delta else Long.MAX_VALUE / 2 + cue.startMs
            }

            var done = 0
            for (idx in prioritized) {
                val orig = working[idx].text
                val (masked, tokens) = applyGlossaryLock(orig, glossary)
                val tr = if (src == dst) {
                    orig
                } else {
                    val raw = client.translate(masked).awaitResult().trim()
                    restoreGlossaryTokens(raw, tokens)
                }
                working[idx] = working[idx].copy(translatedText = tr)
                done++
                if (done % 15 == 0 || done == working.size) {
                    onProgress(done, working.size, working.toList())
                }
            }
            working.toList()
        } finally {
            runCatching { client.close() }
        }
    }

    private fun applyGlossaryLock(text: String, glossary: Map<String, String>): Pair<String, List<Pair<String, String>>> {
        if (glossary.isEmpty()) return text to emptyList()
        var masked = text
        val tokens = mutableListOf<Pair<String, String>>()
        glossary.entries.sortedByDescending { it.key.length }.forEachIndexed { idx, (src, dst) ->
            val regex = Regex(Regex.escape(src), RegexOption.IGNORE_CASE)
            if (regex.containsMatchIn(masked)) {
                val token = "ZXGLOSS${idx}XZ"
                masked = regex.replace(masked, token)
                tokens.add(token to dst)
            }
        }
        return masked to tokens
    }

    private fun restoreGlossaryTokens(text: String, tokens: List<Pair<String, String>>): String {
        var out = text
        tokens.forEach { (token, dst) -> out = out.replace(token, dst, ignoreCase = true) }
        return out
    }

    private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result ->
            if (cont.isActive) cont.resume(result)
        }
        addOnFailureListener { exc ->
            if (cont.isActive) cont.resumeWithException(exc)
        }
        addOnCanceledListener {
            if (cont.isActive) cont.cancel()
        }
    }
}
