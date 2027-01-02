package com.substream.browser.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import com.substream.browser.model.SubtitleDisplayMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.emptyPreferences
import org.json.JSONArray

internal val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "substream_settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

data class BookmarkItem(
    val title: String,
    val url: String,
)

data class HistoryItem(
    val title: String,
    val url: String,
    val visitedAtMs: Long = System.currentTimeMillis(),
)

enum class SearchEngine(val displayName: String, val queryUrlTemplate: String) {
    GOOGLE("Google", "https://www.google.com/search?q=%s"),
    DUCKDUCKGO("DuckDuckGo", "https://duckduckgo.com/?q=%s"),
    BRAVE("Brave Search", "https://search.brave.com/search?q=%s"),
    STARTPAGE("Startpage", "https://www.startpage.com/do/search?q=%s"),
}

enum class TranslationEngineMode(val displayName: String) {
    ONLINE_GOOGLE("Google Online"),
    OFFLINE_MLKIT("Offline ML Kit"),
    LOCAL_LLM_LITERT("Local LLM (Context AI)"),
    AUTO_FALLBACK("Auto (Online + Offline)"),
}

data class DomainPreference(
    val host: String,
    val desktopMode: Boolean? = null,
    val targetLangCode: String? = null,
)

enum class DictionaryPreset(val displayName: String, val urlTemplate: String) {
    GOOGLE("Google Define", "https://www.google.com/search?q=define+%s"),
    ALMAANY("Almaany (EN↔AR)", "https://www.almaany.com/en/dict/ar-en/%s/"),
    WIKTIONARY("Wiktionary", "https://en.wiktionary.org/wiki/%s"),
    REVERSO("Reverso Context", "https://context.reverso.net/translation/english-arabic/%s"),
    JISHO("Jisho (Japanese)", "https://jisho.org/search/%s"),
}

data class AppSettings(
    val defaultTargetLangCode: String = "ar",
    val defaultDisplayMode: SubtitleDisplayMode = SubtitleDisplayMode.DUAL,
    val translationEngineMode: TranslationEngineMode = TranslationEngineMode.AUTO_FALLBACK,
    val autoTranslate: Boolean = true,
    val aiFeaturesEnabled: Boolean = true,
    val bitmapSubtitleOcrEnabled: Boolean = true,
    // Rich subtitle appearance settings
    val subtitleFontSizeSp: Float = 18f,
    val originalFontSizeSp: Float = 14f,
    val translatedColorArgb: Long = 0xFFFDE047L, // Warm yellow
    val originalColorArgb: Long = 0xFFF3F4F6L,   // Soft white
    val subtitleBgColorArgb: Long = 0xFF000000L, // Pure black
    val subtitleBgOpacity: Float = 0.72f,
    val subtitleBgPaddingDp: Int = 10,           // Horizontal/vertical padding scale
    val subtitleCornerRadiusDp: Int = 8,
    val subtitleBottomMarginDp: Int = 10,
    val subtitleBoldTranslated: Boolean = true,
    val subtitleTextShadow: Boolean = true,
    val subtitleTranslatedOnTop: Boolean = false,
    // Browser & Player settings
    val homeUrl: String = "https://vidstack.io/player/demo/?framework=react&view=player",
    val searchEngine: SearchEngine = SearchEngine.GOOGLE,
    val customDictionaryUrl: String = DictionaryPreset.GOOGLE.urlTemplate,
    val trackingProtectionEnabled: Boolean = true,
    val desktopMode: Boolean = false,
    val cleanSubtitleAds: Boolean = true,
    val customGlossary: String = "",
    val autoBlockSitePopups: Boolean = false,
    val httpsOnlyMode: Boolean = false,
    val bottomAddressBar: Boolean = false,
    val showVideoDebugStats: Boolean = false,
    val amoledBlackTheme: Boolean = false,
    val dynamicColorTheme: Boolean = false,
    val preferSoftwareDecoder: Boolean = false,
    val detailedVideoSelector: Boolean = true,
    val blockExternalAppLaunches: Boolean = true,
    val blockJsDialogs: Boolean = false,
    val popupAllowedDomains: Set<String> = emptySet(),
    val clearVideosOnUrlChange: Boolean = true,
    val hideAudioLessM3u8: Boolean = true,
    val disableMpegDash: Boolean = false,
    val requireTouchToPlayVideo: Boolean = false,
    val domainPreferences: Map<String, DomainPreference> = emptyMap(),
    val vaultDownloadIds: Set<String> = emptySet(),
    val bookmarks: List<BookmarkItem> = defaultBookmarks,
    val history: List<HistoryItem> = emptyList(),
    val mediaCacheLimitMb: Int = -1, // -1 = Auto, 0 = Off, >0 = MB
    val autoBufferMode: Boolean = true,
    val bufferTargetSec: Int = 180,
    val pauseWhileBufferingOrTranslating: Boolean = false,
    val lastSeenVersion: String = "",
) {
    companion object {
        val defaultBookmarks = listOf(
            BookmarkItem("Vidstack Demo", "https://vidstack.io/player/demo/?framework=react&view=player"),
            BookmarkItem("YouTube", "https://m.youtube.com"),
            BookmarkItem("WebTorrent Free Torrents", "https://webtorrent.io/free-torrents"),
            BookmarkItem("Kodi Video Samples", "https://kodi.wiki/view/Samples"),
            BookmarkItem("FileSamples MKV", "https://filesamples.com/formats/mkv"),
            BookmarkItem("Eyevinn Streaming Samples", "https://github.com/Eyevinn/http-streaming-samples"),
            BookmarkItem("Shaka Player Demo", "https://shaka-player-demo.appspot.com/demo/"),
            BookmarkItem("HLS.js Demo", "https://hlsjs.video-dev.org/demo/"),
            BookmarkItem("IPTV-Org Streams", "https://github.com/iptv-org/iptv"),
            BookmarkItem("Archive.org Movies", "https://archive.org/details/movies"),
        )
    }

    fun parsedGlossary(): Map<String, String> = buildMap {
        customGlossary.lines().forEach { line ->
            val sep = line.indexOf('=')
            if (sep > 0) {
                val src = line.substring(0, sep).trim()
                val dst = line.substring(sep + 1).trim()
                if (src.isNotEmpty() && dst.isNotEmpty()) put(src, dst)
            }
        }
    }
}

class SettingsRepository(private val context: Context) {

    private val db = SubStreamDatabase(context)
    @Volatile private var migratedFromDataStore = false

    val settings: Flow<AppSettings> = combine(
        context.settingsDataStore.data,
        db.bookmarks,
        db.history,
        db.domainPrefs,
    ) { prefs, dbBookmarks, dbHistory, dbDomainPrefs ->
        if (!migratedFromDataStore) {
            migratedFromDataStore = true
            val legBm = prefs[SettingsKeys.BOOKMARKS_JSON]?.let { parseBookmarks(it) }
            val legHist = prefs[SettingsKeys.HISTORY_JSON]?.let { parseHistory(it) }
            val legDom = prefs[SettingsKeys.DOMAIN_PREFS_JSON]?.let { parseDomainPrefs(it) }
            db.seedOrMigrate(legBm, legHist, legDom)
        }
        val modeName = prefs[SettingsKeys.DISPLAY_MODE] ?: SubtitleDisplayMode.DUAL.name
        val mode = runCatching { SubtitleDisplayMode.valueOf(modeName) }
            .getOrDefault(SubtitleDisplayMode.DUAL)
        val engineName = prefs[SettingsKeys.TRANSLATION_ENGINE] ?: TranslationEngineMode.AUTO_FALLBACK.name
        val engineMode = runCatching { TranslationEngineMode.valueOf(engineName) }
            .getOrDefault(TranslationEngineMode.AUTO_FALLBACK)
        val searchEngineName = prefs[SettingsKeys.SEARCH_ENGINE] ?: SearchEngine.GOOGLE.name
        val searchEngine = runCatching { SearchEngine.valueOf(searchEngineName) }
            .getOrDefault(SearchEngine.GOOGLE)
        val vaultIds = prefs[SettingsKeys.VAULT_IDS_JSON]?.let { parseStringSet(it) } ?: emptySet()

        AppSettings(
            defaultTargetLangCode = prefs[SettingsKeys.TARGET_LANG] ?: "ar",
            defaultDisplayMode = mode,
            translationEngineMode = engineMode,
            autoTranslate = prefs[SettingsKeys.AUTO_TRANSLATE] ?: true,
            subtitleFontSizeSp = prefs[SettingsKeys.FONT_SIZE_SP] ?: 18f,
            originalFontSizeSp = prefs[SettingsKeys.ORIG_FONT_SIZE_SP] ?: 14f,
            translatedColorArgb = prefs[SettingsKeys.TRANS_COLOR] ?: 0xFFFDE047L,
            originalColorArgb = prefs[SettingsKeys.ORIG_COLOR] ?: 0xFFF3F4F6L,
            subtitleBgColorArgb = prefs[SettingsKeys.BG_COLOR] ?: 0xFF000000L,
            subtitleBgOpacity = prefs[SettingsKeys.BG_OPACITY] ?: 0.72f,
            subtitleBgPaddingDp = prefs[SettingsKeys.BG_PADDING_DP] ?: 10,
            subtitleCornerRadiusDp = prefs[SettingsKeys.CORNER_RADIUS_DP] ?: 8,
            subtitleBottomMarginDp = prefs[SettingsKeys.BOTTOM_MARGIN_DP] ?: 10,
            subtitleBoldTranslated = prefs[SettingsKeys.BOLD_TRANS] ?: true,
            subtitleTextShadow = prefs[SettingsKeys.TEXT_SHADOW] ?: true,
            subtitleTranslatedOnTop = prefs[SettingsKeys.TRANS_ON_TOP] ?: false,
            homeUrl = prefs[SettingsKeys.HOME_URL] ?: "https://vidstack.io/player/demo/?framework=react&view=player",
            searchEngine = searchEngine,
            customDictionaryUrl = prefs[SettingsKeys.CUSTOM_DICT_URL] ?: DictionaryPreset.GOOGLE.urlTemplate,
            trackingProtectionEnabled = prefs[SettingsKeys.TRACKING_PROTECTION] ?: true,
            desktopMode = prefs[SettingsKeys.DESKTOP_MODE] ?: false,
            cleanSubtitleAds = prefs[SettingsKeys.CLEAN_SUB_ADS] ?: true,
            customGlossary = prefs[SettingsKeys.CUSTOM_GLOSSARY] ?: "",
            autoBlockSitePopups = prefs[SettingsKeys.AUTO_BLOCK_POPUPS] ?: false,
            httpsOnlyMode = prefs[SettingsKeys.HTTPS_ONLY] ?: false,
            bottomAddressBar = prefs[SettingsKeys.BOTTOM_ADDRESS_BAR] ?: false,
            showVideoDebugStats = prefs[SettingsKeys.SHOW_VIDEO_STATS] ?: false,
            amoledBlackTheme = prefs[SettingsKeys.AMOLED_BLACK] ?: false,
            dynamicColorTheme = prefs[SettingsKeys.DYNAMIC_COLOR] ?: false,
            preferSoftwareDecoder = prefs[SettingsKeys.PREFER_SW_DECODER] ?: false,
            detailedVideoSelector = prefs[SettingsKeys.DETAILED_VIDEO_SELECTOR] ?: true,
            blockExternalAppLaunches = prefs[SettingsKeys.BLOCK_EXTERNAL_APPS] ?: true,
            blockJsDialogs = prefs[SettingsKeys.BLOCK_JS_DIALOGS] ?: false,
            popupAllowedDomains = prefs[SettingsKeys.POPUP_ALLOWED_DOMAINS]?.let { parseStringSet(it) } ?: emptySet(),
            clearVideosOnUrlChange = prefs[SettingsKeys.CLEAR_VIDEOS_ON_URL] ?: true,
            hideAudioLessM3u8 = prefs[SettingsKeys.HIDE_AUDIOLESS_M3U8] ?: true,
            disableMpegDash = prefs[SettingsKeys.DISABLE_MPEG_DASH] ?: false,
            requireTouchToPlayVideo = prefs[SettingsKeys.REQUIRE_TOUCH_TO_PLAY] ?: false,
            domainPreferences = dbDomainPrefs,
            vaultDownloadIds = vaultIds,
            bookmarks = dbBookmarks,
            history = dbHistory,
            mediaCacheLimitMb = prefs[SettingsKeys.MEDIA_CACHE_LIMIT_MB] ?: -1,
            autoBufferMode = prefs[SettingsKeys.AUTO_BUFFER_MODE] ?: true,
            bufferTargetSec = (prefs[SettingsKeys.BUFFER_TARGET_SEC] ?: 180).coerceIn(30, 600),
            pauseWhileBufferingOrTranslating = prefs[SettingsKeys.PAUSE_WHILE_BUFFERING] ?: false,
            aiFeaturesEnabled = prefs[SettingsKeys.AI_FEATURES_ENABLED] ?: true,
            bitmapSubtitleOcrEnabled = prefs[SettingsKeys.BITMAP_SUBTITLE_OCR_ENABLED] ?: true,
            lastSeenVersion = prefs[SettingsKeys.LAST_SEEN_VERSION] ?: "",
        )
    }

    suspend fun setMediaCacheLimitMb(limitMb: Int) { context.settingsDataStore.edit { it[SettingsKeys.MEDIA_CACHE_LIMIT_MB] = limitMb }; com.substream.browser.model.AiTrace.recordEvent("SET", "CHANGE", kv = "key=mediaCacheLimitMb val=$limitMb") }
    suspend fun setAutoBufferMode(enabled: Boolean) { context.settingsDataStore.edit { it[SettingsKeys.AUTO_BUFFER_MODE] = enabled }; com.substream.browser.model.AiTrace.recordEvent("SET", "CHANGE", kv = "key=autoBufferMode val=$enabled") }
    suspend fun setBufferTargetSec(sec: Int) { val v = sec.coerceIn(30, 600); context.settingsDataStore.edit { it[SettingsKeys.BUFFER_TARGET_SEC] = v }; com.substream.browser.model.AiTrace.recordEvent("SET", "CHANGE", kv = "key=bufferTargetSec val=$v") }
    suspend fun setPauseWhileBufferingOrTranslating(enabled: Boolean) { context.settingsDataStore.edit { it[SettingsKeys.PAUSE_WHILE_BUFFERING] = enabled }; com.substream.browser.model.AiTrace.recordEvent("SET", "CHANGE", kv = "key=pauseWhileBuffering val=$enabled") }
    suspend fun setAiFeaturesEnabled(enabled: Boolean) { context.settingsDataStore.edit { it[SettingsKeys.AI_FEATURES_ENABLED] = enabled }; com.substream.browser.model.AiTrace.recordEvent("SET", "CHANGE", kv = "key=aiFeaturesEnabled val=$enabled") }
    suspend fun setBitmapSubtitleOcrEnabled(enabled: Boolean) { context.settingsDataStore.edit { it[SettingsKeys.BITMAP_SUBTITLE_OCR_ENABLED] = enabled }; com.substream.browser.model.AiTrace.recordEvent("SET", "CHANGE", kv = "key=bitmapSubtitleOcrEnabled val=$enabled") }

    suspend fun setLastSeenVersion(version: String) {
        context.settingsDataStore.edit { it[SettingsKeys.LAST_SEEN_VERSION] = version }
    }

    suspend fun setDefaultTargetLang(code: String) {
        context.settingsDataStore.edit { it[SettingsKeys.TARGET_LANG] = code }
    }

    suspend fun setDefaultDisplayMode(mode: SubtitleDisplayMode) {
        context.settingsDataStore.edit { it[SettingsKeys.DISPLAY_MODE] = mode.name }
    }

    suspend fun setAutoTranslate(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.AUTO_TRANSLATE] = enabled }
    }

    suspend fun setSubtitleFontSize(sp: Float) {
        context.settingsDataStore.edit { it[SettingsKeys.FONT_SIZE_SP] = sp.coerceIn(12f, 32f) }
    }

    suspend fun setOriginalFontSize(sp: Float) {
        context.settingsDataStore.edit { it[SettingsKeys.ORIG_FONT_SIZE_SP] = sp.coerceIn(10f, 26f) }
    }

    suspend fun setTranslatedColor(argb: Long) {
        context.settingsDataStore.edit { it[SettingsKeys.TRANS_COLOR] = argb }
    }

    suspend fun setOriginalColor(argb: Long) {
        context.settingsDataStore.edit { it[SettingsKeys.ORIG_COLOR] = argb }
    }

    suspend fun setSubtitleBgColor(argb: Long) {
        context.settingsDataStore.edit { it[SettingsKeys.BG_COLOR] = argb }
    }

    suspend fun setSubtitleBgOpacity(opacity: Float) {
        context.settingsDataStore.edit { it[SettingsKeys.BG_OPACITY] = opacity.coerceIn(0f, 1.0f) }
    }

    suspend fun setSubtitleBgPaddingDp(dp: Int) {
        context.settingsDataStore.edit { it[SettingsKeys.BG_PADDING_DP] = dp.coerceIn(2, 24) }
    }

    suspend fun setSubtitleCornerRadiusDp(dp: Int) {
        context.settingsDataStore.edit { it[SettingsKeys.CORNER_RADIUS_DP] = dp.coerceIn(0, 20) }
    }

    suspend fun setSubtitleBottomMarginDp(dp: Int) {
        context.settingsDataStore.edit { it[SettingsKeys.BOTTOM_MARGIN_DP] = dp.coerceIn(0, 80) }
    }

    suspend fun setSubtitleBoldTranslated(bold: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.BOLD_TRANS] = bold }
    }

    suspend fun setSubtitleTextShadow(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.TEXT_SHADOW] = enabled }
    }

    suspend fun setSubtitleTranslatedOnTop(onTop: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.TRANS_ON_TOP] = onTop }
    }

    suspend fun resetSubtitleStyleDefaults() {
        context.settingsDataStore.edit { prefs ->
            prefs.remove(SettingsKeys.FONT_SIZE_SP)
            prefs.remove(SettingsKeys.ORIG_FONT_SIZE_SP)
            prefs.remove(SettingsKeys.TRANS_COLOR)
            prefs.remove(SettingsKeys.ORIG_COLOR)
            prefs.remove(SettingsKeys.BG_COLOR)
            prefs.remove(SettingsKeys.BG_OPACITY)
            prefs.remove(SettingsKeys.BG_PADDING_DP)
            prefs.remove(SettingsKeys.CORNER_RADIUS_DP)
            prefs.remove(SettingsKeys.BOTTOM_MARGIN_DP)
            prefs.remove(SettingsKeys.BOLD_TRANS)
            prefs.remove(SettingsKeys.TEXT_SHADOW)
            prefs.remove(SettingsKeys.TRANS_ON_TOP)
        }
    }

    suspend fun setHomeUrl(url: String) {
        context.settingsDataStore.edit { it[SettingsKeys.HOME_URL] = url.trim() }
    }

    suspend fun setSearchEngine(engine: SearchEngine) {
        context.settingsDataStore.edit { it[SettingsKeys.SEARCH_ENGINE] = engine.name }
    }

    suspend fun setCustomGlossary(glossary: String) {
        context.settingsDataStore.edit { it[SettingsKeys.CUSTOM_GLOSSARY] = glossary }
    }

    suspend fun setTranslationEngineMode(mode: TranslationEngineMode) {
        context.settingsDataStore.edit { it[SettingsKeys.TRANSLATION_ENGINE] = mode.name }
    }

    suspend fun setShowVideoDebugStats(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.SHOW_VIDEO_STATS] = enabled }
    }

    suspend fun setAmoledBlackTheme(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.AMOLED_BLACK] = enabled }
    }

    suspend fun setDynamicColorTheme(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.DYNAMIC_COLOR] = enabled }
    }

    suspend fun setTrackingProtection(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.TRACKING_PROTECTION] = enabled }
    }

    suspend fun setDesktopMode(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.DESKTOP_MODE] = enabled }
    }

    suspend fun setCleanSubtitleAds(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.CLEAN_SUB_ADS] = enabled }
    }

    suspend fun setAutoBlockSitePopups(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.AUTO_BLOCK_POPUPS] = enabled }
    }

    suspend fun setHttpsOnlyMode(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.HTTPS_ONLY] = enabled }
    }

    suspend fun setBottomAddressBar(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.BOTTOM_ADDRESS_BAR] = enabled }
    }

    suspend fun toggleBookmark(title: String, url: String) = withContext(Dispatchers.IO) {
        db.toggleBookmark(title, url)
    }

    suspend fun removeBookmark(url: String) = withContext(Dispatchers.IO) {
        db.removeBookmark(url)
    }

    suspend fun restoreDefaultTestBookmarks() = withContext(Dispatchers.IO) {
        db.restoreDefaultBookmarks()
    }

    suspend fun recordHistory(title: String, url: String) = withContext(Dispatchers.IO) {
        db.recordHistory(title, url)
    }

    suspend fun removeHistoryItem(url: String) = withContext(Dispatchers.IO) {
        db.removeHistoryItem(url)
    }

    suspend fun clearHistory() = withContext(Dispatchers.IO) {
        db.clearHistory()
    }

    suspend fun setCustomDictionaryUrl(urlTemplate: String) {
        context.settingsDataStore.edit { it[SettingsKeys.CUSTOM_DICT_URL] = urlTemplate.trim().ifBlank { DictionaryPreset.GOOGLE.urlTemplate } }
    }

    suspend fun setPreferSoftwareDecoder(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.PREFER_SW_DECODER] = enabled }
    }

    suspend fun setDetailedVideoSelector(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.DETAILED_VIDEO_SELECTOR] = enabled }
    }

    suspend fun setBlockExternalAppLaunches(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.BLOCK_EXTERNAL_APPS] = enabled }
    }

    suspend fun setBlockJsDialogs(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.BLOCK_JS_DIALOGS] = enabled }
    }

    suspend fun togglePopupAllowedDomain(host: String) {
        val clean = host.trim().lowercase()
        if (clean.isEmpty()) return
        context.settingsDataStore.edit { prefs ->
            val current = prefs[SettingsKeys.POPUP_ALLOWED_DOMAINS]?.let { parseStringSet(it) } ?: emptySet()
            val next = if (clean in current) current - clean else current + clean
            prefs[SettingsKeys.POPUP_ALLOWED_DOMAINS] = org.json.JSONArray(next.toList()).toString()
        }
    }

    suspend fun setClearVideosOnUrlChange(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.CLEAR_VIDEOS_ON_URL] = enabled }
    }

    suspend fun resetTranslationSettings() {
        val d = AppSettings()
        context.settingsDataStore.edit {
            it[SettingsKeys.TARGET_LANG] = d.defaultTargetLangCode
            it[SettingsKeys.DISPLAY_MODE] = d.defaultDisplayMode.name
            it[SettingsKeys.TRANSLATION_ENGINE] = d.translationEngineMode.name
            it[SettingsKeys.AUTO_TRANSLATE] = d.autoTranslate
            it[SettingsKeys.CLEAN_SUB_ADS] = d.cleanSubtitleAds
            it[SettingsKeys.CUSTOM_DICT_URL] = d.customDictionaryUrl
            it[SettingsKeys.CUSTOM_GLOSSARY] = d.customGlossary
        }
    }

    suspend fun resetBrowserSettings() {
        val d = AppSettings()
        context.settingsDataStore.edit {
            it[SettingsKeys.HOME_URL] = d.homeUrl
            it[SettingsKeys.SEARCH_ENGINE] = d.searchEngine.name
            it[SettingsKeys.TRACKING_PROTECTION] = d.trackingProtectionEnabled
            it[SettingsKeys.DESKTOP_MODE] = d.desktopMode
            it[SettingsKeys.AUTO_BLOCK_POPUPS] = d.autoBlockSitePopups
            it[SettingsKeys.HTTPS_ONLY] = d.httpsOnlyMode
            it[SettingsKeys.BLOCK_EXTERNAL_APPS] = d.blockExternalAppLaunches
            it[SettingsKeys.BLOCK_JS_DIALOGS] = d.blockJsDialogs
            it[SettingsKeys.CLEAR_VIDEOS_ON_URL] = d.clearVideosOnUrlChange
            it[SettingsKeys.HIDE_AUDIOLESS_M3U8] = d.hideAudioLessM3u8
            it[SettingsKeys.DISABLE_MPEG_DASH] = d.disableMpegDash
            it[SettingsKeys.REQUIRE_TOUCH_TO_PLAY] = d.requireTouchToPlayVideo
        }
    }

    suspend fun resetAppearancePlayerSettings() {
        val d = AppSettings()
        context.settingsDataStore.edit {
            it[SettingsKeys.AMOLED_BLACK] = d.amoledBlackTheme
            it[SettingsKeys.DYNAMIC_COLOR] = d.dynamicColorTheme
            it[SettingsKeys.BOTTOM_ADDRESS_BAR] = d.bottomAddressBar
            it[SettingsKeys.SHOW_VIDEO_STATS] = d.showVideoDebugStats
            it[SettingsKeys.PREFER_SW_DECODER] = d.preferSoftwareDecoder
            it[SettingsKeys.DETAILED_VIDEO_SELECTOR] = d.detailedVideoSelector
            it[SettingsKeys.AUTO_BUFFER_MODE] = d.autoBufferMode
            it[SettingsKeys.BUFFER_TARGET_SEC] = d.bufferTargetSec
            it[SettingsKeys.PAUSE_WHILE_BUFFERING] = d.pauseWhileBufferingOrTranslating
            it[SettingsKeys.MEDIA_CACHE_LIMIT_MB] = d.mediaCacheLimitMb
        }
    }

    suspend fun setHideAudioLessM3u8(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.HIDE_AUDIOLESS_M3U8] = enabled }
    }

    suspend fun setDisableMpegDash(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.DISABLE_MPEG_DASH] = enabled }
    }

    suspend fun setRequireTouchToPlayVideo(enabled: Boolean) {
        context.settingsDataStore.edit { it[SettingsKeys.REQUIRE_TOUCH_TO_PLAY] = enabled }
    }

    suspend fun saveDomainPreference(host: String, desktopMode: Boolean?, targetLangCode: String?) = withContext(Dispatchers.IO) {
        db.saveDomainPreference(host, desktopMode, targetLangCode)
    }

    suspend fun toggleVaultDownload(downloadId: String) {
        context.settingsDataStore.edit { prefs ->
            val set = (prefs[SettingsKeys.VAULT_IDS_JSON]?.let { parseStringSet(it) } ?: emptySet()).toMutableSet()
            if (!set.add(downloadId)) set.remove(downloadId)
            prefs[SettingsKeys.VAULT_IDS_JSON] = JSONArray(set.toList()).toString()
        }
    }

    private fun parseDomainPrefs(raw: String): Map<String, DomainPreference> = runCatching {
        val arr = JSONArray(raw)
        buildMap {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val host = o.optString("host").trim().lowercase()
                if (host.isEmpty()) continue
                val dm = if (o.has("desktop") && !o.isNull("desktop")) o.optBoolean("desktop") else null
                val lang = if (o.has("lang") && !o.isNull("lang")) o.optString("lang").takeIf { it.isNotBlank() } else null
                put(host, DomainPreference(host, dm, lang))
            }
        }
    }.getOrDefault(emptyMap())

    private fun parseStringSet(raw: String): Set<String> = runCatching {
        val arr = JSONArray(raw)
        buildSet {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i)
                if (s.isNotBlank()) add(s)
            }
        }
    }.getOrDefault(emptySet())

    private fun parseBookmarks(raw: String): List<BookmarkItem> = runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val t = o.optString("title")
                val u = o.optString("url")
                if (u.isNotBlank()) add(BookmarkItem(t.ifBlank { u }, u))
            }
        }
    }.getOrDefault(AppSettings.defaultBookmarks)

    private fun parseHistory(raw: String): List<HistoryItem> = runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val t = o.optString("title")
                val u = o.optString("url")
                val ts = o.optLong("ts", 0L)
                if (u.isNotBlank()) add(HistoryItem(t.ifBlank { u }, u, ts))
            }
        }
    }.getOrDefault(emptyList())
}
