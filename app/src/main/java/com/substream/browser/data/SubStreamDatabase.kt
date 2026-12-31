package com.substream.browser.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lightweight SQLite store for growing user collections (bookmarks, history, per-site preferences)
 * so Preferences DataStore only holds small scalar settings and never re-serializes large JSON blobs.
 */
class SubStreamDatabase(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    "substream_library.db",
    null,
    1,
) {
    private val _bookmarks = MutableStateFlow<List<BookmarkItem>>(emptyList())
    val bookmarks: StateFlow<List<BookmarkItem>> = _bookmarks.asStateFlow()

    private val _history = MutableStateFlow<List<HistoryItem>>(emptyList())
    val history: StateFlow<List<HistoryItem>> = _history.asStateFlow()

    private val _domainPrefs = MutableStateFlow<Map<String, DomainPreference>>(emptyMap())
    val domainPrefs: StateFlow<Map<String, DomainPreference>> = _domainPrefs.asStateFlow()

    init {
        setWriteAheadLoggingEnabled(true)
        refreshAll()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS bookmarks (url TEXT PRIMARY KEY, title TEXT NOT NULL, sort_order INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE IF NOT EXISTS history (url TEXT PRIMARY KEY, title TEXT NOT NULL, visited_at INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_history_ts ON history(visited_at DESC)")
        db.execSQL("CREATE TABLE IF NOT EXISTS domain_prefs (host TEXT PRIMARY KEY, desktop_mode INTEGER, target_lang_code TEXT)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    @Synchronized
    fun refreshAll() {
        _bookmarks.value = readBookmarks()
        _history.value = readHistory()
        _domainPrefs.value = readDomainPrefs()
    }

    @Synchronized
    fun seedOrMigrate(
        legacyBookmarks: List<BookmarkItem>?,
        legacyHistory: List<HistoryItem>?,
        legacyDomainPrefs: Map<String, DomainPreference>?,
    ) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (isTableEmpty(db, "bookmarks")) {
                val seed = legacyBookmarks ?: AppSettings.defaultBookmarks
                seed.forEachIndexed { idx, bm ->
                    db.insertWithOnConflict("bookmarks", null, ContentValues().apply {
                        put("url", bm.url)
                        put("title", bm.title)
                        put("sort_order", idx)
                    }, SQLiteDatabase.CONFLICT_IGNORE)
                }
            }
            if (!legacyHistory.isNullOrEmpty() && isTableEmpty(db, "history")) {
                legacyHistory.take(150).forEach { h ->
                    db.insertWithOnConflict("history", null, ContentValues().apply {
                        put("url", h.url)
                        put("title", h.title)
                        put("visited_at", h.visitedAtMs)
                    }, SQLiteDatabase.CONFLICT_REPLACE)
                }
            }
            if (!legacyDomainPrefs.isNullOrEmpty() && isTableEmpty(db, "domain_prefs")) {
                legacyDomainPrefs.values.forEach { p ->
                    db.insertWithOnConflict("domain_prefs", null, ContentValues().apply {
                        put("host", p.host)
                        if (p.desktopMode != null) put("desktop_mode", if (p.desktopMode) 1 else 0) else putNull("desktop_mode")
                        if (p.targetLangCode != null) put("target_lang_code", p.targetLangCode) else putNull("target_lang_code")
                    }, SQLiteDatabase.CONFLICT_REPLACE)
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        refreshAll()
    }

    @Synchronized
    fun toggleBookmark(title: String, url: String) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) return
        val db = writableDatabase
        val exists = db.rawQuery("SELECT 1 FROM bookmarks WHERE url = ? LIMIT 1", arrayOf(cleanUrl)).use { it.moveToFirst() }
        if (exists) {
            db.delete("bookmarks", "url = ?", arrayOf(cleanUrl))
        } else {
            val label = title.trim().take(120).ifBlank {
                cleanUrl.removePrefix("https://").removePrefix("http://").substringBefore("/")
            }
            val minOrder = db.rawQuery("SELECT COALESCE(MIN(sort_order), 0) FROM bookmarks", null).use {
                if (it.moveToFirst()) it.getInt(0) - 1 else 0
            }
            db.insertWithOnConflict("bookmarks", null, ContentValues().apply {
                put("url", cleanUrl)
                put("title", label)
                put("sort_order", minOrder)
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }
        _bookmarks.value = readBookmarks()
    }

    @Synchronized
    fun removeBookmark(url: String) {
        writableDatabase.delete("bookmarks", "url = ?", arrayOf(url))
        _bookmarks.value = readBookmarks()
    }

    @Synchronized
    fun restoreDefaultBookmarks() {
        val db = writableDatabase
        val maxOrder = db.rawQuery("SELECT COALESCE(MAX(sort_order), 0) FROM bookmarks", null).use {
            if (it.moveToFirst()) it.getInt(0) + 1 else 0
        }
        AppSettings.defaultBookmarks.forEachIndexed { idx, bm ->
            db.insertWithOnConflict("bookmarks", null, ContentValues().apply {
                put("url", bm.url)
                put("title", bm.title)
                put("sort_order", maxOrder + idx)
            }, SQLiteDatabase.CONFLICT_IGNORE)
        }
        _bookmarks.value = readBookmarks()
    }

    @Synchronized
    fun recordHistory(title: String, url: String) {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) return
        val label = title.trim().ifBlank {
            cleanUrl.removePrefix("https://").removePrefix("http://").substringBefore("/")
        }
        val db = writableDatabase
        db.insertWithOnConflict("history", null, ContentValues().apply {
            put("url", cleanUrl)
            put("title", label)
            put("visited_at", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
        db.execSQL("DELETE FROM history WHERE url NOT IN (SELECT url FROM history ORDER BY visited_at DESC LIMIT 150)")
        _history.value = readHistory()
    }

    @Synchronized
    fun removeHistoryItem(url: String) {
        writableDatabase.delete("history", "url = ?", arrayOf(url))
        _history.value = readHistory()
    }

    @Synchronized
    fun clearHistory() {
        writableDatabase.delete("history", null, null)
        _history.value = emptyList()
    }

    @Synchronized
    fun saveDomainPreference(host: String, desktopMode: Boolean?, targetLangCode: String?) {
        val cleanHost = host.trim().lowercase()
        if (cleanHost.isEmpty()) return
        val db = writableDatabase
        if (desktopMode == null && targetLangCode == null) {
            db.delete("domain_prefs", "host = ?", arrayOf(cleanHost))
        } else {
            db.insertWithOnConflict("domain_prefs", null, ContentValues().apply {
                put("host", cleanHost)
                if (desktopMode != null) put("desktop_mode", if (desktopMode) 1 else 0) else putNull("desktop_mode")
                if (targetLangCode != null) put("target_lang_code", targetLangCode) else putNull("target_lang_code")
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }
        _domainPrefs.value = readDomainPrefs()
    }

    private fun isTableEmpty(db: SQLiteDatabase, table: String): Boolean =
        db.rawQuery("SELECT 1 FROM $table LIMIT 1", null).use { !it.moveToFirst() }

    private fun readBookmarks(): List<BookmarkItem> = readableDatabase.rawQuery(
        "SELECT title, url FROM bookmarks ORDER BY sort_order ASC",
        null,
    ).use { c ->
        buildList {
            while (c.moveToNext()) add(BookmarkItem(c.getString(0), c.getString(1)))
        }
    }

    private fun readHistory(): List<HistoryItem> = readableDatabase.rawQuery(
        "SELECT title, url, visited_at FROM history ORDER BY visited_at DESC LIMIT 150",
        null,
    ).use { c ->
        buildList {
            while (c.moveToNext()) add(HistoryItem(c.getString(0), c.getString(1), c.getLong(2)))
        }
    }

    private fun readDomainPrefs(): Map<String, DomainPreference> = readableDatabase.rawQuery(
        "SELECT host, desktop_mode, target_lang_code FROM domain_prefs",
        null,
    ).use { c ->
        buildMap {
            while (c.moveToNext()) {
                val host = c.getString(0)
                val dm = if (c.isNull(1)) null else c.getInt(1) != 0
                val lang = if (c.isNull(2)) null else c.getString(2)
                put(host, DomainPreference(host, dm, lang))
            }
        }
    }
}
