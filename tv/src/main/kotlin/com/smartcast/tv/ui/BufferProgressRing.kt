package com.smartcast.tv.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.smartcast.tv.ui.theme.TvPalette

/**
 * Sleek minimal glassmorphic circular progress ring shown during Smart Pre-Buffer Mode
 * while caching a safe head-start for smooth 4K playback.
 */
@Composable
fun BufferProgressRing(
    percent: Int,
    measuredLanMbps: Float,
    modifier: Modifier = Modifier
) {
    val clamped = percent.coerceIn(0, 100)
    val animatedSweep by animateFloatAsState(
        targetValue = (clamped / 100f) * 360f,
        animationSpec = tween(durationMillis = 220),
        label = "bufferSweep"
    )

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xCC0D121E))
            .border(1.dp, TvPalette.GlassBorder, RoundedCornerShape(24.dp))
            .padding(horizontal = 34.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(116.dp)
        ) {
            Canvas(modifier = Modifier.size(106.dp)) {
                val strokeWidth = 9.dp.toPx()
                drawArc(
                    color = Color(0x33FFFFFF),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                )
                drawArc(
                    color = TvPalette.Accent,
                    startAngle = -90f,
                    sweepAngle = animatedSweep,
                    useCenter = false,
                    style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                )
            }
            Text(
                text = "$clamped%",
                color = TvPalette.TextPrimary,
                fontSize = 26.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = "Pre-Buffering for Smooth 4K",
            color = TvPalette.TextPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "LAN Speed · ${"%.1f".format(measuredLanMbps)} Mbps",
            color = TvPalette.TextSecondary,
            fontSize = 15.sp
        )
    }
}
