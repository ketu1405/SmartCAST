package com.smartcast.tv.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.smartcast.protocol.BufferState
import com.smartcast.protocol.collage.SlideLayout
import com.smartcast.tv.ui.theme.TvPalette
import com.smartcast.tv.viewmodel.TvUiState

@Composable
fun PlaybackHudOverlay(
    uiState: TvUiState,
    onPrev: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onToggleSpotlight: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val playFocus = remember { FocusRequester() }
    val padH = if (uiState.overscanSafeEnabled) 48.dp else 20.dp
    val padV = if (uiState.overscanSafeEnabled) 27.dp else 16.dp

    LaunchedEffect(uiState.isHudVisible) {
        if (uiState.isHudVisible && !uiState.isSettingsOpen) {
            runCatching { playFocus.requestFocus() }
        }
    }

    AnimatedVisibility(
        visible = uiState.isHudVisible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier.fillMaxSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color(0xCC06080E),
                        0.28f to Color.Transparent,
                        0.72f to Color.Transparent,
                        1f to Color(0xDD06080E)
                    )
                )
                .padding(horizontal = padH, vertical = padV)
        ) {
            val activeSlide = uiState.activeSlide
            val primaryItem = activeSlide?.tiles?.firstOrNull()?.item

            // Top HUD bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = primaryItem?.fileName ?: "SmartCAST",
                        color = TvPalette.TextPrimary,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Slide ${uiState.currentSlideIndex + 1} / ${uiState.slides.size.coerceAtLeast(1)}",
                        color = TvPalette.TextSecondary,
                        fontSize = 16.sp
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Codec / 4K badge
                    if (primaryItem != null) {
                        val maxDim = maxOf(primaryItem.width, primaryItem.height)
                        val resTag = when {
                            maxDim >= 3800 -> "4K"
                            maxDim >= 1800 -> "1080p"
                            else -> "HD"
                        }
                        val codecTag = when {
                            primaryItem.mimeType.contains("hevc", true) -> "HEVC"
                            primaryItem.mimeType.contains("mp4", true) -> "H.264"
                            else -> activeSlide.layout.name.replace("_", " ")
                        }
                        HudPill(text = "$resTag · $codecTag", accent = TvPalette.Accent)
                    }

                    // Buffer status badge
                    val bufferLabel = when (uiState.bufferState) {
                        BufferState.PREBUFFERING -> "Pre-Buffer ${uiState.bufferPercent}%"
                        BufferState.STREAMING -> "Streaming · ${"%.0f".format(uiState.measuredLanMbps)} Mbps"
                        BufferState.READY -> "Ready"
                    }
                    val bufferColor = when (uiState.bufferState) {
                        BufferState.PREBUFFERING -> TvPalette.Amber
                        BufferState.STREAMING -> TvPalette.Emerald
                        BufferState.READY -> TvPalette.TextSecondary
                    }
                    HudPill(text = bufferLabel, accent = bufferColor)
                }
            }

            // Bottom HUD bar
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
            ) {
                val fraction = if (uiState.durationMs > 0L) {
                    (uiState.positionMs.toFloat() / uiState.durationMs).coerceIn(0f, 1f)
                } else 0f

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0x44FFFFFF))
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction)
                            .height(5.dp)
                            .background(TvPalette.Accent)
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val btnColors = ButtonDefaults.colors(
                        containerColor = TvPalette.GlassSurface,
                        contentColor = TvPalette.TextPrimary,
                        focusedContainerColor = TvPalette.Accent,
                        focusedContentColor = Color(0xFF0A0F1F)
                    )

                    Button(onClick = onPrev, colors = btnColors) {
                        Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous", modifier = Modifier.size(22.dp))
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Button(
                        onClick = onPlayPause,
                        colors = btnColors,
                        modifier = Modifier.focusRequester(playFocus)
                    ) {
                        Icon(
                            if (uiState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (uiState.isPlaying) "Pause" else "Play",
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (uiState.isPlaying) "Pause" else "Play", fontSize = 16.sp)
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Button(onClick = onNext, colors = btnColors) {
                        Icon(Icons.Rounded.SkipNext, contentDescription = "Next", modifier = Modifier.size(22.dp))
                    }

                    if (activeSlide?.layout == SlideLayout.COLLAGE_2_UP || activeSlide?.layout == SlideLayout.COLLAGE_3_UP) {
                        Spacer(modifier = Modifier.width(16.dp))
                        Button(onClick = onToggleSpotlight, colors = btnColors) {
                            Icon(Icons.Rounded.CenterFocusStrong, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                if (uiState.activeSpotlightTileId != null) "Next Tile / Exit" else "Spotlight",
                                fontSize = 16.sp
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(16.dp))
                    Button(onClick = onOpenSettings, colors = btnColors) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Settings", modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun HudPill(text: String, accent: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(TvPalette.GlassSurface)
            .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(50))
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        Text(
            text = text,
            color = accent,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
