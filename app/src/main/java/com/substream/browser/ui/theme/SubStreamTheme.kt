package com.substream.browser.ui.theme

import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val SubStreamDarkColors = darkColorScheme(
    primary = Color(0xFF38BDF8),            // Crisp Sky Cyan
    onPrimary = Color(0xFF002636),
    primaryContainer = Color(0xFF0C4A6E),
    onPrimaryContainer = Color(0xFFE0F2FE),
    secondary = Color(0xFF818CF8),          // Soft Indigo
    onSecondary = Color(0xFF1E1B4B),
    secondaryContainer = Color(0xFF282E4A),
    onSecondaryContainer = Color(0xFFE0E7FF),
    tertiary = Color(0xFFFACC15),           // Warm Subtitle Gold
    onTertiary = Color(0xFF2B2410),
    background = Color(0xFF0B0F17),         // Deep Midnight Slate
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF0F141F),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF1A2233),
    onSurfaceVariant = Color(0xFF94A3B8),
    surfaceContainerLowest = Color(0xFF070A10),
    surfaceContainerLow = Color(0xFF111827),
    surfaceContainer = Color(0xFF151E2E),
    surfaceContainerHigh = Color(0xFF1E293B),
    surfaceContainerHighest = Color(0xFF273549),
    outline = Color(0xFF334155),
    outlineVariant = Color(0xFF1E293B),
)

private val SubStreamAmoledColors = SubStreamDarkColors.copy(
    background = Color(0xFF000000),
    surface = Color(0xFF000000),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF090B10),
    surfaceContainer = Color(0xFF0E121B),
    surfaceContainerHigh = Color(0xFF141A26),
    surfaceContainerHighest = Color(0xFF1C2433),
    surfaceVariant = Color(0xFF111622),
)

private val SubStreamTypography = androidx.compose.material3.Typography(
    headlineSmall = androidx.compose.ui.text.TextStyle(
        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
        fontSize = androidx.compose.ui.unit.TextUnit(22f, androidx.compose.ui.unit.TextUnitType.Sp),
        lineHeight = androidx.compose.ui.unit.TextUnit(28f, androidx.compose.ui.unit.TextUnitType.Sp),
        letterSpacing = androidx.compose.ui.unit.TextUnit(-0.2f, androidx.compose.ui.unit.TextUnitType.Sp),
    ),
    titleSmall = androidx.compose.ui.text.TextStyle(
        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        fontSize = androidx.compose.ui.unit.TextUnit(14f, androidx.compose.ui.unit.TextUnitType.Sp),
        lineHeight = androidx.compose.ui.unit.TextUnit(20f, androidx.compose.ui.unit.TextUnitType.Sp),
    ),
    labelLarge = androidx.compose.ui.text.TextStyle(
        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
        fontSize = androidx.compose.ui.unit.TextUnit(13f, androidx.compose.ui.unit.TextUnitType.Sp),
        lineHeight = androidx.compose.ui.unit.TextUnit(18f, androidx.compose.ui.unit.TextUnitType.Sp),
    ),
)

@Composable
fun SubStreamTheme(
    amoledBlack: Boolean = false,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val baseScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val dynamic = dynamicDarkColorScheme(context)
            if (amoledBlack) {
                dynamic.copy(
                    background = Color(0xFF000000),
                    surface = Color(0xFF000000),
                    surfaceContainerLowest = Color(0xFF000000),
                )
            } else {
                dynamic
            }
        }
        amoledBlack -> SubStreamAmoledColors
        else -> SubStreamDarkColors
    }
    MaterialTheme(
        colorScheme = baseScheme,
        typography = SubStreamTypography,
        content = content,
    )
}
