package com.substream.browser.data

/**
 * AI-NOTE (ROADMAP B6): One-tap subtitle looks. Pure data (unit-tested) — applied by `settings/SubtitlePresetRow.kt`
 * through the existing SettingsRepository setters. Keep values inside the slider ranges used by SubtitleStyleControls
 * (translated 12..32, original 10..26, opacity 0..1, padding 2..24, radius 0..20, margin 0..80).
 */
data class SubtitlePreset(
    val name: String,
    val translatedSizeSp: Float,
    val originalSizeSp: Float,
    val translatedColorArgb: Long,
    val originalColorArgb: Long,
    val bgColorArgb: Long,
    val bgOpacity: Float,
    val paddingDp: Int,
    val cornerRadiusDp: Int,
    val bottomMarginDp: Int,
    val boldTranslated: Boolean,
    val textShadow: Boolean,
)

object SubtitlePresets {
    val ALL: List<SubtitlePreset> = listOf(
        SubtitlePreset("Cinema", 18f, 14f, 0xFFFDE047L, 0xFFF3F4F6L, 0xFF000000L, 0.72f, 10, 8, 10, true, true),
        SubtitlePreset("High Contrast", 22f, 16f, 0xFFFFFFFFL, 0xFFFDE047L, 0xFF000000L, 0.95f, 12, 6, 14, true, true),
        SubtitlePreset("Large Arabic", 28f, 16f, 0xFFFFFFFFL, 0xFFCBD5E1L, 0xFF111827L, 0.85f, 14, 10, 18, true, true),
        SubtitlePreset("Minimal", 16f, 12f, 0xFFFFFFFFL, 0xFFCBD5E1L, 0xFF000000L, 0.0f, 4, 0, 8, false, true),
    )
}
