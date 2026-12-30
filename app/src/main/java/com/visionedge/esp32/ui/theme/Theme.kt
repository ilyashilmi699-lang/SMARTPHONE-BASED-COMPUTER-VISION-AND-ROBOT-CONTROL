package com.visionedge.esp32.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object MinimalColors {
    val Background = Color(0xFF0D0F12)
    val Surface = Color(0xFF15181E)
    val SurfaceElevated = Color(0xFF1C2028)
    val Border = Color(0xFF262B36)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextMuted = Color(0xFF8A94A6)
    val Accent = Color(0xFF3B82F6)
    val Success = Color(0xFF22C55E)
    val Danger = Color(0xFFEF4444)
}

private val DarkColorScheme = darkColorScheme(
    primary = MinimalColors.Accent,
    onPrimary = Color.White,
    background = MinimalColors.Background,
    onBackground = MinimalColors.TextPrimary,
    surface = MinimalColors.Surface,
    onSurface = MinimalColors.TextPrimary,
    surfaceVariant = MinimalColors.SurfaceElevated,
    onSurfaceVariant = MinimalColors.TextMuted,
    outline = MinimalColors.Border,
    error = MinimalColors.Danger
)

@Composable
fun VisionEdgeTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColorScheme,
        content = content
    )
}
