package com.prismcam.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.prismcam.app.model.PrismThemeId

@Immutable
data class PrismColors(
    val bg: Color = ObsidianBg,
    val surface: Color = BentoSurface,
    val border: Color = BentoBorder,
    val controlInactive: Color = BentoControlInactive,
    val accent: Color = LimeAccent,
    val accentText: Color = ObsidianBg,
    val sectionAccent: Color = LimeAccent,
    val textPrimary: Color = TextPrimary,
    val textSecondary: Color = TextSecondary,
    val liveRed: Color = LiveRed
)

val LocalPrismColors = staticCompositionLocalOf { PrismColors() }

fun PrismThemeId.toPrismColors(): PrismColors = PrismColors(
    bg = Color(bgHex),
    surface = Color(surfaceHex),
    border = Color(borderHex),
    controlInactive = Color(surfaceHex).copy(alpha = 0.85f),
    accent = Color(accentHex),
    accentText = Color(accentTextHex),
    sectionAccent = Color(sectionAccentHex),
    textPrimary = TextPrimary,
    textSecondary = TextSecondary,
    liveRed = LiveRed
)

@Composable
fun PrismCamTheme(
    themeId: PrismThemeId = PrismThemeId.PRISM_LIME,
    content: @Composable () -> Unit
) {
    val palette = themeId.toPrismColors()
    val colorScheme = darkColorScheme(
        primary = palette.accent,
        onPrimary = palette.accentText,
        primaryContainer = palette.accent.copy(alpha = 0.2f),
        onPrimaryContainer = palette.accent,
        secondary = palette.surface,
        onSecondary = palette.textPrimary,
        background = palette.bg,
        onBackground = palette.textPrimary,
        surface = palette.surface,
        onSurface = palette.textPrimary,
        surfaceVariant = palette.surface,
        onSurfaceVariant = palette.textSecondary,
        outline = palette.border,
        error = palette.liveRed,
        onError = Color.White
    )

    CompositionLocalProvider(LocalPrismColors provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = PrismTypography,
            content = content
        )
    }
}
