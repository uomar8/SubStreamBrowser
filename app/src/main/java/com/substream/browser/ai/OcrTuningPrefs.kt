package com.substream.browser.ai

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class OcrPreprocessMode(val label: String) {
    AUTO("Auto"),
    NONE("None"),
    ENHANCE_CONTRAST("Contrast"),
    INVERT_LIGHT_TEXT("Invert"),
}

enum class OcrPreset(
    val label: String,
    val subtitle: String,
    val preprocessMode: OcrPreprocessMode,
    val maxImageWidthPx: Int,
    val upscaleSmallBitmaps: Boolean,
    val dedupeGridSize: Int,
    val colorTolerance: Int,
    val minIntervalMs: Long,
    val minConfidence: Float,
    val minLineChars: Int,
    val minAlphaNumRatio: Float,
    val stripNoiseSymbols: Boolean,
    val mergeLines: Boolean,
    val maxLines: Int,
) {
    AUTO(
        label = "Auto",
        subtitle = "Balanced for most .mkv PGS / VobSub tracks",
        preprocessMode = OcrPreprocessMode.AUTO,
        maxImageWidthPx = 1280,
        upscaleSmallBitmaps = true,
        dedupeGridSize = 8,
        colorTolerance = 0,
        minIntervalMs = 150L,
        minConfidence = 0.45f,
        minLineChars = 2,
        minAlphaNumRatio = 0.2f,
        stripNoiseSymbols = true,
        mergeLines = false,
        maxLines = 4,
    ),
    FAST(
        label = "Fast",
        subtitle = "Downscales large frames & throttles rapid cues",
        preprocessMode = OcrPreprocessMode.NONE,
        maxImageWidthPx = 960,
        upscaleSmallBitmaps = false,
        dedupeGridSize = 6,
        colorTolerance = 12,
        minIntervalMs = 150L,
        minConfidence = 0.3f,
        minLineChars = 2,
        minAlphaNumRatio = 0.3f,
        stripNoiseSymbols = true,
        mergeLines = false,
        maxLines = 3,
    ),
    QUALITY(
        label = "Quality",
        subtitle = "High-res + contrast boost for stylized/faded subs",
        preprocessMode = OcrPreprocessMode.ENHANCE_CONTRAST,
        maxImageWidthPx = 1600,
        upscaleSmallBitmaps = true,
        dedupeGridSize = 10,
        colorTolerance = 0,
        minIntervalMs = 0L,
        minConfidence = 0.2f,
        minLineChars = 1,
        minAlphaNumRatio = 0.2f,
        stripNoiseSymbols = true,
        mergeLines = false,
        maxLines = 5,
    ),
    NOISY_SCAN(
        label = "Noisy Scan",
        subtitle = "Strict confidence & symbol cleanup for dirty tracks",
        preprocessMode = OcrPreprocessMode.INVERT_LIGHT_TEXT,
        maxImageWidthPx = 1280,
        upscaleSmallBitmaps = true,
        dedupeGridSize = 8,
        colorTolerance = 16,
        minIntervalMs = 50L,
        minConfidence = 0.6f,
        minLineChars = 2,
        minAlphaNumRatio = 0.4f,
        stripNoiseSymbols = true,
        mergeLines = false,
        maxLines = 4,
    ),
}

data class OcrTuningConfig(
    val preset: OcrPreset = OcrPreset.AUTO,
    val preprocessMode: OcrPreprocessMode = OcrPreprocessMode.AUTO,
    val maxImageWidthPx: Int = 1280,
    val upscaleSmallBitmaps: Boolean = true,
    val dedupeGridSize: Int = 8,
    val colorTolerance: Int = 0,
    val minIntervalMs: Long = 150L,
    val minConfidence: Float = 0.45f,
    val minLineChars: Int = 2,
    val minAlphaNumRatio: Float = 0.2f,
    val stripNoiseSymbols: Boolean = true,
    val mergeLines: Boolean = false,
    val maxLines: Int = 4,
) {
    fun withPreset(p: OcrPreset): OcrTuningConfig = copy(
        preset = p,
        preprocessMode = p.preprocessMode,
        maxImageWidthPx = p.maxImageWidthPx,
        upscaleSmallBitmaps = p.upscaleSmallBitmaps,
        dedupeGridSize = p.dedupeGridSize,
        colorTolerance = p.colorTolerance,
        minIntervalMs = p.minIntervalMs,
        minConfidence = p.minConfidence,
        minLineChars = p.minLineChars,
        minAlphaNumRatio = p.minAlphaNumRatio,
        stripNoiseSymbols = p.stripNoiseSymbols,
        mergeLines = p.mergeLines,
        maxLines = p.maxLines,
    ).sanitized()

    fun sanitized(): OcrTuningConfig = copy(
        maxImageWidthPx = maxImageWidthPx.coerceIn(640, 1920),
        dedupeGridSize = dedupeGridSize.coerceIn(4, 16),
        colorTolerance = colorTolerance.coerceIn(0, 48),
        minIntervalMs = minIntervalMs.coerceIn(0L, 500L),
        minConfidence = minConfidence.coerceIn(0f, 0.95f),
        minLineChars = minLineChars.coerceIn(1, 6),
        minAlphaNumRatio = minAlphaNumRatio.coerceIn(0f, 0.8f),
        maxLines = maxLines.coerceIn(1, 6),
    )

    fun toSummaryString(): String =
        "preset=${preset.name} prep=${preprocessMode.name} maxW=$maxImageWidthPx up=${upscaleSmallBitmaps} " +
            "grid=${dedupeGridSize} tol=${colorTolerance} gap=${minIntervalMs}ms " +
            "conf=${(minConfidence * 100).toInt()}% minCh=$minLineChars ratio=${(minAlphaNumRatio * 100).toInt()}% " +
            "strip=$stripNoiseSymbols merge=$mergeLines maxL=$maxLines"
}

/**
 * Pure-Kotlin SharedPreferences store for Bitmap Subtitle OCR presets & advanced parameters.
 * Lives in leaf package `ai/` so `subtitle/` and `settings/` can share it cleanly.
 */
class OcrTuningPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("substream_ocr_tuning", Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(read())
    val config: StateFlow<OcrTuningConfig> = _config.asStateFlow()

    fun update(transform: (OcrTuningConfig) -> OcrTuningConfig) {
        val next = transform(_config.value).sanitized()
        if (next != _config.value) {
            _config.value = next
            write(next)
            com.substream.browser.model.AiTrace.log("SETTINGS_OCR", next.toSummaryString())
        }
    }

    fun applyPreset(preset: OcrPreset) = update { it.withPreset(preset) }

    fun applyPerformanceProfile(resolved: ResolvedAiTuning) = update { current ->
        current.copy(
            preset = when (resolved.profile) {
                AiPerformanceProfile.FAST -> OcrPreset.FAST
                AiPerformanceProfile.BALANCED -> OcrPreset.AUTO
                AiPerformanceProfile.MAX_QUALITY -> OcrPreset.QUALITY
            },
            preprocessMode = resolved.ocrPreprocessMode,
            maxImageWidthPx = resolved.ocrMaxWidthPx,
            minIntervalMs = resolved.ocrMinIntervalMs,
        )
    }

    fun resetToAuto() = update { OcrTuningConfig().withPreset(OcrPreset.AUTO) }

    private fun read(): OcrTuningConfig {
        if (!prefs.contains("preset")) return OcrTuningConfig()
        val preset = runCatching { OcrPreset.valueOf(prefs.getString("preset", OcrPreset.AUTO.name) ?: OcrPreset.AUTO.name) }
            .getOrDefault(OcrPreset.AUTO)
        val prep = runCatching { OcrPreprocessMode.valueOf(prefs.getString("prep", preset.preprocessMode.name) ?: preset.preprocessMode.name) }
            .getOrDefault(preset.preprocessMode)
        return OcrTuningConfig(
            preset = preset,
            preprocessMode = prep,
            maxImageWidthPx = prefs.getInt("max_w", preset.maxImageWidthPx),
            upscaleSmallBitmaps = prefs.getBoolean("upscale", preset.upscaleSmallBitmaps),
            dedupeGridSize = prefs.getInt("grid", preset.dedupeGridSize),
            colorTolerance = prefs.getInt("tol", preset.colorTolerance),
            minIntervalMs = prefs.getLong("min_ms", preset.minIntervalMs),
            minConfidence = prefs.getFloat("min_conf", preset.minConfidence),
            minLineChars = prefs.getInt("min_ch", preset.minLineChars),
            minAlphaNumRatio = prefs.getFloat("min_ratio", preset.minAlphaNumRatio),
            stripNoiseSymbols = prefs.getBoolean("strip_noise", preset.stripNoiseSymbols),
            mergeLines = prefs.getBoolean("merge_lines", preset.mergeLines),
            maxLines = prefs.getInt("max_lines", preset.maxLines),
        ).sanitized()
    }

    private fun write(c: OcrTuningConfig) {
        prefs.edit()
            .putString("preset", c.preset.name)
            .putString("prep", c.preprocessMode.name)
            .putInt("max_w", c.maxImageWidthPx)
            .putBoolean("upscale", c.upscaleSmallBitmaps)
            .putInt("grid", c.dedupeGridSize)
            .putInt("tol", c.colorTolerance)
            .putLong("min_ms", c.minIntervalMs)
            .putFloat("min_conf", c.minConfidence)
            .putInt("min_ch", c.minLineChars)
            .putFloat("min_ratio", c.minAlphaNumRatio)
            .putBoolean("strip_noise", c.stripNoiseSymbols)
            .putBoolean("merge_lines", c.mergeLines)
            .putInt("max_lines", c.maxLines)
            .apply()
    }
}
