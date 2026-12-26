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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.smartcast.tv.ui.theme.TvPalette
import com.smartcast.tv.viewmodel.TvUiState

@Composable
fun AmbientIdleScreen(
    uiState: TvUiState,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val settingsFocusRequester = remember { FocusRequester() }
    val infiniteTransition = rememberInfiniteTransition(label = "idleDrift")

    val drift by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 16_000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "gradientDrift"
    )

    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2_200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "readyPulse"
    )

    LaunchedEffect(uiState.isSettingsOpen) {
        if (!uiState.isSettingsOpen) {
            runCatching { settingsFocusRequester.requestFocus() }
        }
    }

    val padH = if (uiState.overscanSafeEnabled) 48.dp else 20.dp
    val padV = if (uiState.overscanSafeEnabled) 27.dp else 16.dp

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        TvPalette.Obsidian,
                        Color(0xFF0E1525),
                        Color(0xFF141B2D)
                    ),
                    start = Offset(0f, drift * 400f),
                    end = Offset(1800f, 1080f - drift * 300f)
                )
            )
            .padding(horizontal = padH, vertical = padV)
    ) {
        // Subtle ambient glow halo
        Box(
            modifier = Modifier
                .size(520.dp)
                .align(Alignment.Center)
                .graphicsLayer {
                    scaleX = 0.96f + drift * 0.10f
                    scaleY = 0.96f + drift * 0.10f
                    alpha = 0.35f
                }
                .background(
                    Brush.radialGradient(
                        colors = listOf(TvPalette.Accent.copy(alpha = 0.25f), Color.Transparent)
                    ),
                    shape = CircleShape
                )
        )

        // Top Bar: Brand mark + TV Settings pill
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Cast,
                    contentDescription = null,
                    tint = TvPalette.Accent,
                    modifier = Modifier.size(28.dp)
                )
                Text(
                    text = "SmartCAST",
                    color = TvPalette.TextPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp
                )
            }

            Button(
                onClick = onOpenSettings,
                colors = ButtonDefaults.colors(
                    containerColor = TvPalette.GlassSurface,
                    contentColor = TvPalette.TextPrimary,
                    focusedContainerColor = TvPalette.Accent,
                    focusedContentColor = Color(0xFF0A0F1F)
                ),
                modifier = Modifier.focusRequester(settingsFocusRequester)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Menu · TV Settings",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // Centerpiece: Ready badge + TV Name + Network pill
        Column(
            modifier = Modifier.align(Alignment.Center),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Glowing Ready to Cast pill
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(TvPalette.Emerald.copy(alpha = 0.14f))
                    .border(1.dp, TvPalette.Emerald.copy(alpha = 0.45f), RoundedCornerShape(50))
                    .padding(horizontal = 20.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .graphicsLayer { alpha = pulseAlpha }
                        .background(TvPalette.Emerald, CircleShape)
                )
                Text(
                    text = if (uiState.isClientConnected) {
                        "Connected · ${uiState.senderName.ifBlank { "Phone" }}"
                    } else {
                        "Ready to Cast"
                    },
                    color = TvPalette.Emerald,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Spacer(modifier = Modifier.height(22.dp))

            Text(
                text = uiState.tvName,
                color = TvPalette.TextPrimary,
                fontSize = 46.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.5).sp
            )

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = "Open SmartCAST on your phone or share photos & videos directly to this TV",
                color = TvPalette.TextSecondary,
                fontSize = 18.sp
            )

            Spacer(modifier = Modifier.height(28.dp))

            // LAN / Wi-Fi band badge
            val net = uiState.networkInfo
            val speedText = if (net.linkSpeedMbps > 0) "${net.linkSpeedMbps} Mbps" else "LAN Active"
            val capsBadge = uiState.capabilities?.let { c ->
                val res = if (c.maxVideoWidth >= 3800) "4K" else "1080p"
                val hdr = if (c.hdrSupported) " · HDR10" else ""
                "$res$hdr"
            } ?: "1080p"

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(TvPalette.GlassSurface)
                        .border(1.dp, TvPalette.GlassBorder, RoundedCornerShape(14.dp))
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Wifi,
                        contentDescription = null,
                        tint = if (net.isSlow24Ghz) TvPalette.Amber else TvPalette.Accent,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "${net.wifiBand} · $speedText",
                        color = TvPalette.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(TvPalette.GlassSurface)
                        .border(1.dp, TvPalette.GlassBorder, RoundedCornerShape(14.dp))
                        .padding(horizontal = 18.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = "$capsBadge Ready",
                        color = TvPalette.TextSecondary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            if (net.isSlow24Ghz) {
                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(TvPalette.Amber.copy(alpha = 0.14f))
                        .border(1.dp, TvPalette.Amber.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = TvPalette.Amber,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Tip: Switch TV to 5 GHz Wi-Fi for instant 4K 60fps streaming (Auto Pre-Buffer will still protect playback)",
                        color = TvPalette.Amber,
                        fontSize = 15.sp
                    )
                }
            }
        }

        // Bottom subtle discovery hint
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = uiState.networkInfo.ipAddress?.let { "mDNS _cinecast._tcp · $it:${uiState.nsdPort}" }
                    ?: "Advertising _cinecast._tcp…",
                color = TvPalette.TextMuted,
                fontSize = 15.sp
            )
            Text(
                text = "Cache: ${uiState.cacheUsedMb} MB / ${uiState.cacheCapMb} MB",
                color = TvPalette.TextMuted,
                fontSize = 15.sp
            )
        }
    }
}
