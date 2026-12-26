package com.smartcast.mobile.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object CinePalette {
    val Obsidian = Color(0xFF0B0D12)
    val GlassSurface = Color(0xCC161A23)
    val GlassElevated = Color(0xE01D2230)
    val GlassBorder = Color(0x14FFFFFF)
    val TextPrimary = Color(0xFFF4F6FA)
    val TextSecondary = Color(0xFF9CA3B5)
    val TextMuted = Color(0xFF646D82)
    val DefaultAccent = Color(0xFF7C9CFF)
    val Emerald = Color(0xFF34D399)
    val Amber = Color(0xFFF5B041)
    val Coral = Color(0xFFF87171)
}

@Composable
fun CineCastTheme(
    accentColor: Color = CinePalette.DefaultAccent,
    content: @Composable () -> Unit
) {
    val scheme = darkColorScheme(
        primary = accentColor,
        onPrimary = Color(0xFF080C18),
        secondary = CinePalette.Emerald,
        background = CinePalette.Obsidian,
        onBackground = CinePalette.TextPrimary,
        surface = Color(0xFF141821),
        onSurface = CinePalette.TextPrimary,
        surfaceVariant = Color(0xFF1C212E),
        onSurfaceVariant = CinePalette.TextSecondary
    )
    MaterialTheme(
        colorScheme = scheme,
        content = content
    )
}
