package com.substream.browser.data

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

data class MediaCacheStats(
    val mediaCacheBytes: Long,
    val torrentCacheBytes: Long,
) {
    val totalMb: Long get() = (mediaCacheBytes + torrentCacheBytes) / (1024L * 1024L)
    val mediaMb: Long get() = mediaCacheBytes / (1024L * 1024L)
    val torrentMb: Long get() = torrentCacheBytes / (1024L * 1024L)
}

/**
 * Disk-backed Media3 SimpleCache for HTTP/MP4/HLS/DASH streams with LRU auto-eviction,
 * plus unified stats & cleanup for both media_cache and torrent_streams.
 */
@OptIn(UnstableApi::class)
object MediaCacheManager {

    @Volatile private var simpleCache: SimpleCache? = null
    @Volatile private var configuredLimitMb: Int = -1

    private const val CACHE_FRAGMENT_BYTES = 5L * 1024L * 1024L // 5 MB chunks (NewPipe pattern)

    fun resolveAutoLimitMb(context: Context): Int = runCatching {
        val freeBytes = android.os.StatFs(context.applicationContext.cacheDir.absolutePath).availableBytes
        com.substream.browser.player.AdaptiveBudgets.mediaCacheAutoLimitMb(freeBytes)
    }.getOrDefault(512)

    fun resolveLimitMb(limitMb: Int, context: Context? = null): Int =
        if (limitMb < 0) context?.let(::resolveAutoLimitMb) ?: 512 else limitMb

    @Synchronized
    fun getOrInitCache(context: Context, limitMb: Int): SimpleCache? {
        val effectiveMb = resolveLimitMb(limitMb, context)
        if (effectiveMb <= 0) {
            simpleCache?.let { runCatching { it.release() } }
            simpleCache = null
            configuredLimitMb = -1
            clearOrphanedMediaCacheDir(context)
            return null
        }
        val existing = simpleCache
        if (existing != null && configuredLimitMb == effectiveMb) return existing
        if (existing != null && configuredLimitMb != effectiveMb) {
            runCatching { existing.release() }
            simpleCache = null
        }
        val appCtx = context.applicationContext
        val cacheDir = File(appCtx.cacheDir, "media_cache").apply { mkdirs() }
        val maxBytes = effectiveMb.coerceIn(128, 4096).toLong() * 1024L * 1024L
        return runCatching {
            SimpleCache(
                cacheDir,
                LeastRecentlyUsedCacheEvictor(maxBytes),
                StandaloneDatabaseProvider(appCtx),
            ).also {
                simpleCache = it
                configuredLimitMb = effectiveMb
            }
        }.getOrNull()
    }

    private const val EPHEMERAL_AUDIO_RING_MB = 96

    @Synchronized
    fun clearOrphanedMediaCacheDir(context: Context) {
        if (simpleCache != null) return
        val dir = File(context.applicationContext.cacheDir, "media_cache")
        if (dir.isDirectory) {
            runCatching { dir.deleteRecursively() }
        }
    }

    val sharedCacheKeyFactory = androidx.media3.datasource.cache.CacheKeyFactory { dataSpec ->
        dataSpec.key ?: dataSpec.uri.toString()
    }

    /** Returns a strictly read-only CacheDataSource.Factory sharing the main player's SimpleCache (zero competing HTTP sockets). */
    fun wrapReadOnlyCacheFactory(
        context: Context,
        fallbackFactory: DataSource.Factory? = null,
    ): DataSource.Factory? {
        val cache = simpleCache ?: return fallbackFactory
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(fallbackFactory)
            .setCacheWriteDataSinkFactory(null)
            .setCacheKeyFactory(sharedCacheKeyFactory)
            .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
    }

    fun wrapDataSourceFactory(
        context: Context,
        upstreamFactory: DataSource.Factory,
        limitMb: Int,
        allowEphemeralForAudioAi: Boolean = false,
    ): DataSource.Factory {
        val effectiveLimit = if (limitMb == 0 && allowEphemeralForAudioAi) EPHEMERAL_AUDIO_RING_MB else limitMb
        val cache = getOrInitCache(context, effectiveLimit) ?: return upstreamFactory
        val sinkFactory = androidx.media3.datasource.cache.CacheDataSink.Factory()
            .setCache(cache)
            .setFragmentSize(CACHE_FRAGMENT_BYTES)
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setCacheWriteDataSinkFactory(sinkFactory)
            .setCacheKeyFactory(sharedCacheKeyFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun stats(context: Context): MediaCacheStats {
        val appCtx = context.applicationContext
        val mediaBytes = dirSizeBytes(File(appCtx.cacheDir, "media_cache"))
        val torrentBytes = dirSizeBytes(File(appCtx.filesDir, "torrent_streams"))
        return MediaCacheStats(mediaCacheBytes = mediaBytes, torrentCacheBytes = torrentBytes)
    }

    @Synchronized
    fun clearAll(context: Context) {
        val appCtx = context.applicationContext
        val cache = simpleCache
        if (cache != null) {
            runCatching {
                cache.keys.toList().forEach { key -> cache.removeResource(key) }
            }
        } else {
            runCatching { File(appCtx.cacheDir, "media_cache").deleteRecursively() }
        }
        runCatching {
            val torrentDir = File(appCtx.filesDir, "torrent_streams")
            torrentDir.listFiles()?.forEach { it.deleteRecursively() }
        }
        com.substream.browser.model.AiTrace.log("CACHE", "clearAll completed")
    }

    private fun dirSizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        var total = 0L
        dir.listFiles()?.forEach { total += dirSizeBytes(it) }
        return total
    }
}
