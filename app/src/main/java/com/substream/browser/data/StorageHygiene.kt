package com.substream.browser.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * Startup LRU & orphan file hygiene for filesDir subdirectories (which Android never auto-evicts):
 * - translation_cache/: cap at 25 MB (LRU by lastModified)
 * - torrent_streams/: prune abandoned streams older than 7 days
 * - ai_models/: prune stale .part files older than 7 days
 */
object StorageHygiene {

    private const val MAX_TRANSLATION_CACHE_BYTES = 25L * 1024L * 1024L
    private const val MAX_TORRENT_STREAMS_BYTES = 2L * 1024L * 1024L * 1024L
    private const val SEVEN_DAYS_MS = 7L * 24L * 60L * 60L * 1000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun sweepAsync(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            val now = System.currentTimeMillis()
            trimDirLru(File(appCtx.filesDir, "translation_cache"), MAX_TRANSLATION_CACHE_BYTES)
            val torrentDir = File(appCtx.filesDir, "torrent_streams")
            pruneOlderThan(torrentDir, now - SEVEN_DAYS_MS)
            trimSubdirsLru(torrentDir, MAX_TORRENT_STREAMS_BYTES)
            pruneMatchingOlderThan(File(appCtx.filesDir, "ai_models"), ".part", now - SEVEN_DAYS_MS)
        }
    }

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
