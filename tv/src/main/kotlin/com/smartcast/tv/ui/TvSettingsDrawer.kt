package com.smartcast.tv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.Text
import com.smartcast.tv.ui.theme.TvPalette
import com.smartcast.tv.viewmodel.TvUiState

private val PRESET_TV_NAMES = listOf(
    "Living Room TV",
    "Bedroom TV",
    "Cinema Room",
    "Fire TV Stick",
    "Family TV"
)

private val CACHE_CAP_STEPS_MB = listOf(0, 256, 512, 768, 1024, 1200)

/**
 * 10-foot D-pad friendly TV Preferences drawer built strictly with standard
 * `androidx.compose.foundation.lazy.LazyColumn` and `androidx.tv.material3.ListItem`
 * using named `headlineContent` (never deprecated `TvLazy*`).
 */
@Composable
fun TvSettingsDrawer(
    uiState: TvUiState,
    onRenameTv: (String) -> Unit,
    onSetCacheCapMb: (Int) -> Unit,
    onClearCache: () -> Unit,
    onToggleOverscan: () -> Unit,
    onToggleAmbientAudio: () -> Unit,
    onOpen4kTest: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { firstFocus.requestFocus() }
    }

    val padH = if (uiState.overscanSafeEnabled) 48.dp else 20.dp
    val padV = if (uiState.overscanSafeEnabled) 27.dp else 16.dp

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0x9904060A))
            .padding(horizontal = padH, vertical = padV)
    ) {
        Column(
            modifier = Modifier
                .width(460.dp)
                .fillMaxHeight()
                .align(Alignment.CenterEnd)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xF0101624))
                .border(1.dp, TvPalette.GlassBorder, RoundedCornerShape(22.dp))
                .padding(24.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "TV Settings",
                        color = TvPalette.TextPrimary,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Use D-pad arrows & Center to adjust",
                        color = TvPalette.TextMuted,
                        fontSize = 15.sp
                    )
                }
                Button(
                    onClick = onDismiss,
                    colors = ButtonDefaults.colors(
                        containerColor = Color(0xFF1D2538),
                        contentColor = TvPalette.TextPrimary,
                        focusedContainerColor = TvPalette.Accent,
                        focusedContentColor = Color(0xFF0A0F1F)
                    )
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close")
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            val itemColors = ListItemDefaults.colors(
                containerColor = Color(0xFF161D2E),
                contentColor = TvPalette.TextPrimary,
                focusedContainerColor = TvPalette.Accent,
                focusedContentColor = Color(0xFF0B1020)
            )

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                // 1. Rename TV (cycles curated friendly names cleanly with 1 D-pad click)
                item {
                    ListItem(
                        selected = false,
                        onClick = {
                            val idx = PRESET_TV_NAMES.indexOf(uiState.tvName)
                            val next = PRESET_TV_NAMES[(idx + 1) % PRESET_TV_NAMES.size]
                            onRenameTv(next)
                        },
                        colors = itemColors,
                        shape = ListItemDefaults.shape(RoundedCornerShape(14.dp)),
                        leadingContent = {
                            Icon(Icons.Rounded.Edit, contentDescription = null)
                        },
                        headlineContent = {
                            Text("Rename TV", fontSize = 18.sp, fontWeight = FontWeight.Medium)
                        },
                        supportingContent = {
                            Text("${uiState.tvName} · Click to cycle", fontSize = 15.sp)
                        },
                        modifier = Modifier.focusRequester(firstFocus)
                    )
                }

                // 2. Cache Cap Slider (D-pad step cycling)
                item {
                    val label = if (uiState.cacheCapOverrideMb == 0) {
                        "Auto (${uiState.cacheCapMb} MB)"
                    } else {
                        "${uiState.cacheCapOverrideMb} MB cap"
                    }
                    ListItem(
                        selected = false,
                        onClick = {
                            val currentIdx = CACHE_CAP_STEPS_MB.indexOf(uiState.cacheCapOverrideMb)
                            val nextCap = CACHE_CAP_STEPS_MB[(currentIdx + 1) % CACHE_CAP_STEPS_MB.size]
                            onSetCacheCapMb(nextCap)
                        },
                        colors = itemColors,
                        shape = ListItemDefaults.shape(RoundedCornerShape(14.dp)),
                        leadingContent = {
                            Icon(Icons.Rounded.Storage, contentDescription = null)
                        },
                        headlineContent = {
                            Text("Video Cache Cap", fontSize = 18.sp, fontWeight = FontWeight.Medium)
                        },
                        supportingContent = {
                            val frac = if (uiState.cacheCapMb > 0L) {
                                (uiState.cacheUsedMb.toFloat() / uiState.cacheCapMb).coerceIn(0f, 1f)
                            } else 0f
                            Column {
                                Text("Used ${uiState.cacheUsedMb} MB · $label", fontSize = 15.sp)
                                Spacer(modifier = Modifier.height(6.dp))
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(Color(0x33FFFFFF))
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(frac)
                                            .height(6.dp)
                                            .background(TvPalette.Emerald)
                                    )
                                }
                            }
                        }
                    )
                }

                // 3. Clear Cache Now
                item {
                    ListItem(
                        selected = false,
                        onClick = onClearCache,
                        colors = itemColors,
                        shape = ListItemDefaults.shape(RoundedCornerShape(14.dp)),
                        leadingContent = {
                            Icon(Icons.Rounded.DeleteSweep, contentDescription = null)
                        },
                        headlineContent = {
                            Text("Clear Temp Cache", fontSize = 18.sp, fontWeight = FontWeight.Medium)
                        },
                        supportingContent = {
                            Text("Purge cached video segments immediately", fontSize = 15.sp)
                        }
                    )
                }

                // 4. Overscan Safe Margin
                item {
                    ListItem(
                        selected = uiState.overscanSafeEnabled,
                        onClick = onToggleOverscan,
                        colors = itemColors,
                        shape = ListItemDefaults.shape(RoundedCornerShape(14.dp)),
                        leadingContent = {
                            Icon(Icons.Rounded.AspectRatio, contentDescription = null)
                        },
                        headlineContent = {
                            Text("Overscan Safe Margin", fontSize = 18.sp, fontWeight = FontWeight.Medium)
                        },
                        supportingContent = {
                            Text(
                                if (uiState.overscanSafeEnabled) "5% Safe (Recommended)" else "0% Edge-to-Edge",
                                fontSize = 15.sp
                            )
                        }
                    )
                }

                // 5. Ambient Photo Audio
                item {
                    ListItem(
                        selected = uiState.ambientAudioEnabled,
                        onClick = onToggleAmbientAudio,
                        colors = itemColors,
                        shape = ListItemDefaults.shape(RoundedCornerShape(14.dp)),
                        leadingContent = {
                            Icon(Icons.Rounded.MusicNote, contentDescription = null)
                        },
                        headlineContent = {
                            Text("Ambient Photo Audio", fontSize = 18.sp, fontWeight = FontWeight.Medium)
                        },
                        supportingContent = {
                            Text(
                                if (uiState.ambientAudioEnabled) "On · Auto-ducks to 0% for videos" else "Off",
                                fontSize = 15.sp
                            )
                        }
                    )
                }

                // 6. Test Local 4K Playback & Smoothness
                item {
                    ListItem(
                        selected = false,
                        onClick = onOpen4kTest,
                        colors = itemColors,
                        shape = ListItemDefaults.shape(RoundedCornerShape(14.dp)),
                        leadingContent = {
                            Icon(Icons.Rounded.Speed, contentDescription = null)
                        },
                        headlineContent = {
                            Text("Test Local 4K Playback", fontSize = 18.sp, fontWeight = FontWeight.Medium)
                        },
                        supportingContent = {
                            Text("Inspect hardware HEVC/HDR10 & 60fps smoothness", fontSize = 15.sp)
                        }
                    )
                }
            }
        }
    }
}
