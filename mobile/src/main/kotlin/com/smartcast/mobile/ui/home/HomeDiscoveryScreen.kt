package com.smartcast.mobile.ui.home

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartcast.mobile.data.SavedTvTarget
import com.smartcast.mobile.data.toSavedTarget
import com.smartcast.mobile.discovery.DiscoveredTv
import com.smartcast.mobile.discovery.TvProtocol
import com.smartcast.mobile.dlna.DlnaVideoQuality
import com.smartcast.mobile.service.MobileCastState
import com.smartcast.mobile.ui.remote.LookAndFeelDrawer
import com.smartcast.mobile.ui.theme.CinePalette
import com.smartcast.protocol.MoodPreset
import com.smartcast.protocol.SlideshowConfig

@Composable
fun HomeDiscoveryScreen(
    state: MobileCastState,
    onStartCast: (SavedTvTarget, List<Uri>) -> Unit,
    onCastFolder: (Uri, SavedTvTarget?) -> Unit,
    onRefreshDiscovery: () -> Unit,
    onSetAutoCast: (Boolean) -> Unit,
    onSelectPreset: (MoodPreset) -> Unit = {},
    onUpdateConfig: (SlideshowConfig) -> Unit = {},
    onSetDlnaVideoQuality: (DlnaVideoQuality) -> Unit = {},
    onSetAutoRotatePortraitVideos: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    var showSettings by remember { mutableStateOf(false) }
    var selectedTarget by remember(state.discoveredTvs, state.lastTv) {
        val preferred = state.discoveredTvs.firstOrNull { it.id == state.lastTv?.id }?.toSavedTarget()
            ?: state.discoveredTvs.firstOrNull()?.toSavedTarget()
            ?: state.lastTv
        mutableStateOf(preferred)
    }

    val mediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 100)
    ) { uris ->
        if (uris.isNotEmpty()) {
            val target = selectedTarget ?: return@rememberLauncherForActivityResult
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            onStartCast(target, uris)
        }
    }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            onCastFolder(treeUri, selectedTarget)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF0E1320), CinePalette.Obsidian, CinePalette.Obsidian)
                )
            )
            .windowInsetsPadding(WindowInsets.systemBars)
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(CinePalette.DefaultAccent.copy(alpha = 0.16f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Cast,
                                contentDescription = null,
                                tint = CinePalette.DefaultAccent
                            )
                        }
                        Column {
                            Text(
                                text = "SmartCAST",
                                color = CinePalette.TextPrimary,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Zero-lag local 4K & collage casting",
                                color = CinePalette.TextSecondary,
                                fontSize = 13.sp
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        IconButton(onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            showSettings = true
                        }) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = "Settings",
                                tint = CinePalette.DefaultAccent
                            )
                        }
                        IconButton(onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onRefreshDiscovery()
                        }) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Refresh TVs",
                                tint = CinePalette.TextSecondary
                            )
                        }
                    }
                }
            }

            // Loading / status banner
            item {
                AnimatedVisibility(visible = state.isScanningMedia || state.statusMessage != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(CinePalette.GlassSurface)
                            .border(1.dp, CinePalette.GlassBorder, RoundedCornerShape(16.dp))
                            .padding(14.dp)
                    ) {
                        Text(
                            text = state.statusMessage ?: "Working…",
                            color = CinePalette.TextPrimary,
                            fontSize = 14.sp
                        )
                        if (state.isScanningMedia) {
                            Spacer(modifier = Modifier.height(8.dp))
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                                color = CinePalette.DefaultAccent
                            )
                        }
                    }
                }
            }

            // Large tactile action cards
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    ActionTileCard(
                        title = "Pick Photos\n& Videos",
                        subtitle = if (selectedTarget != null) "Cast to ${selectedTarget!!.name}" else "Select a TV first",
                        icon = Icons.Rounded.PhotoLibrary,
                        accent = CinePalette.DefaultAccent,
                        enabled = selectedTarget != null,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            mediaPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                            )
                        },
                        modifier = Modifier.weight(1f)
                    )

                    ActionTileCard(
                        title = "Cast a\nFolder",
                        subtitle = "Chronological SAF scan",
                        icon = Icons.Rounded.FolderOpen,
                        accent = CinePalette.Emerald,
                        enabled = selectedTarget != null,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            folderPicker.launch(null)
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Nearby TVs header + auto-cast toggle
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Nearby TVs",
                            color = CinePalette.TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (state.isSearching && state.discoveredTvs.isEmpty()) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = CinePalette.DefaultAccent
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Auto-cast last TV",
                            color = CinePalette.TextSecondary,
                            fontSize = 12.sp
                        )
                        Switch(
                            checked = state.autoCastLastTv,
                            onCheckedChange = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSetAutoCast(it)
                            }
                        )
                    }
                }
            }

            if (state.discoveredTvs.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(CinePalette.GlassSurface)
                            .border(1.dp, CinePalette.GlassBorder, RoundedCornerShape(20.dp))
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Tv,
                            contentDescription = null,
                            tint = CinePalette.TextMuted,
                            modifier = Modifier.size(36.dp)
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Searching for TVs on Wi-Fi…",
                            color = CinePalette.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "SmartCAST Pro · Google Cast (Chromecast, TCL, Vu, Hisense) · DLNA (Samsung, LG, Sony, Jio)",
                            color = CinePalette.TextSecondary,
                            fontSize = 13.sp
                        )
                        state.lastTv?.let { last ->
                            Spacer(modifier = Modifier.height(14.dp))
                            Button(
                                onClick = {
                                    selectedTarget = last
                                    mediaPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                                    )
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = CinePalette.DefaultAccent.copy(alpha = 0.2f),
                                    contentColor = CinePalette.DefaultAccent
                                )
                            ) {
                                Text("Reconnect ${last.name}")
                            }
                        }
                    }
                }
            } else {
                val sortedTvs = state.discoveredTvs.sortedWith(
                    compareByDescending<DiscoveredTv> { it.id == state.lastTv?.id }
                        .thenBy {
                            when (it.protocol) {
                                TvProtocol.CINECAST_PRO -> 0
                                TvProtocol.GOOGLE_CAST -> 1
                                TvProtocol.DLNA -> 2
                            }
                        }
                        .thenBy { it.name.lowercase() }
                )
                items(sortedTvs, key = { it.id }) { tv ->
                    val isSelected = selectedTarget?.id == tv.id
                    val isLast = tv.id == state.lastTv?.id
                    TvDeviceCard(
                        tv = tv,
                        isSelected = isSelected,
                        isLastUsed = isLast,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            selectedTarget = tv.toSavedTarget()
                        }
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(24.dp)) }
        }
    }

    if (showSettings) {
        val selectedProtocol = selectedTarget?.protocol ?: TvProtocol.CINECAST_PRO
        val isExternal = selectedProtocol != TvProtocol.CINECAST_PRO
        LookAndFeelDrawer(
            config = state.config,
            accentColor = CinePalette.DefaultAccent,
            isDlnaTarget = isExternal,
            externalProtocolLabel = if (selectedProtocol == TvProtocol.GOOGLE_CAST) {
                "Cast Video Quality"
            } else {
                "DLNA Video Quality"
            },
            dlnaVideoQuality = state.dlnaVideoQuality,
            autoRotatePortraitVideos = state.autoRotatePortraitVideos,
            onSetDlnaVideoQuality = onSetDlnaVideoQuality,
            onSetAutoRotatePortraitVideos = onSetAutoRotatePortraitVideos,
            onSelectPreset = onSelectPreset,
            onUpdateConfig = onUpdateConfig,
            onDismiss = { showSettings = false }
        )
    }
}

@Composable
private fun ActionTileCard(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accent: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .height(166.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(
                Brush.linearGradient(
                    listOf(accent.copy(alpha = if (enabled) 0.22f else 0.08f), CinePalette.GlassSurface)
                )
            )
            .border(1.dp, accent.copy(alpha = if (enabled) 0.35f else 0.12f), RoundedCornerShape(22.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(18.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.20f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) accent else CinePalette.TextMuted
            )
        }
        Column {
            Text(
                text = title,
                color = if (enabled) CinePalette.TextPrimary else CinePalette.TextMuted,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 21.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = subtitle,
                color = CinePalette.TextSecondary,
                fontSize = 12.sp,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun TvDeviceCard(
    tv: DiscoveredTv,
    isSelected: Boolean,
    isLastUsed: Boolean,
    onClick: () -> Unit
) {
    val badgeColor = when (tv.protocol) {
        TvProtocol.CINECAST_PRO -> CinePalette.Emerald
        TvProtocol.GOOGLE_CAST -> Color(0xFF4FC3F7)
        TvProtocol.DLNA -> Color(0xFFF5B041)
    }
    val badgeLabel = when (tv.protocol) {
        TvProtocol.CINECAST_PRO -> "SmartCAST Pro"
        TvProtocol.GOOGLE_CAST -> "Google Cast"
        TvProtocol.DLNA -> "DLNA TV"
    }
    val borderColor = if (isSelected) CinePalette.DefaultAccent else CinePalette.GlassBorder
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(if (isSelected) Color(0xFF1A2236) else CinePalette.GlassSurface)
            .border(if (isSelected) 1.5.dp else 1.dp, borderColor, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(badgeColor.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Tv, contentDescription = null, tint = badgeColor)
            }
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = tv.name,
                        color = CinePalette.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(badgeColor.copy(alpha = 0.18f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = badgeLabel,
                            color = badgeColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (isLastUsed) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(CinePalette.DefaultAccent.copy(alpha = 0.18f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text("Last Used", color = CinePalette.DefaultAccent, fontSize = 10.sp)
                        }
                    }
                }
                val subtitle = when (tv.protocol) {
                    TvProtocol.CINECAST_PRO -> {
                        val res = if (tv.maxWidth >= 3800) "4K" else "1080p"
                        val hdr = if (tv.supportsHdr10) " · HDR10" else ""
                        "$res$hdr · Live Collages · ${tv.host}"
                    }
                    TvProtocol.GOOGLE_CAST -> {
                        val res = if (tv.maxWidth >= 3800) "4K" else "1080p"
                        "Zero-install · $res · Chromecast/TCL/Vu/Hisense"
                    }
                    TvProtocol.DLNA -> {
                        val maker = tv.manufacturer.takeIf { it.isNotBlank() }?.let { "$it · " }.orEmpty()
                        "${maker}Zero-install · Samsung/LG/Sony/Jio"
                    }
                }
                Text(
                    text = subtitle,
                    color = CinePalette.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1
                )
            }
        }
    }
}
