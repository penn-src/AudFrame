package com.audframe.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val AudFrameLightColorScheme = lightColorScheme(
    primary = Color(0xFF0A6BE8), onPrimary = Color.White,
    primaryContainer = Color(0xFFE6F0FF), onPrimaryContainer = Color(0xFF002152),
    secondary = Color(0xFF475569), onSecondary = Color.White,
    secondaryContainer = Color(0xFFEEF1F6), onSecondaryContainer = Color(0xFF1E293B),
    tertiary = Color(0xFF705575), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFAD7FD), onTertiaryContainer = Color(0xFF28132E),
    background = Color(0xFFECEFF4), onBackground = Color(0xFF14161A),
    surface = Color(0xFFFFFFFF), onSurface = Color(0xFF14161A),
    surfaceVariant = Color(0xFFF2F4F7), onSurfaceVariant = Color(0xFF5D6370),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF6F7FA),
    surfaceContainer = Color(0xFFF1F3F6), surfaceContainerHigh = Color(0xFFEBEEF3),
    surfaceContainerHighest = Color(0xFFE5E7EC),
    outline = Color(0xFF8C929E), outlineVariant = Color(0xFFE5E8EE),
    error = Color(0xFFBA1A1A), onError = Color.White,
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
)

private val AudFrameDarkColorScheme = darkColorScheme(
    primary = Color(0xFFAEC7FF), onPrimary = Color(0xFF002D68),
    primaryContainer = Color(0xFF004299), onPrimaryContainer = Color(0xFFD9E6FF),
    secondary = Color(0xFFAFC5F5), onSecondary = Color(0xFF17305B),
    secondaryContainer = Color(0xFF2E4672), onSecondaryContainer = Color(0xFFD8E3FF),
    tertiary = Color(0xFFDDBCE0), onTertiary = Color(0xFF3F2844),
    tertiaryContainer = Color(0xFF573E5B), onTertiaryContainer = Color(0xFFFAD7FD),
    background = Color(0xFF0C0E12), onBackground = Color(0xFFECEEF2),
    surface = Color(0xFF161920), onSurface = Color(0xFFECEEF2),
    surfaceVariant = Color(0xFF242832), onSurfaceVariant = Color(0xFF9EA5B2),
    surfaceContainerLowest = Color(0xFF080A0D), surfaceContainerLow = Color(0xFF13161C),
    surfaceContainer = Color(0xFF181C24), surfaceContainerHigh = Color(0xFF20242E),
    surfaceContainerHighest = Color(0xFF2A2F3B),
    outline = Color(0xFF7B8291), outlineVariant = Color(0xFF2E3340),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
)

/**
 * Surface & Liquid Glass tokens.
 * - [glassSurface]: opaque-enough fallback glass (API 26–30 / no backdrop) and the WCAG reference surface.
 * - [glassCardTint]: translucent pearl-jade (light) or obsidian (dark) glass card tint.
 * - [glassChromeTint]: translucent frosted tint laid over the real-time backdrop blur for floating chrome.
 * - [glassHighlightBorder] → [glassEdgeGlow] → [glassBottomBorder]: neutral top-left specular rim fading cleanly.
 * - [ambientGlows]: subtle neutral radial glows painted by `AudFrameAmbientBackdrop` to give glass depth.
 */
@Immutable
data class AudFrameExtendedColors(
    val glassSurface: Color,
    val glassHighlightBorder: Color,
    val glassBottomBorder: Color,
    val recordingPulseRed: Color,
    val vadSpeechGreen: Color,
    val glassCardTint: Color,
    val glassChromeTint: Color,
    val glassEdgeGlow: Color,
    val ambientGlows: List<Color>,
    val oledBackground: Color = Color.Black,
    val oledDimText: Color = Color(0xFF55555B),
    val oledPulseRed: Color = Color(0xFF4A151B),
)

internal val LightExtendedColors = AudFrameExtendedColors(
    glassSurface = Color(0xECFFFFFF),
    glassHighlightBorder = Color(0xFFFFFFFF),
    glassBottomBorder = Color(0x0F000000),
    recordingPulseRed = Color(0xFFC6283D),
    vadSpeechGreen = Color(0xFF087A52),
    glassCardTint = Color(0xE8FFFFFF),
    glassChromeTint = Color(0xB0FFFFFF),
    glassEdgeGlow = Color(0xB8FFFFFF),
    ambientGlows = listOf(
        Color(0x99FFFFFF),
        Color(0x52E1E5ED),
        Color(0x70FFFFFF),
        Color(0x45DCE1EA),
    ),
)
internal val DarkExtendedColors = AudFrameExtendedColors(
    glassSurface = Color(0xF2161920),
    glassHighlightBorder = Color(0x2EFFFFFF),
    glassBottomBorder = Color(0x40000000),
    recordingPulseRed = Color(0xFFFF6B7C),
    vadSpeechGreen = Color(0xFF62D9AA),
    glassCardTint = Color(0xDB171B23),
    glassChromeTint = Color(0xA8131720),
    glassEdgeGlow = Color(0x16FFFFFF),
    ambientGlows = listOf(
        Color(0x22FFFFFF),
        Color(0x14A0AAB8),
        Color(0x18FFFFFF),
        Color(0x128A94A6),
    ),
)

val LocalAudFrameExtendedColors = staticCompositionLocalOf { LightExtendedColors }

@Immutable
data class AudFrameShapeTokens(
    val card: Dp,
    val panel: Dp,
    val capsule: Dp,
)

val AudFrameShapes = AudFrameShapeTokens(card = 26.dp, panel = 16.dp, capsule = 999.dp)

@Immutable
data class AudFrameSpacingTokens(
    val unit: Dp = 8.dp,
    val screenHorizontal: Dp = 16.dp,
    val cardPadding: Dp = 20.dp,
    val cardGap: Dp = 14.dp,
    val sectionGap: Dp = 24.dp,
)

val AudFrameSpacing = AudFrameSpacingTokens(
    unit = 8.dp,
    screenHorizontal = 16.dp,
    cardPadding = 20.dp,
    cardGap = 14.dp,
    sectionGap = 24.dp,
)

val AudFrameTypography = Typography(
    displaySmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 36.sp, lineHeight = 44.sp, letterSpacing = (-0.5).sp),
    headlineLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 30.sp, lineHeight = 38.sp, letterSpacing = (-0.3).sp),
    headlineSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 23.sp, lineHeight = 30.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 21.sp, lineHeight = 28.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 23.sp),
    titleSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.1.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 25.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.1.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp, lineHeight = 18.sp, letterSpacing = 0.15.sp),
)

val AudFrameMonoTimerStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Medium,
    fontSize = 38.sp,
    lineHeight = 46.sp,
    letterSpacing = (-0.5).sp,
    fontFeatureSettings = "tnum",
)

val AudFrameTabularStyle = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = FontWeight.Medium,
    fontSize = 14.sp,
    lineHeight = 20.sp,
    fontFeatureSettings = "tnum",
)

@Composable
fun AudFrameTheme(darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalAudFrameExtendedColors provides if (darkTheme) DarkExtendedColors else LightExtendedColors,
    ) {
        MaterialTheme(
            colorScheme = if (darkTheme) AudFrameDarkColorScheme else AudFrameLightColorScheme,
            typography = AudFrameTypography,
            content = content,
        )
    }
}
