package com.substream.browser.data

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey

/**
 * Single source of truth for all DataStore preference keys.
 * Persisted string names MUST NEVER change without a migration.
 */
object SettingsKeys {
    // Subtitle & AI
    val TARGET_LANG = stringPreferencesKey("default_target_lang")
    val DISPLAY_MODE = stringPreferencesKey("default_display_mode")
    val TRANSLATION_ENGINE = stringPreferencesKey("translation_engine_mode")
    val AUTO_TRANSLATE = booleanPreferencesKey("auto_translate")
    val AI_FEATURES_ENABLED = booleanPreferencesKey("ai_features_enabled")
    val BITMAP_SUBTITLE_OCR_ENABLED = booleanPreferencesKey("bitmap_subtitle_ocr_enabled")
    val CLEAN_SUB_ADS = booleanPreferencesKey("clean_subtitle_ads")
    val CUSTOM_GLOSSARY = stringPreferencesKey("custom_glossary")
    val CUSTOM_DICT_URL = stringPreferencesKey("custom_dictionary_url")

    // Subtitle appearance
    val FONT_SIZE_SP = floatPreferencesKey("subtitle_font_size_sp")
    val ORIG_FONT_SIZE_SP = floatPreferencesKey("original_font_size_sp")
    val TRANS_COLOR = longPreferencesKey("translated_color_argb")
    val ORIG_COLOR = longPreferencesKey("original_color_argb")
    val BG_COLOR = longPreferencesKey("subtitle_bg_color_argb")
    val BG_OPACITY = floatPreferencesKey("subtitle_bg_opacity")
    val BG_PADDING_DP = intPreferencesKey("subtitle_bg_padding_dp")
    val CORNER_RADIUS_DP = intPreferencesKey("subtitle_corner_radius_dp")
    val BOTTOM_MARGIN_DP = intPreferencesKey("subtitle_bottom_margin_dp")
    val BOLD_TRANS = booleanPreferencesKey("subtitle_bold_translated")
    val TEXT_SHADOW = booleanPreferencesKey("subtitle_text_shadow")
    val TRANS_ON_TOP = booleanPreferencesKey("subtitle_translated_on_top")

    // Browser & privacy
    val HOME_URL = stringPreferencesKey("home_url")
    val SEARCH_ENGINE = stringPreferencesKey("search_engine")
    val TRACKING_PROTECTION = booleanPreferencesKey("tracking_protection")
    val DESKTOP_MODE = booleanPreferencesKey("desktop_mode")
    val AUTO_BLOCK_POPUPS = booleanPreferencesKey("auto_block_site_popups")
    val HTTPS_ONLY = booleanPreferencesKey("https_only_mode")
    val BOTTOM_ADDRESS_BAR = booleanPreferencesKey("bottom_address_bar")
    val BLOCK_EXTERNAL_APPS = booleanPreferencesKey("block_external_app_launches")
    val BLOCK_JS_DIALOGS = booleanPreferencesKey("block_js_dialogs")
    val POPUP_ALLOWED_DOMAINS = stringPreferencesKey("popup_allowed_domains_json")
    val CLEAR_VIDEOS_ON_URL = booleanPreferencesKey("clear_videos_on_url_change")
    val HIDE_AUDIOLESS_M3U8 = booleanPreferencesKey("hide_audioless_m3u8")
    val DISABLE_MPEG_DASH = booleanPreferencesKey("disable_mpeg_dash")
    val REQUIRE_TOUCH_TO_PLAY = booleanPreferencesKey("require_touch_to_play_video")

    // Player & cache
    val PREFER_SW_DECODER = booleanPreferencesKey("prefer_software_decoder")
    val DETAILED_VIDEO_SELECTOR = booleanPreferencesKey("detailed_video_selector")
    val SHOW_VIDEO_STATS = booleanPreferencesKey("show_video_debug_stats")
    val MEDIA_CACHE_LIMIT_MB = intPreferencesKey("media_cache_limit_mb")
    val AUTO_BUFFER_MODE = booleanPreferencesKey("auto_buffer_mode")
    val BUFFER_TARGET_SEC = intPreferencesKey("buffer_target_sec")
    val PAUSE_WHILE_BUFFERING = booleanPreferencesKey("pause_while_buffering")

    // Theme, vault & legacy migrations
    val AMOLED_BLACK = booleanPreferencesKey("amoled_black_theme")
    val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color_theme")
    val DOMAIN_PREFS_JSON = stringPreferencesKey("domain_preferences_json")
    val VAULT_IDS_JSON = stringPreferencesKey("vault_download_ids_json")
    val BOOKMARKS_JSON = stringPreferencesKey("bookmarks_json")
    val HISTORY_JSON = stringPreferencesKey("history_json")
    val LAST_SEEN_VERSION = stringPreferencesKey("last_seen_version")

    val allKeys: List<Preferences.Key<*>> = listOf(
        TARGET_LANG, DISPLAY_MODE, TRANSLATION_ENGINE, AUTO_TRANSLATE,
        AI_FEATURES_ENABLED, BITMAP_SUBTITLE_OCR_ENABLED, CLEAN_SUB_ADS,
        CUSTOM_GLOSSARY, CUSTOM_DICT_URL, FONT_SIZE_SP, ORIG_FONT_SIZE_SP,
        TRANS_COLOR, ORIG_COLOR, BG_COLOR, BG_OPACITY, BG_PADDING_DP,
        CORNER_RADIUS_DP, BOTTOM_MARGIN_DP, BOLD_TRANS, TEXT_SHADOW, TRANS_ON_TOP,
        HOME_URL, SEARCH_ENGINE, TRACKING_PROTECTION, DESKTOP_MODE,
        AUTO_BLOCK_POPUPS, HTTPS_ONLY, BOTTOM_ADDRESS_BAR, BLOCK_EXTERNAL_APPS,
        BLOCK_JS_DIALOGS, POPUP_ALLOWED_DOMAINS, CLEAR_VIDEOS_ON_URL,
        HIDE_AUDIOLESS_M3U8, DISABLE_MPEG_DASH, REQUIRE_TOUCH_TO_PLAY,
        PREFER_SW_DECODER, DETAILED_VIDEO_SELECTOR, SHOW_VIDEO_STATS,
        MEDIA_CACHE_LIMIT_MB, AUTO_BUFFER_MODE, BUFFER_TARGET_SEC,
        PAUSE_WHILE_BUFFERING, AMOLED_BLACK, DYNAMIC_COLOR,
        DOMAIN_PREFS_JSON, VAULT_IDS_JSON, BOOKMARKS_JSON, HISTORY_JSON,
        LAST_SEEN_VERSION,
    )
}
