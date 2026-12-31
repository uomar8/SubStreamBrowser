package com.substream.browser.subtitle

import com.substream.browser.model.SubtitleCue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Keyless Google Translate engine for subtitle cues with persistent disk cache.
 *
 * - Primary endpoint: translate.googleapis.com/translate_a/single?client=gtx
 * - Fallback endpoint: clients5.google.com/translate_a/t?client=dict-chrome-ex
 * - Packs ~20 cues per request with a delimiter and automatically bisects if counts drift.
 * - Supports priority-window ordering so cues near the current playback position translate first.
 * - Persists translated cue maps to [cacheDir] for instant offline reloads.
 */
class KeylessGoogleTranslator(
    private val httpClient: OkHttpClient,
    private val cacheDir: File? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val memoryCache = ConcurrentHashMap<String, String>()
    val offlineMlKit by lazy { OfflineMlKitTranslator() }
    var localLlm: LocalLlmTranslator? = null
    @Volatile private var cooldownUntilMs: Long = 0L

    companion object {
        private const val DELIM = "\n|||||\n"
        private const val MAX_BATCH_CUES = 20
        private const val MAX_BATCH_CHARS = 2500
        private const val COOLDOWN_MS = 5 * 60_000L
    }

    fun isCoolingDown(): Boolean = clockMs() < cooldownUntilMs

    internal fun tripCooldown(reason: String) {
        cooldownUntilMs = clockMs() + COOLDOWN_MS
        com.substream.browser.model.AiTrace.log("TR_COOLDOWN", "$reason -> 5m offline fallback")
    }

    internal fun clearCooldown() {
        cooldownUntilMs = 0L
    }

    fun clearCache() {
        memoryCache.clear()
        cacheDir?.listFiles()?.forEach { it.delete() }
    }

    fun cacheSizeKb(): Long {
        val bytes = cacheDir?.listFiles()?.sumOf { it.length() } ?: 0L
        return bytes / 1024L
    }

    suspend fun translateSingleLine(
        text: String,
        targetLang: String,
        sourceLang: String = "auto",
    ): String = withContext(Dispatchers.IO) {
        val clean = text.trim()
        if (clean.isEmpty()) return@withContext ""
        val key = "$sourceLang:$targetLang:$clean"
        memoryCache[key]?.let { return@withContext it }
        val result = runCatching { requestTranslation(clean, targetLang, sourceLang).trim() }
            .getOrElse { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                offlineMlKit.translateSingleLine(clean, targetLang, if (sourceLang == "auto") "en" else sourceLang)
            }
        memoryCache[key] = result
        result
    }

    suspend fun translateCues(
        cues: List<SubtitleCue>,
        targetLang: String,
        sourceLang: String = "auto",
        priorityTimeMs: Long = 0L,
        trackCacheId: String? = null,
        glossary: Map<String, String> = emptyMap(),
        engineMode: com.substream.browser.data.TranslationEngineMode = com.substream.browser.data.TranslationEngineMode.AUTO_FALLBACK,
        onProgress: suspend (done: Int, total: Int, updated: List<SubtitleCue>) -> Unit = { _, _, _ -> },
    ): List<SubtitleCue> = withContext(Dispatchers.IO) {
        val srcForMlKit = if (sourceLang == "auto" || sourceLang == "und" || sourceLang.isBlank()) "en" else sourceLang
        if (engineMode == com.substream.browser.data.TranslationEngineMode.LOCAL_LLM_LITERT) {
            val llm = localLlm
            if (llm != null && llm.isModelAvailable()) {
                return@withContext llm.translateCues(
                    cues = cues,
                    targetLangCode = targetLang,
                    sourceLangCode = srcForMlKit,
                    priorityTimeMs = priorityTimeMs,
                    glossary = glossary,
                    onProgress = onProgress,
                )
            }
            // Fall back to Offline ML Kit if local LLM model hasn't been downloaded yet
            com.substream.browser.model.AiTrace.log("LLM_FALLBACK", "no .litertlm model downloaded -> ML Kit")
            return@withContext offlineMlKit.translateCues(
                cues = cues,
                targetLangCode = targetLang,
                sourceLangCode = srcForMlKit,
                priorityTimeMs = priorityTimeMs,
                glossary = glossary,
                onProgress = onProgress,
            )
        }
        if (engineMode == com.substream.browser.data.TranslationEngineMode.OFFLINE_MLKIT) {
            return@withContext offlineMlKit.translateCues(
                cues = cues,
                targetLangCode = targetLang,
                sourceLangCode = srcForMlKit,
                priorityTimeMs = priorityTimeMs,
                glossary = glossary,
                onProgress = onProgress,
            )
        }

        val glossarySig = if (glossary.isEmpty()) "" else "|g=${glossary.hashCode()}"
        val effectiveTrackId = trackCacheId?.let { "$it$glossarySig" }
        val diskMap = loadDiskCache(effectiveTrackId, targetLang)
        val working = cues.toMutableList()
        val uncached = mutableListOf<Int>()

        for (i in working.indices) {
            val orig = working[i].text
            val memKey = "$sourceLang:$targetLang$glossarySig:$orig"
            val hit = memoryCache[memKey] ?: diskMap[orig]
            if (hit != null) {
                memoryCache[memKey] = hit
                working[i] = working[i].copy(translatedText = hit)
            } else {
                uncached.add(i)
            }
        }

        val prioritized = uncached.sortedBy { idx ->
            val cue = working[idx]
            val delta = cue.startMs - priorityTimeMs
            if (delta >= -2000L) delta else Long.MAX_VALUE / 2 + cue.startMs
        }

        var done = working.size - prioritized.size
        onProgress(done, working.size, working.toList())

        val batches = mutableListOf<List<Int>>()
        var currentBatch = mutableListOf<Int>()
        var currentChars = 0
        for (idx in prioritized) {
            val len = working[idx].text.length + DELIM.length
            if (currentBatch.size >= MAX_BATCH_CUES || (currentBatch.isNotEmpty() && currentChars + len > MAX_BATCH_CHARS)) {
                batches.add(currentBatch)
                currentBatch = mutableListOf()
                currentChars = 0
            }
            currentBatch.add(idx)
            currentChars += len
        }
        if (currentBatch.isNotEmpty()) batches.add(currentBatch)

        var batchDelayMs = 60L
        try {
            for ((bIdx, batchIndices) in batches.withIndex()) {
                val texts = batchIndices.map { working[it].text }
                val translated = try {
                    translateBatch(texts, targetLang, sourceLang, glossary, glossarySig)
                } catch (rateErr: Exception) {
                    if (rateErr is kotlinx.coroutines.CancellationException) throw rateErr
                    val msg = rateErr.message.orEmpty()
                    if ("429" in msg || "503" in msg || "rate" in msg.lowercase()) {
                        batchDelayMs = when {
                            batchDelayMs < 500L -> 500L
                            batchDelayMs < 1500L -> 1500L
                            else -> 3000L
                        }
                        delay(batchDelayMs)
                        translateBatch(texts, targetLang, sourceLang, glossary, glossarySig)
                    } else {
                        throw rateErr
                    }
                }
                batchIndices.forEachIndexed { k, cueIdx ->
                    val tr = translated[k]
                    working[cueIdx] = working[cueIdx].copy(translatedText = tr)
                    diskMap[working[cueIdx].text] = tr
                }
                done += batchIndices.size
                onProgress(done, working.size, working.toList())
                if (bIdx < batches.lastIndex) {
                    delay(batchDelayMs)
                }
            }
        } catch (onlineErr: Exception) {
            if (onlineErr is kotlinx.coroutines.CancellationException) throw onlineErr
            if (engineMode == com.substream.browser.data.TranslationEngineMode.AUTO_FALLBACK) {
                val untranslated = working.filter { it.translatedText.isNullOrBlank() }
                if (untranslated.isEmpty()) return@withContext working.toList()
                val mlOut = offlineMlKit.translateCues(
                    cues = untranslated,
                    targetLangCode = targetLang,
                    sourceLangCode = srcForMlKit,
                    priorityTimeMs = priorityTimeMs,
                    glossary = glossary,
                    onProgress = { _, _, _ -> },
                ).associateBy { it.index }
                return@withContext working.map { c -> mlOut[c.index] ?: c }
            }
            throw onlineErr
        }

        if (diskMap.isNotEmpty()) {
            saveDiskCache(effectiveTrackId, targetLang, diskMap)
        }
        working.toList()
    }

    private fun applyGlossaryLock(text: String, glossary: Map<String, String>): Pair<String, List<Pair<String, String>>> {
        val tokens = mutableListOf<Pair<String, String>>()
        val (speakerPrefix, body) = SubtitleCleaner.splitSpeakerPrefix(text)
        var masked = if (speakerPrefix.isNotEmpty()) {
            val tok = "ZXSPK0XZ"
            tokens.add(tok to speakerPrefix.trimEnd())
            "$tok $body"
        } else {
            text
        }
        if (glossary.isEmpty()) return masked to tokens
        // Longest keys first so multi-word names match before single words
        val sortedEntries = glossary.entries.sortedByDescending { it.key.length }
        sortedEntries.forEachIndexed { idx, (src, dst) ->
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
        tokens.forEach { (token, dst) ->
            out = out.replace(token, dst, ignoreCase = true)
        }
        return out
    }

    private fun cacheFileFor(trackCacheId: String?, targetLang: String): File? {
        if (cacheDir == null || trackCacheId.isNullOrBlank()) return null
        if (!cacheDir.exists()) cacheDir.mkdirs()
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$trackCacheId|$targetLang".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(24)
        return File(cacheDir, "$digest.json")
    }

    private fun loadDiskCache(trackCacheId: String?, targetLang: String): MutableMap<String, String> {
        val file = cacheFileFor(trackCacheId, targetLang) ?: return mutableMapOf()
        if (!file.exists()) return mutableMapOf()
        return runCatching {
            val obj = JSONObject(file.readText())
            val map = mutableMapOf<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.optString(k)
            }
            map
        }.getOrDefault(mutableMapOf())
    }

    private fun saveDiskCache(trackCacheId: String?, targetLang: String, map: Map<String, String>) {
        val file = cacheFileFor(trackCacheId, targetLang) ?: return
        runCatching {
            val obj = JSONObject()
            map.forEach { (k, v) -> obj.put(k, v) }
            file.writeText(obj.toString())
        }
    }

    private suspend fun translateBatch(
        texts: List<String>,
        targetLang: String,
        sourceLang: String,
        glossary: Map<String, String> = emptyMap(),
        glossarySig: String = "",
    ): List<String> {
        if (texts.isEmpty()) return emptyList()
        if (texts.size == 1) {
            val (masked, tokens) = applyGlossaryLock(texts[0], glossary)
            val tr = restoreGlossaryTokens(requestTranslation(masked, targetLang, sourceLang).trim(), tokens)
            memoryCache["$sourceLang:$targetLang$glossarySig:${texts[0]}"] = tr
            return listOf(tr)
        }

        val locked = texts.map { applyGlossaryLock(it.replace(Regex("\n+"), " "), glossary) }
        val joined = locked.joinToString(DELIM) { it.first }
        val raw = requestTranslation(joined, targetLang, sourceLang)
        val parts = raw.split(Regex("""\s*\|\|\|\|\|\s*"""))

        if (parts.size == texts.size) {
            return parts.mapIndexed { i, p ->
                val clean = restoreGlossaryTokens(p.trim(), locked[i].second)
                memoryCache["$sourceLang:$targetLang$glossarySig:${texts[i]}"] = clean
                clean
            }
        }

        val mid = (texts.size + 1) / 2
        val left = translateBatch(texts.subList(0, mid), targetLang, sourceLang, glossary, glossarySig)
        val right = translateBatch(texts.subList(mid, texts.size), targetLang, sourceLang, glossary, glossarySig)
        return left + right
    }

    private fun requestTranslation(text: String, targetLang: String, sourceLang: String): String {
        if (isCoolingDown()) error("Google Translate cooling down (offline fallback)")
        val sl = URLEncoder.encode(sourceLang.ifBlank { "auto" }, "UTF-8")
        val tl = URLEncoder.encode(targetLang.ifBlank { "ar" }, "UTF-8")
        val q = URLEncoder.encode(text, "UTF-8")

        val primaryUrl = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=$sl&tl=$tl&dt=t&q=$q"
        runCatching {
            val req = Request.Builder()
                .url(primaryUrl)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (resp.code == 429 || resp.code == 403 || body.trimStart().startsWith("<")) {
                    tripCooldown("HTTP ${resp.code} / HTML")
                    error("Google Translate rate-limited (${resp.code})")
                }
                if (resp.isSuccessful) {
                    val root = JSONArray(body)
                    val segments = root.optJSONArray(0)
                    if (segments != null) {
                        val sb = StringBuilder()
                        for (i in 0 until segments.length()) {
                            val seg = segments.optJSONArray(i)
                            if (seg != null && !seg.isNull(0)) {
                                sb.append(seg.optString(0))
                            }
                        }
                        if (sb.isNotEmpty()) return sb.toString()
                    }
                }
            }
        }
        if (isCoolingDown()) error("Google Translate cooling down (offline fallback)")

        val fallbackUrl = "https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=$sl&tl=$tl&q=$q"
        val req2 = Request.Builder()
            .url(fallbackUrl)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
            .build()
        httpClient.newCall(req2).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (resp.code == 429 || resp.code == 403 || body.trimStart().startsWith("<")) {
                tripCooldown("HTTP ${resp.code} / HTML")
                error("Google Translate rate-limited (${resp.code})")
            }
            if (!resp.isSuccessful) error("Google Translate HTTP ${resp.code}")
            val arr = JSONArray(body)
            val first = arr.opt(0)
            return when (first) {
                is String -> first
                is JSONArray -> first.optString(0)
                else -> error("Unexpected translate_a/t response")
            }
        }
    }
}
