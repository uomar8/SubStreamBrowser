package com.substream.browser.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.substream.browser.data.AppSettings
import com.substream.browser.model.SubtitleDisplayMode

@Composable
fun DualSubtitleOverlay(
    originalText: String?,
    translatedText: String?,
    displayMode: SubtitleDisplayMode,
    isTranslatedRtl: Boolean,
    settings: AppSettings,
    isCompactPip: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val showTrans = !translatedText.isNullOrBlank() && displayMode != SubtitleDisplayMode.ORIGINAL_ONLY
    val showOrig = !originalText.isNullOrBlank() && (displayMode != SubtitleDisplayMode.TRANSLATED_ONLY || !showTrans)
    if (!showOrig && !showTrans) return

    val bgAlpha = settings.subtitleBgOpacity.coerceIn(0f, 1.0f)
    val bgColor = Color(settings.subtitleBgColorArgb.toInt()).copy(alpha = bgAlpha)
    val shape = RoundedCornerShape(settings.subtitleCornerRadiusDp.dp)
    val hPad = if (isCompactPip) 6.dp else settings.subtitleBgPaddingDp.dp
    val vPad = if (isCompactPip) 3.dp else (settings.subtitleBgPaddingDp / 2).coerceAtLeast(2).dp
    val shadow = if (settings.subtitleTextShadow) {
        Shadow(color = Color.Black, offset = Offset(1.5f, 1.5f), blurRadius = 4f)
    } else {
        null
    }

    val config = LocalConfiguration.current
    val screenScale = (config.screenWidthDp / 420f).coerceIn(0.90f, 1.50f)
    val origSize = if (isCompactPip) 10f else (settings.originalFontSizeSp * screenScale).coerceIn(10f, 44f)
    val transSize = if (isCompactPip) 12f else (settings.subtitleFontSizeSp * screenScale).coerceIn(12f, 52f)

    val maxOverlayLines = if (isCompactPip) 2 else 3
    val renderOriginal: @Composable () -> Unit = {
        if (showOrig) {
            Text(
                text = originalText.orEmpty(),
                maxLines = maxOverlayLines,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style = TextStyle(
                    color = Color(settings.originalColorArgb.toInt()),
                    fontSize = origSize.sp,
                    textAlign = TextAlign.Center,
                    shadow = shadow,
                ),
                modifier = Modifier
                    .background(bgColor, shape)
                    .padding(horizontal = hPad, vertical = vPad),
            )
        }
    }

    val renderTranslated: @Composable () -> Unit = {
        if (showTrans) {
            val dir = if (isTranslatedRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            CompositionLocalProvider(LocalLayoutDirection provides dir) {
                Text(
                    text = translatedText.orEmpty(),
                    maxLines = maxOverlayLines,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    style = TextStyle(
                        color = Color(settings.translatedColorArgb.toInt()),
                        fontSize = transSize.sp,
                        fontWeight = if (settings.subtitleBoldTranslated) FontWeight.Bold else FontWeight.Normal,
                        textAlign = TextAlign.Center,
                        shadow = shadow,
                    ),
                    modifier = Modifier
                        .background(bgColor, shape)
                        .padding(horizontal = hPad + 2.dp, vertical = vPad + 1.dp),
                )
            }
        }
    }

    val isWideScreen = config.screenWidthDp >= 600
    val hOuterPad = if (isCompactPip) 6.dp else if (isWideScreen) 28.dp else 12.dp
    Column(
        modifier = modifier
            .widthIn(max = if (isWideScreen) 900.dp else 720.dp)
            .padding(
                start = hOuterPad,
                end = hOuterPad,
                bottom = if (isCompactPip) 4.dp else settings.subtitleBottomMarginDp.dp,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (settings.subtitleTranslatedOnTop) {
            renderTranslated()
            renderOriginal()
        } else {
            renderOriginal()
            renderTranslated()
        }
    }
}
