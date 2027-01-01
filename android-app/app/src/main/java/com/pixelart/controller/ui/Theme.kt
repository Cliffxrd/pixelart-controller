package com.pixelart.controller.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val BgDark = Color(0xFF090B10)
val SurfaceDark = Color(0xFF131722)
val SurfaceVariantDark = Color(0xFF1C2233)
val NeonCyan = Color(0xFF00F5D4)
val NeonPurple = Color(0xFF9B5DE5)
val NeonPink = Color(0xFFFF2E97)
val NeonGreen = Color(0xFF00E676)
val NeonAmber = Color(0xFFFFD600)
val TextPrimary = Color(0xFFF3F6FF)
val TextMuted = Color(0xFF8C96B2)

private val LedDarkScheme = darkColorScheme(
    primary = NeonCyan,
    onPrimary = Color(0xFF041A16),
    secondary = NeonPurple,
    onSecondary = Color.White,
    tertiary = NeonPink,
    background = BgDark,
    onBackground = TextPrimary,
    surface = SurfaceDark,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceVariantDark,
    onSurfaceVariant = TextMuted,
    error = Color(0xFFFF3B6B),
)

@Composable
fun PixelArtTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LedDarkScheme,
        content = content,
    )
}
