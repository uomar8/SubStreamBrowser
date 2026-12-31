package com.substream.browser.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsKeysContractTest {

    @Test
    fun `all DataStore key names are unique and non-blank`() {
        val names = SettingsKeys.allKeys.map { it.name }
        assertTrue(names.all { it.isNotBlank() })
        assertEquals("Duplicate DataStore key names detected", names.size, names.toSet().size)
    }

    @Test
    fun `critical persisted key names stay backward compatible`() {
        val expected = listOf(
            SettingsKeys.TARGET_LANG.name to "default_target_lang",
            SettingsKeys.AI_FEATURES_ENABLED.name to "ai_features_enabled",
            SettingsKeys.BITMAP_SUBTITLE_OCR_ENABLED.name to "bitmap_subtitle_ocr_enabled",
            SettingsKeys.VAULT_IDS_JSON.name to "vault_download_ids_json",
            SettingsKeys.BOOKMARKS_JSON.name to "bookmarks_json",
            SettingsKeys.HISTORY_JSON.name to "history_json",
            SettingsKeys.DOMAIN_PREFS_JSON.name to "domain_preferences_json",
            SettingsKeys.LAST_SEEN_VERSION.name to "last_seen_version",
            SettingsKeys.PREFER_SW_DECODER.name to "prefer_software_decoder",
            SettingsKeys.MEDIA_CACHE_LIMIT_MB.name to "media_cache_limit_mb",
        )
        expected.forEach { (actualName, expectedName) ->
            assertEquals(expectedName, actualName)
        }
    }
}
