package com.substream.browser.subtitle

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

data class LocalSubtitleCandidate(
    val fileName: String,
    val format: String,
    val langCode: String,
    val displayLabel: String,
    val content: String,
    val sourceFolder: String,
)

data class LocalSubNameMatch(
    val format: String,
    val langCode: String,
    val displayLabel: String,
)

/**
 * Discovers sidecar subtitle files (.srt, .vtt, .ass, .ssa) for a local video:
 * - Same folder as the video, OR subfolders named `sub`, `subtitle`, `subs`, `subtitles` (case-insensitive)
 * - Matches exact video base name (`Movie.srt`) or ISO language suffixes (`Movie.ar.srt`, `Movie.eng.vtt`, `Movie_en-US.ass`).
 */
object LocalSubtitleMatcher {

    private val SUB_EXTS = setOf("srt", "vtt", "ass", "ssa")
    private val SUB_FOLDERS = setOf("sub", "subtitle", "subs", "subtitles")
    private val ISO3_TO_ISO1 = mapOf(
        "ara" to "ar", "eng" to "en", "spa" to "es", "fre" to "fr", "fra" to "fr",
        "ger" to "de", "deu" to "de", "ita" to "it", "por" to "pt", "rus" to "ru",
        "jpn" to "ja", "kor" to "ko", "zho" to "zh", "chi" to "zh", "tur" to "tr",
        "hin" to "hi", "ind" to "id", "may" to "ms", "msa" to "ms", "vie" to "vi",
        "tha" to "th", "pol" to "pl", "nld" to "nl", "dut" to "nl", "swe" to "sv",
        "ukr" to "uk", "fas" to "fa", "per" to "fa", "urd" to "ur",
    )

    private val ISO2_SET: Set<String> = Locale.getISOLanguages().toHashSet()

    internal fun normalizeIsoLang(rawTag: String): String? {
        val cleaned = rawTag.trim().trim('[', ']', '(', ')', '-', '_', '.', ' ').lowercase(Locale.US)
        if (cleaned.isEmpty()) return null
        val primary = cleaned.substringBefore('-').substringBefore('_')
        if (primary.length == 2 && primary in ISO2_SET) return primary
        if (primary.length == 3) return ISO3_TO_ISO1[primary]
        return null
    }

    internal fun matchSubtitleFileName(
        videoBaseName: String,
        candidateFileName: String,
        subFolder: String = "",
    ): LocalSubNameMatch? {
        val ext = candidateFileName.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext !in SUB_EXTS) return null
        val candBase = candidateFileName.substringBeforeLast('.')
        if (candBase.length < videoBaseName.length) return null
        if (!candBase.startsWith(videoBaseName, ignoreCase = true)) return null

        val remainder = candBase.substring(videoBaseName.length)
        if (remainder.isNotEmpty()) {
            val first = remainder.first()
            if (first !in charArrayOf('.', '_', '-', ' ', '[', '(')) return null
        }

        val tokens = remainder.split('.', '_', '-', ' ', '[', ']', '(', ')')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val langCode = tokens.firstNotNullOfOrNull { normalizeIsoLang(it) } ?: "und"
        val folderPrefix = if (subFolder.isNotBlank()) "$subFolder/" else ""
        val langTag = if (langCode != "und") langCode.uppercase(Locale.US) else ext.uppercase(Locale.US)
        return LocalSubNameMatch(
            format = ext,
            langCode = langCode,
            displayLabel = "$folderPrefix$candidateFileName ($langTag)",
        )
    }

    suspend fun findForVideo(
        context: Context,
        videoUri: Uri,
        videoTitleHint: String = "",
    ): List<LocalSubtitleCandidate> = withContext(Dispatchers.IO) {
        val (displayName, filePath, relativePath) = resolveVideoLocation(context, videoUri, videoTitleHint)
        val videoBase = displayName.substringBeforeLast('.').trim()
        if (videoBase.isEmpty()) return@withContext emptyList()

        val found = linkedMapOf<String, LocalSubtitleCandidate>()

        // 1. Direct filesystem scan (covers file:// and MediaStore DATA when readable)
        val videoFile = filePath?.let { File(it) }?.takeIf { it.parentFile?.exists() == true }
        val parentDir = videoFile?.parentFile
        if (parentDir != null) {
            scanDirectory(parentDir, videoBase, "", found)
            parentDir.listFiles()
                ?.filter { it.isDirectory && it.name.lowercase(Locale.US) in SUB_FOLDERS }
                ?.forEach { subDir -> scanDirectory(subDir, videoBase, subDir.name, found) }
        }

        // 2. MediaStore.Files fallback for Scoped Storage (Android 10+)
        if (found.isEmpty() && !relativePath.isNullOrBlank()) {
            scanMediaStoreRelative(context, relativePath, videoBase, found)
        }

        // 3. Global /Subtitles fallback folder
        val globalSubsDir = File("/storage/emulated/0/Subtitles")
        if (globalSubsDir.isDirectory && globalSubsDir.canRead()) {
            scanDirectory(globalSubsDir, videoBase, "Subtitles", found)
        }

        found.values.toList()
    }

    private fun scanDirectory(
        dir: File,
        videoBase: String,
        subFolder: String,
        out: MutableMap<String, LocalSubtitleCandidate>,
    ) {
        dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name.lowercase(Locale.US) }?.forEach { file ->
            val match = matchSubtitleFileName(videoBase, file.name, subFolder) ?: return@forEach
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: return@forEach
            val text = SubtitleCharsetDecoder.decodeBytes(bytes).takeIf { it.isNotBlank() } ?: return@forEach
            out.putIfAbsent(
                file.absolutePath,
                LocalSubtitleCandidate(
                    fileName = file.name,
                    format = match.format,
                    langCode = match.langCode,
                    displayLabel = match.displayLabel,
                    content = text,
                    sourceFolder = subFolder,
                ),
            )
        }
    }

    private fun scanMediaStoreRelative(
        context: Context,
        videoRelPath: String,
        videoBase: String,
        out: MutableMap<String, LocalSubtitleCandidate>,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val normalizedRel = if (videoRelPath.endsWith("/")) videoRelPath else "$videoRelPath/"
        val allowedPaths = buildSet {
            add(normalizedRel)
            SUB_FOLDERS.forEach { add("$normalizedRel$it/") }
        }
        val filesUri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.RELATIVE_PATH,
        )
        runCatching {
            context.contentResolver.query(
                filesUri,
                projection,
                "${MediaStore.Files.FileColumns.RELATIVE_PATH} LIKE ?",
                arrayOf("$normalizedRel%"),
                "${MediaStore.Files.FileColumns.DISPLAY_NAME} ASC",
            )?.use { c ->
                val idCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val relCol = c.getColumnIndexOrThrow(MediaStore.Files.FileColumns.RELATIVE_PATH)
                while (c.moveToNext()) {
                    val rel = c.getString(relCol).orEmpty()
                    if (rel !in allowedPaths) continue
                    val name = c.getString(nameCol).orEmpty()
                    val subFolder = rel.removePrefix(normalizedRel).trimEnd('/')
                    val match = matchSubtitleFileName(videoBase, name, subFolder) ?: continue
                    val itemUri = ContentUris.withAppendedId(filesUri, c.getLong(idCol))
                    val text = runCatching {
                        context.contentResolver.openInputStream(itemUri)?.use { it.readBytes() }
                            ?.let { SubtitleCharsetDecoder.decodeBytes(it) }
                    }.getOrNull()?.takeIf { it.isNotBlank() } ?: continue
                    out.putIfAbsent(
                        itemUri.toString(),
                        LocalSubtitleCandidate(
                            fileName = name,
                            format = match.format,
                            langCode = match.langCode,
                            displayLabel = match.displayLabel,
                            content = text,
                            sourceFolder = subFolder,
                        ),
                    )
                }
            }
        }
    }

    private data class VideoLocation(val name: String, val path: String?, val relativePath: String?)

    private fun resolveVideoLocation(context: Context, uri: Uri, titleHint: String): VideoLocation {
        if (uri.scheme == "file") {
            val f = uri.path?.let { File(it) }
            return VideoLocation(f?.name ?: titleHint, f?.absolutePath, null)
        }
        var name = titleHint
        var path: String? = null
        var relPath: String? = null
        runCatching {
            val cols = buildList {
                add(OpenableColumns.DISPLAY_NAME)
                @Suppress("DEPRECATION")
                add(MediaStore.MediaColumns.DATA)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) add(MediaStore.MediaColumns.RELATIVE_PATH)
            }.toTypedArray()
            context.contentResolver.query(uri, cols, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nIdx >= 0) name = c.getString(nIdx) ?: name
                    @Suppress("DEPRECATION")
                    val pIdx = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                    if (pIdx >= 0) path = c.getString(pIdx)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val rIdx = c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                        if (rIdx >= 0) relPath = c.getString(rIdx)
                    }
                }
            }
        }
        return VideoLocation(name, path, relPath)
    }
}
