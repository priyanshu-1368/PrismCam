package com.prismcam.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val PrismDarkColorScheme = darkColorScheme(
    primary = LimeAccent,
    onPrimary = ObsidianBg,
    primaryContainer = LimeAccentSoft,
    onPrimaryContainer = LimeAccent,
    secondary = BentoSurfaceElevated,
    onSecondary = TextPrimary,
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = BentoSurface,
    onSurface = TextPrimary,
    surfaceVariant = BentoSurfaceElevated,
    onSurfaceVariant = TextSecondary,
    outline = BentoBorder,
    error = LiveRed,
    onError = TextPrimary
)

@Composable
fun PrismCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = PrismDarkColorScheme,
        typography = PrismTypography,
        content = content
    )
}
