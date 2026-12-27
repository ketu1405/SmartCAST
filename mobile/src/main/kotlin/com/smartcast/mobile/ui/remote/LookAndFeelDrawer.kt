package com.smartcast.mobile.ui.remote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartcast.mobile.dlna.DlnaVideoQuality
import com.smartcast.mobile.ui.theme.CinePalette
import com.smartcast.protocol.BufferPolicy
import com.smartcast.protocol.CollageFrameStyle
import com.smartcast.protocol.CollageMode
import com.smartcast.protocol.KenBurnsLevel
import com.smartcast.protocol.MoodPreset
import com.smartcast.protocol.SlideshowConfig
import com.smartcast.protocol.TransitionMode
import com.smartcast.protocol.TransitionType

private val PLAY_TIME_OPTIONS = listOf(3f, 5f, 8f, 12f, 20f)

/**
 * Handy one-swipe "Look & Feel" bottom sheet drawer.
 * Every tap applies live over WebSocket with zero playback restart and auto-saves to DataStore.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LookAndFeelDrawer(
    config: SlideshowConfig,
    accentColor: Color,
    isDlnaTarget: Boolean = false,
    externalProtocolLabel: String = "DLNA Video Quality",
    dlnaVideoQuality: DlnaVideoQuality = DlnaVideoQuality.AUTO,
    autoRotatePortraitVideos: Boolean = false,
    onSetDlnaVideoQuality: (DlnaVideoQuality) -> Unit = {},
    onSetAutoRotatePortraitVideos: (Boolean) -> Unit = {},
    onSelectPreset: (MoodPreset) -> Unit,
    onUpdateConfig: (SlideshowConfig) -> Unit,
    onDismiss: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    fun edit(transform: SlideshowConfig.() -> SlideshowConfig) {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onUpdateConfig(config.asCustomEdit(transform))
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF121620),
        contentColor = CinePalette.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Look & Feel",
                    color = CinePalette.TextPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Live synced · Auto-saved",
                    color = CinePalette.Emerald,
                    fontSize = 12.sp
                )
            }

            // Top Row: 3 instant Mood Presets
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(MoodPreset.CINEMA, MoodPreset.ALBUM, MoodPreset.DYNAMIC).forEach { preset ->
                    val selected = config.preset == preset
                    val label = preset.name.lowercase().replaceFirstChar { it.uppercase() }
                    PillChip(
                        label = label,
                        selected = selected,
                        accent = accentColor,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onSelectPreset(preset)
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            ControlSection(title = "Play Time") {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PLAY_TIME_OPTIONS.forEach { sec ->
                        PillChip(
                            label = "${sec.toInt()}s",
                            selected = config.photoDurationSec == sec,
                            accent = accentColor,
                            onClick = { edit { copy(photoDurationSec = sec) } }
                        )
                    }
                }
            }

            ControlSection(title = "Portrait Collage") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillChip(
                        label = "Auto",
                        selected = config.collageMode == CollageMode.AUTO,
                        accent = accentColor,
                        onClick = { edit { copy(collageMode = CollageMode.AUTO) } }
                    )
                    PillChip(
                        label = "Off",
                        selected = config.collageMode == CollageMode.OFF,
                        accent = accentColor,
                        onClick = { edit { copy(collageMode = CollageMode.OFF) } }
                    )
                }
            }

            ControlSection(title = "Frame Style") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CollageFrameStyle.entries.forEach { style ->
                        val label = style.name.lowercase().replaceFirstChar { it.uppercase() }
                        PillChip(
                            label = label,
                            selected = config.collageFrameStyle == style,
                            accent = accentColor,
                            onClick = { edit { copy(collageFrameStyle = style) } }
                        )
                    }
                }
            }

            ControlSection(title = "Pan & Zoom") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KenBurnsLevel.entries.forEach { level ->
                        val label = level.name.lowercase().replaceFirstChar { it.uppercase() }
                        PillChip(
                            label = label,
                            selected = config.kenBurnsLevel == level,
                            accent = accentColor,
                            onClick = { edit { copy(kenBurnsLevel = level) } }
                        )
                    }
                }
            }

            ControlSection(title = "Transitions") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TransitionMode.entries.forEach { mode ->
                        val label = mode.name.lowercase().replaceFirstChar { it.uppercase() }
                        PillChip(
                            label = label,
                            selected = config.transitionMode == mode,
                            accent = accentColor,
                            onClick = { edit { copy(transitionMode = mode) } }
                        )
                    }
                }

                AnimatedVisibility(visible = config.transitionMode == TransitionMode.CUSTOM) {
                    FlowRow(
                        modifier = Modifier.padding(top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TransitionType.entries.forEach { type ->
                            val enabled = type in config.enabledTransitions
                            val label = type.name.lowercase()
                                .split("_")
                                .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
                            PillChip(
                                label = label,
                                selected = enabled,
                                accent = accentColor,
                                onClick = {
                                    edit {
                                        val next = enabledTransitions.toMutableSet()
                                        if (enabled && next.size > 1) next.remove(type)
                                        else next.add(type)
                                        copy(enabledTransitions = next)
                                    }
                                }
                            )
                        }
                    }
                }
            }

            ControlSection(title = if (isDlnaTarget) externalProtocolLabel else "4K Buffer Mode") {
                if (isDlnaTarget) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DlnaVideoQuality.entries.forEach { q ->
                            PillChip(
                                label = q.label,
                                selected = dlnaVideoQuality == q,
                                accent = accentColor,
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSetDlnaVideoQuality(q)
                                }
                            )
                        }
                    }
                    Text(
                        text = "Live Ken Burns & smooth transitions require the SmartCAST TV app.",
                        color = CinePalette.TextMuted,
                        fontSize = 11.sp
                    )
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillChip(
                            label = "Smart Auto",
                            selected = config.bufferPolicy == BufferPolicy.AUTO,
                            accent = accentColor,
                            onClick = { edit { copy(bufferPolicy = BufferPolicy.AUTO) } }
                        )
                        PillChip(
                            label = "Always Pre-Buffer",
                            selected = config.bufferPolicy == BufferPolicy.PREBUFFER_ALWAYS,
                            accent = accentColor,
                            onClick = { edit { copy(bufferPolicy = BufferPolicy.PREBUFFER_ALWAYS) } }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        "Auto-rotate portrait videos",
                        color = CinePalette.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        "Play vertical videos horizontally (off by default)",
                        color = CinePalette.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                Switch(
                    checked = autoRotatePortraitVideos,
                    onCheckedChange = { checked ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSetAutoRotatePortraitVideos(checked)
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("Ambient Photo Audio", color = CinePalette.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text("Auto-ducks to 0% during video clips", color = CinePalette.TextSecondary, fontSize = 12.sp)
                }
                Switch(
                    checked = config.backgroundMusicEnabled,
                    onCheckedChange = { checked -> edit { copy(backgroundMusicEnabled = checked) } }
                )
            }
        }
    }
}

@Composable
private fun ControlSection(
    title: String,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            color = CinePalette.TextSecondary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium
        )
        content()
    }
}

@Composable
fun PillChip(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) accent.copy(alpha = 0.22f) else Color(0xFF1A1F2B))
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) accent else CinePalette.GlassBorder,
                shape = RoundedCornerShape(12.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (selected) accent else CinePalette.TextPrimary,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1
        )
    }
}
