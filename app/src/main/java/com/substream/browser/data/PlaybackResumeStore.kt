package com.substream.browser.data

import android.content.Context
import org.json.JSONObject
import java.io.File

data class ResumeMeta(
    val positionMs: Long = 0L,
    val subOffsetMs: Long = 0L,
    val subLang: String = "",
)

/**
 * Persists last watched playback positions, subtitle sync offset, and preferred subtitle
 * language per video/page key (capped at 80 entries) so movies/episodes resume seamlessly.
 */
class PlaybackResumeStore(context: Context) {

    private val appCtx = context.applicationContext
    private val file by lazy { File(appCtx.filesDir, "resume_positions.json") }
    private val map = LinkedHashMap<String, ResumeMeta>(64, 0.75f, true)

    private val loadedLatch = java.util.concurrent.CountDownLatch(1)

    init {
        Thread {
            try { loadFromDisk() } finally { loadedLatch.countDown() }
        }.apply { isDaemon = true; name = "ResumeStoreInit"; start() }
    }

    @Synchronized
    fun getPositionMs(key: String): Long = getMeta(key).positionMs

    @Synchronized
    fun getMeta(key: String): ResumeMeta {
        if (key.isBlank()) return ResumeMeta()
        return map[normalizeKey(key)] ?: ResumeMeta()
    }

    @Synchronized
    fun savePosition(
        key: String,
        positionMs: Long,
        durationMs: Long,
        subOffsetMs: Long = 0L,
        subLang: String = "",
    ) {
        if (key.isBlank() || durationMs < 60_000L) return
        val norm = normalizeKey(key)
        if (positionMs < 5_000L || positionMs >= (durationMs * 0.95).toLong()) {
            if (map.remove(norm) != null) schedulePersist()
            return
        }
        val prev = map[norm]
        val samePos = prev != null && kotlin.math.abs(positionMs - prev.positionMs) < 3_000L
        val sameMeta = prev != null && prev.subOffsetMs == subOffsetMs && prev.subLang == subLang
        if (samePos && sameMeta) return
        map[norm] = ResumeMeta(positionMs = positionMs, subOffsetMs = subOffsetMs, subLang = subLang)
        while (map.size > 80) {
            val oldest = map.entries.firstOrNull()?.key ?: break
            map.remove(oldest)
        }
        schedulePersist()
    }

    private fun normalizeKey(raw: String): String = raw.trim().take(240)

    @Synchronized
    private fun loadFromDisk() {
        runCatching {
            if (!file.exists()) return
            val obj = JSONObject(file.readText())
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val child = obj.optJSONObject(k)
                if (child != null) {
                    val pos = child.optLong("pos", 0L)
                    if (pos > 0L) {
                        map.putIfAbsent(k, ResumeMeta(pos, child.optLong("off", 0L), child.optString("lang", "")))
                    }
                } else {
                    val v = obj.optLong(k, 0L)
                    if (v > 0L) map.putIfAbsent(k, ResumeMeta(positionMs = v))
                }
            }
        }.onFailure { com.substream.browser.model.AiTrace.log("RESUME_LOAD_ERR", it.message ?: "load failed") }
    }

    private fun schedulePersist() {
        val snapshot = synchronized(this) { map.toMap() }
        Thread { persistSnapshot(snapshot) }.apply { isDaemon = true; start() }
    }

    private fun persistSnapshot(snapshot: Map<String, ResumeMeta>) {
        runCatching {
            val obj = JSONObject()
            for ((k, m) in snapshot) {
                obj.put(k, JSONObject().put("pos", m.positionMs).put("off", m.subOffsetMs).put("lang", m.subLang))
            }
            val atomic = androidx.core.util.AtomicFile(file)
            val stream = atomic.startWrite()
            try {
                stream.write(obj.toString().toByteArray(Charsets.UTF_8))
                atomic.finishWrite(stream)
            } catch (t: Throwable) {
                atomic.failWrite(stream)
                throw t
            }
        }.onFailure { com.substream.browser.model.AiTrace.log("RESUME_SAVE_ERR", it.message ?: "save failed") }
    }
}
