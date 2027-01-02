package com.substream.browser.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import java.io.File

/**
 * Startup LRU & orphan file hygiene for filesDir subdirectories (which Android never auto-evicts):
 * - translation_cache/: cap at 25 MB (LRU by lastModified)
 * - torrent_streams/: prune abandoned streams older than 7 days
 * - ai_models/: prune stale .part files older than 7 days
 */
object StorageHygiene {

    private const val SEVEN_DAYS_MS = 7L * 24L * 60L * 60L * 1000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun sweepAsync(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            val now = System.currentTimeMillis()
            val freeBytes = runCatching {
                android.os.StatFs(appCtx.filesDir.absolutePath).availableBytes
            }.getOrDefault(0L)
            val translationCap = com.substream.browser.player.AdaptiveBudgets.translationCacheCapBytes(freeBytes)
            val torrentCap = com.substream.browser.player.AdaptiveBudgets.torrentCacheCapBytes(freeBytes)
            trimDirLru(File(appCtx.filesDir, "translation_cache"), translationCap)
            val torrentDir = File(appCtx.filesDir, "torrent_streams")
            pruneOlderThan(torrentDir, now - SEVEN_DAYS_MS)
            trimSubdirsLru(torrentDir, torrentCap)
            pruneMatchingOlderThan(File(appCtx.filesDir, "ai_models"), ".part", now - SEVEN_DAYS_MS)
            val cacheOff = runCatching {
                appCtx.settingsDataStore.data.firstOrNull()
                    ?.get(SettingsKeys.MEDIA_CACHE_LIMIT_MB) == 0
            }.getOrDefault(false)
            if (cacheOff) MediaCacheManager.clearOrphanedMediaCacheDir(appCtx)
        }
    }

    /** Clears all runtime caches (video, torrent, translation, whisper, temp wav/m3u8). Never touches settings, AI models, or offline downloads. */
    fun clearRuntimeCaches(context: Context): Long {
        val appCtx = context.applicationContext
        val beforeBytes = dirSize(File(appCtx.cacheDir, "media_cache")) +
            dirSize(File(appCtx.filesDir, "torrent_streams")) +
            dirSize(File(appCtx.filesDir, "translation_cache")) +
            dirSize(File(appCtx.filesDir, "whisper_cache"))
        runCatching { MediaCacheManager.clearAll(appCtx) }
        runCatching { File(appCtx.filesDir, "translation_cache").deleteRecursively() }
        runCatching { File(appCtx.filesDir, "whisper_cache").deleteRecursively() }
        runCatching {
            appCtx.cacheDir.listFiles()?.forEach { f ->
                if (f.isFile && (f.name.endsWith(".wav") || f.name.endsWith(".m3u8"))) {
                    runCatching { f.delete() }
                }
            }
        }
        return beforeBytes / (1024L * 1024L)
    }

    fun clearRuntimeCachesAsync(context: Context) {
        val appCtx = context.applicationContext
        scope.launch { clearRuntimeCaches(appCtx) }
    }

    private fun dirSize(dir: File): Long =
        if (!dir.exists()) 0L
        else if (dir.isFile) dir.length()
        else dir.listFiles()?.sumOf { dirSize(it) } ?: 0L

    private fun trimSubdirsLru(dir: File, maxBytes: Long) {
        if (!dir.isDirectory) return
        val children = dir.listFiles()?.sortedBy { it.lastModified() } ?: return
        fun sizeOf(f: File): Long = if (f.isFile) f.length() else f.listFiles()?.sumOf(::sizeOf) ?: 0L
        var total = children.sumOf(::sizeOf)
        for (c in children) {
            if (total <= maxBytes) break
            val sz = sizeOf(c)
            if (runCatching { c.deleteRecursively() }.getOrDefault(false)) total -= sz
        }
    }

    internal fun trimDirLru(dir: File, maxBytes: Long) {
        if (!dir.isDirectory) return
        val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= maxBytes) break
            val len = f.length()
            if (runCatching { f.delete() }.getOrDefault(false)) {
                total -= len
            }
        }
    }

    private fun pruneOlderThan(dir: File, cutoffMs: Long) {
        if (!dir.isDirectory) return
        dir.listFiles()?.forEach { child ->
            if (child.lastModified() < cutoffMs) {
                runCatching { child.deleteRecursively() }
            }
        }
    }

    private fun pruneMatchingOlderThan(dir: File, suffix: String, cutoffMs: Long) {
        if (!dir.isDirectory) return
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(suffix, ignoreCase = true) && f.lastModified() < cutoffMs) {
                runCatching { f.delete() }
            }
        }
    }
}
