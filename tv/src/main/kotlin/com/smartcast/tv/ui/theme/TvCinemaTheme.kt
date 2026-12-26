package com.smartcast.tv.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme

object TvPalette {
    val Obsidian = Color(0xFF080A0F)
    val DeepNavy = Color(0xFF101521)
    val GlassSurface = Color(0xCC141A27)
    val GlassBorder = Color(0x1FFFFFFF)
    val TextPrimary = Color(0xFFF4F6FA)
    val TextSecondary = Color(0xFF9CA6BC)
    val TextMuted = Color(0xFF6B758C)
    val Accent = Color(0xFF7C9CFF)
    val Emerald = Color(0xFF34D399)
    val Amber = Color(0xFFF5B041)
    val Coral = Color(0xFFF87171)
}

private val SmartCastTvColorScheme = darkColorScheme(
    primary = TvPalette.Accent,
    onPrimary = Color(0xFF0B1020),
    surface = TvPalette.DeepNavy,
    onSurface = TvPalette.TextPrimary,
    surfaceVariant = Color(0xFF192132),
    onSurfaceVariant = TvPalette.TextSecondary,
    background = TvPalette.Obsidian,
    onBackground = TvPalette.TextPrimary
)

@Composable
fun TvCinemaTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = SmartCastTvColorScheme,
        content = content
    )
}
