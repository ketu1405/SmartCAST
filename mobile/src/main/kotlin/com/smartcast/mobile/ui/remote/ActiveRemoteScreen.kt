package com.smartcast.mobile.ui.remote

import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Rotate90DegreesCw
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.palette.graphics.Palette
import coil3.asDrawable
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import com.smartcast.mobile.service.MobileCastState
import com.smartcast.mobile.ui.theme.CinePalette
import com.smartcast.protocol.BufferState
import com.smartcast.protocol.MoodPreset
import com.smartcast.protocol.SlideshowConfig
import com.smartcast.protocol.collage.SlideLayout

@Composable
fun ActiveRemoteScreen(
    state: MobileCastState,
    onTogglePlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeekMs: (Long) -> Unit,
    onJumpToSlide: (Int) -> Unit,
    onToggleSpotlight: (String) -> Unit,
    onZoomPan: (Float, Float, Float) -> Unit,
    onRotate90: () -> Unit,
    onSelectPreset: (MoodPreset) -> Unit,
    onUpdateConfig: (SlideshowConfig) -> Unit,
    onAppendUris: (List<Uri>) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onStopCast: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val context = LocalContext.current
    var showDrawer by remember { mutableStateOf(false) }
    var targetAccent by remember { mutableStateOf(CinePalette.DefaultAccent) }
    val dynamicAccent by animateColorAsState(
        targetValue = targetAccent,
        animationSpec = tween(durationMillis = 500),
        label = "dynamicAccent"
    )

    val addMorePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 50)
    ) { uris ->
        if (uris.isNotEmpty()) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onAppendUris(uris)
        }
    }

    val activeSlide = state.activeSlide
    val tvState = state.tvState
    val isCollage = activeSlide?.layout == SlideLayout.COLLAGE_2_UP || activeSlide?.layout == SlideLayout.COLLAGE_3_UP

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        dynamicAccent.copy(alpha = 0.22f),
                        CinePalette.Obsidian,
                        CinePalette.Obsidian
                    )
                )
            )
            .windowInsetsPadding(WindowInsets.systemBars)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Top Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = state.connectedTvName ?: "Casting",
                    color = CinePalette.TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold
                )
                val slideInfo = "Slide ${tvState.currentSlideIndex + 1} / ${state.compiledSlides.size.coerceAtLeast(1)}"
                val speedInfo = if (tvState.measuredLanMbps > 0f) " · ${"%.0f".format(tvState.measuredLanMbps)} Mbps" else ""
                Text(
                    text = "$slideInfo$speedInfo",
                    color = CinePalette.TextSecondary,
                    fontSize = 12.sp
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        showDrawer = true
                    },
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(CinePalette.GlassSurface)
                ) {
                    Icon(Icons.Rounded.Tune, contentDescription = "Look & Feel", tint = dynamicAccent)
                }

                IconButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onStopCast()
                    },
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(CinePalette.Coral.copy(alpha = 0.16f))
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Stop Cast", tint = CinePalette.Coral)
                }
            }
        }

        // Live Stage Preview Card (single pinch-zoom/rotate OR 2-up/3-up Tap-to-Spotlight collage)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(vertical = 14.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(CinePalette.GlassSurface)
                .border(1.dp, dynamicAccent.copy(alpha = 0.25f), RoundedCornerShape(24.dp))
        ) {
            if (activeSlide != null && isCollage) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    activeSlide.tiles.forEach { tile ->
                        val uri = state.uriForItemId(tile.item.id)
                        val isSpotlighted = tvState.activeSpotlightTileId == tile.item.id
                        val hasSpotlight = tvState.activeSpotlightTileId != null
                        val borderColor = if (isSpotlighted) dynamicAccent else CinePalette.GlassBorder
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .graphicsLayer { alpha = if (hasSpotlight && !isSpotlighted) 0.42f else 1f }
                                .clip(RoundedCornerShape(14.dp))
                                .border(if (isSpotlighted) 2.5.dp else 1.dp, borderColor, RoundedCornerShape(14.dp))
                                .clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onToggleSpotlight(tile.item.id)
                                }
                        ) {
                            AsyncImage(
                                model = uri,
                                contentDescription = tile.item.fileName,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }

                // Subtle spotlight helper badge
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xCC0B0D12))
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = if (tvState.activeSpotlightTileId != null) {
                            "Spotlight active · Tap tile to restore collage"
                        } else {
                            "Tap any tile to Spotlight full-screen on TV"
                        },
                        color = CinePalette.TextPrimary,
                        fontSize = 12.sp
                    )
                }
            } else if (activeSlide != null) {
                val primaryItem = activeSlide.tiles.firstOrNull()?.item
                val uri = primaryItem?.let { state.uriForItemId(it.id) }
                var zoom by remember(primaryItem?.id) { mutableFloatStateOf(1f) }
                var panX by remember(primaryItem?.id) { mutableFloatStateOf(0f) }
                var panY by remember(primaryItem?.id) { mutableFloatStateOf(0f) }

                val req = remember(uri) {
                    ImageRequest.Builder(context)
                        .data(uri)
                        .allowHardware(false)
                        .build()
                }

                AsyncImage(
                    model = req,
                    contentDescription = primaryItem?.fileName,
                    contentScale = ContentScale.Fit,
                    onSuccess = { resultState ->
                        val drawable = resultState.result.image.asDrawable(context.resources)
                        if (drawable is BitmapDrawable && drawable.bitmap != null) {
                            Palette.from(drawable.bitmap).generate { palette ->
                                val swatch = palette?.vibrantSwatch ?: palette?.lightVibrantSwatch ?: palette?.mutedSwatch
                                if (swatch != null) {
                                    targetAccent = Color(swatch.rgb)
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(primaryItem?.id) {
                            detectTransformGestures { _, pan, zoomChange, _ ->
                                zoom = (zoom * zoomChange).coerceIn(1f, 4f)
                                if (zoom > 1f) {
                                    panX = (panX + pan.x / 400f).coerceIn(-1f, 1f)
                                    panY = (panY + pan.y / 400f).coerceIn(-1f, 1f)
                                } else {
                                    panX = 0f
                                    panY = 0f
                                }
                                onZoomPan(zoom, panX, panY)
                            }
                        }
                        .graphicsLayer {
                            scaleX = zoom
                            scaleY = zoom
                        }
                )

                // Rotate 90° button
                IconButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onRotate90()
                    },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .clip(CircleShape)
                        .background(Color(0xBB0B0D12))
                ) {
                    Icon(Icons.Rounded.Rotate90DegreesCw, contentDescription = "Rotate 90°", tint = CinePalette.TextPrimary)
                }

                // Bitrate / stream-mode badge ("4K Direct" vs "1080p Optimized")
                primaryItem?.bitrateBps?.let { bps ->
                    val isOptimized = primaryItem.id in state.optimizedVideoIds
                    val is4k = maxOf(primaryItem.width, primaryItem.height) >= 3800
                    val modeTag = when {
                        isOptimized -> "1080p Optimized"
                        is4k -> "4K Direct"
                        maxOf(primaryItem.width, primaryItem.height) >= 1800 -> "1080p"
                        else -> "HD"
                    }
                    val badgeColor = when {
                        is4k && !isOptimized -> CinePalette.Emerald
                        isOptimized -> dynamicAccent
                        else -> CinePalette.TextPrimary
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(12.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xCC0B0D12))
                            .border(1.dp, badgeColor.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "$modeTag · ${"%.1f".format(bps / 1_000_000f)} Mbps",
                            color = badgeColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            // Optimizing / transcoding status overlay
            if (state.isScanningMedia || !state.statusMessage.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xC20B0D12)),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .padding(horizontal = 24.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(CinePalette.GlassElevated)
                            .border(1.dp, dynamicAccent.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                            .padding(horizontal = 22.dp, vertical = 18.dp)
                    ) {
                        CircularProgressIndicator(
                            color = dynamicAccent,
                            strokeWidth = 4.dp,
                            modifier = Modifier.size(36.dp)
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = state.statusMessage ?: "Optimizing media…",
                            color = CinePalette.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            // Pre-buffer live progress ring overlay
            if (tvState.bufferState == BufferState.PREBUFFERING) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x990B0D12)),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(
                                progress = { (tvState.bufferPercent / 100f).coerceIn(0f, 1f) },
                                color = dynamicAccent,
                                strokeWidth = 5.dp,
                                modifier = Modifier.size(64.dp)
                            )
                            Text(
                                text = "${tvState.bufferPercent}%",
                                color = CinePalette.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("Pre-buffering 4K on TV…", color = CinePalette.TextSecondary, fontSize = 13.sp)
                    }
                }
            }
        }

        // Scrub bar + Transport controls
        Column(modifier = Modifier.fillMaxWidth()) {
            val dur = tvState.durationMs.coerceAtLeast(1L)
            Slider(
                value = (tvState.positionMs.toFloat() / dur).coerceIn(0f, 1f),
                onValueChange = { frac -> onSeekMs((frac * dur).toLong()) },
                colors = SliderDefaults.colors(
                    thumbColor = dynamicAccent,
                    activeTrackColor = dynamicAccent,
                    inactiveTrackColor = Color(0x33FFFFFF)
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onPrev()
                }) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous", tint = CinePalette.TextPrimary, modifier = Modifier.size(30.dp))
                }
                Spacer(modifier = Modifier.width(18.dp))
                Box(
                    modifier = Modifier
                        .size(60.dp)
                        .clip(CircleShape)
                        .background(dynamicAccent)
                        .clickable {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onTogglePlayPause()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (tvState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (tvState.isPlaying) "Pause" else "Play",
                        tint = Color(0xFF0A0F1F),
                        modifier = Modifier.size(32.dp)
                    )
                }
                Spacer(modifier = Modifier.width(18.dp))
                IconButton(onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onNext()
                }) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Next", tint = CinePalette.TextPrimary, modifier = Modifier.size(30.dp))
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Horizontal Queue Strip with reorder swap + "+ Add More"
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Queue (${state.queueEntries.size})",
                color = CinePalette.TextSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "Tap Look & Feel for presets",
                color = dynamicAccent,
                fontSize = 12.sp,
                modifier = Modifier.clickable { showDrawer = true }
            )
        }
        Spacer(modifier = Modifier.height(8.dp))

        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            itemsIndexed(state.queueEntries, key = { _, e -> e.dto.id }) { idx, entry ->
                val isInActiveSlide = activeSlide?.tiles?.any { it.item.id == entry.dto.id } == true
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .border(
                            width = if (isInActiveSlide) 2.dp else 1.dp,
                            color = if (isInActiveSlide) dynamicAccent else CinePalette.GlassBorder,
                            shape = RoundedCornerShape(12.dp)
                        )
                        .clickable {
                            val slideIdx = state.compiledSlides.indexOfFirst { s ->
                                s.tiles.any { it.item.id == entry.dto.id }
                            }
                            if (slideIdx >= 0) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onJumpToSlide(slideIdx)
                            }
                        }
                ) {
                    AsyncImage(
                        model = entry.uri,
                        contentDescription = entry.dto.fileName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    if (idx < state.queueEntries.lastIndex) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .size(22.dp)
                                .background(Color(0xAA0B0D12))
                                .clickable {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onMoveQueueItem(idx, idx + 1)
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.SwapHoriz,
                                contentDescription = "Move right",
                                tint = CinePalette.TextPrimary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }

            item {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(CinePalette.GlassSurface)
                        .border(1.dp, dynamicAccent.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                        .clickable {
                            addMorePicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                            )
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Rounded.Add, contentDescription = "Add more", tint = dynamicAccent, modifier = Modifier.size(20.dp))
                        Text("Add", color = dynamicAccent, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    if (showDrawer) {
        LookAndFeelDrawer(
            config = state.config,
            accentColor = dynamicAccent,
            onSelectPreset = onSelectPreset,
            onUpdateConfig = onUpdateConfig,
            onDismiss = { showDrawer = false }
        )
    }
}
