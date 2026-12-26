package com.smartcast.tv.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Text
import com.smartcast.tv.ui.theme.TvPalette
import com.smartcast.tv.viewmodel.TvUiState

/**
 * Local 4K hardware capability & 60fps `graphicsLayer` smoothness diagnostic screen
 * accessible from the TV Settings drawer.
 */
@Composable
fun Local4kTestScreen(
    uiState: TvUiState,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { closeFocus.requestFocus() }
    }

    var fps by remember { mutableIntStateOf(60) }
    LaunchedEffect(Unit) {
        var frames = 0
        var windowStart = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            frames++
            val elapsed = now - windowStart
            if (elapsed >= 1_000_000_000L) {
                fps = ((frames * 1_000_000_000L) / elapsed).toInt()
                frames = 0
                windowStart = now
            }
        }
    }

    val sweepTransition = rememberInfiniteTransition(label = "smoothSweep")
    val sweep by sweepTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2_000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "barSweep"
    )

    val padH = if (uiState.overscanSafeEnabled) 48.dp else 20.dp
    val padV = if (uiState.overscanSafeEnabled) 27.dp else 16.dp
    val caps = uiState.capabilities

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(listOf(TvPalette.Obsidian, TvPalette.DeepNavy))
            )
            .padding(horizontal = padH, vertical = padV)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Local 4K & Smoothness Test",
                        color = TvPalette.TextPrimary,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Verify GPU frame pacing and MediaCodecList hardware decoding",
                        color = TvPalette.TextSecondary,
                        fontSize = 16.sp
                    )
                }
                Button(
                    onClick = onClose,
                    colors = ButtonDefaults.colors(
                        containerColor = TvPalette.GlassSurface,
                        contentColor = TvPalette.TextPrimary,
                        focusedContainerColor = TvPalette.Accent,
                        focusedContentColor = Color(0xFF0A0F1F)
                    ),
                    modifier = Modifier.focusRequester(closeFocus)
                ) {
                    Text("Close", fontSize = 16.sp)
                }
            }

            Spacer(modifier = Modifier.height(28.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                MetricCard("Render FPS", "$fps fps", if (fps >= 55) TvPalette.Emerald else TvPalette.Amber, Modifier.weight(1f))
                MetricCard(
                    "Max Video",
                    caps?.let { "${it.maxVideoWidth}×${it.maxVideoHeight} @ ${it.maxVideoFrameRate}Hz" } ?: "Probing…",
                    TvPalette.Accent,
                    Modifier.weight(1f)
                )
                MetricCard(
                    "HDR10",
                    if (caps?.hdrSupported == true) "Hardware Supported" else "SDR Only",
                    if (caps?.hdrSupported == true) TvPalette.Emerald else TvPalette.TextSecondary,
                    Modifier.weight(1f)
                )
                MetricCard(
                    "Free Storage",
                    "${caps?.freeStorageMb ?: 0} MB (Cap ${uiState.cacheCapMb} MB)",
                    if (uiState.lowStorageWarning) TvPalette.Amber else TvPalette.TextPrimary,
                    Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            MetricCard(
                label = "Hardware Codecs",
                value = caps?.supportedCodecs?.joinToString(" · ")?.uppercase() ?: "NONE",
                valueColor = TvPalette.TextPrimary,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(36.dp))

            Text(
                text = "60fps GPU Motion Pacing Bar (should glide cleanly without judder)",
                color = TvPalette.TextSecondary,
                fontSize = 16.sp
            )
            Spacer(modifier = Modifier.height(12.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(64.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF131A29))
                    .border(1.dp, TvPalette.GlassBorder, RoundedCornerShape(16.dp))
            ) {
                Box(
                    modifier = Modifier
                        .width(120.dp)
                        .height(64.dp)
                        .graphicsLayer {
                            translationX = sweep * (size.width * 7.5f)
                        }
                        .background(
                            Brush.horizontalGradient(
                                listOf(Color.Transparent, TvPalette.Accent, TvPalette.Emerald, Color.Transparent)
                            )
                        )
                )
            }
        }
    }
}

@Composable
private fun MetricCard(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(TvPalette.GlassSurface)
            .border(1.dp, TvPalette.GlassBorder, RoundedCornerShape(16.dp))
            .padding(20.dp)
    ) {
        Text(text = label, color = TvPalette.TextMuted, fontSize = 15.sp)
        Spacer(modifier = Modifier.height(8.dp))
        Text(text = value, color = valueColor, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
    }
}
