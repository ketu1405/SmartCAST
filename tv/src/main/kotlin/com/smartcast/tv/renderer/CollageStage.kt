package com.smartcast.tv.renderer

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.tv.material3.Text
import coil3.asDrawable
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import com.smartcast.protocol.CollageFrameStyle
import com.smartcast.protocol.ProtocolConstants
import com.smartcast.protocol.SlideshowConfig
import com.smartcast.protocol.TransitionType
import com.smartcast.protocol.collage.CollageTile
import com.smartcast.protocol.collage.CompiledSlide
import com.smartcast.protocol.collage.SlideLayout
import com.smartcast.tv.player.LookaheadPrefetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ManualTransform(
    val zoomScale: Float = 1f,
    val panOffsetX: Float = 0f,
    val panOffsetY: Float = 0f,
    val rotationDegrees: Int = 0
)

/**
 * Double-buffered dual-layer GPU photo & collage stage (Layer A & Layer B).
 * Runs at 60fps on Fire OS 7/8 with zero AGSL shaders or Android 13+ dependencies.
 */
@Composable
fun CollageStage(
    activeSlide: CompiledSlide?,
    mediaBaseUrl: String,
    sessionToken: String,
    screenWidth: Int,
    screenHeight: Int,
    config: SlideshowConfig,
    isPlaying: Boolean,
    activeSpotlightTileId: String?,
    manualTransform: ManualTransform,
    modifier: Modifier = Modifier
) {
    val transitionSelector = remember { TransitionSelector() }
    var layerOutgoing by remember { mutableStateOf<CompiledSlide?>(null) }
    var layerIncoming by remember { mutableStateOf<CompiledSlide?>(null) }
    var currentTransition by remember { mutableStateOf(TransitionType.CROSS_DISSOLVE) }
    val transitionProgress = remember { Animatable(1f) }

    LaunchedEffect(activeSlide?.slideIndex, activeSlide?.layout, activeSlide?.tiles?.map { it.item.id }) {
        val next = activeSlide
        if (next == null || next.layout == SlideLayout.SINGLE_VIDEO) {
            layerOutgoing = null
            layerIncoming = null
            transitionProgress.snapTo(1f)
            return@LaunchedEffect
        }

        if (layerIncoming == null) {
            layerIncoming = next
            layerOutgoing = null
            transitionProgress.snapTo(1f)
            return@LaunchedEffect
        }

        // Same slide items updated (e.g. live frame style switch) — update without re-transitioning
        if (layerIncoming?.tiles?.map { it.item.id } == next.tiles.map { it.item.id }) {
            layerIncoming = next
            return@LaunchedEffect
        }

        layerOutgoing = layerIncoming
        layerIncoming = next
        currentTransition = transitionSelector.pickNext(config)
        transitionProgress.snapTo(0f)
        transitionProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = config.transitionSpeed.durationMs.toInt(),
                easing = FastOutSlowInEasing
            )
        )
        layerOutgoing = null
    }

    Box(modifier = modifier.fillMaxSize().background(Color(0xFF080A0F))) {
        layerOutgoing?.let { slide ->
            SlideContent(
                slide = slide,
                mediaBaseUrl = mediaBaseUrl,
                sessionToken = sessionToken,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                config = config,
                isPlaying = false,
                activeSpotlightTileId = null,
                manualTransform = ManualTransform(),
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(0f)
                    .applySlideTransition(
                        transition = currentTransition,
                        progress = { transitionProgress.value },
                        isIncoming = false
                    )
            )
        }

        layerIncoming?.let { slide ->
            SlideContent(
                slide = slide,
                mediaBaseUrl = mediaBaseUrl,
                sessionToken = sessionToken,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                config = config,
                isPlaying = isPlaying && activeSpotlightTileId == null,
                activeSpotlightTileId = activeSpotlightTileId,
                manualTransform = manualTransform,
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(1f)
                    .applySlideTransition(
                        transition = currentTransition,
                        progress = { transitionProgress.value },
                        isIncoming = true
                    )
            )
        }
    }
}

@Composable
private fun SlideContent(
    slide: CompiledSlide,
    mediaBaseUrl: String,
    sessionToken: String,
    screenWidth: Int,
    screenHeight: Int,
    config: SlideshowConfig,
    isPlaying: Boolean,
    activeSpotlightTileId: String?,
    manualTransform: ManualTransform,
    modifier: Modifier = Modifier
) {
    val (slotW, slotH) = remember(slide.layout, screenWidth, screenHeight) {
        LookaheadPrefetcher.computeSlotPixels(slide.layout, screenWidth, screenHeight)
    }

    Box(modifier = modifier.fillMaxSize()) {
        when (slide.layout) {
            SlideLayout.SINGLE_LANDSCAPE -> {
                val tile = slide.tiles.firstOrNull() ?: return
                PhotoTileImage(
                    tile = tile,
                    mediaBaseUrl = mediaBaseUrl,
                    sessionToken = sessionToken,
                    slotW = slotW,
                    slotH = slotH,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .applyManualTransform(manualTransform)
                        .kenBurnsMotion(
                            slideKey = "${slide.slideIndex}_${tile.item.id}",
                            level = config.kenBurnsLevel,
                            focalX = tile.focalPointX,
                            focalY = tile.focalPointY,
                            isPlaying = isPlaying,
                            durationMs = slide.durationMs,
                            seed = tile.item.id.hashCode()
                        )
                )
            }

            SlideLayout.SINGLE_AMBIENT_PORTRAIT -> {
                val tile = slide.tiles.firstOrNull() ?: return
                AmbientPortraitSlide(
                    slide = slide,
                    tile = tile,
                    mediaBaseUrl = mediaBaseUrl,
                    sessionToken = sessionToken,
                    slotW = slotW,
                    slotH = slotH,
                    config = config,
                    isPlaying = isPlaying,
                    manualTransform = manualTransform
                )
            }

            SlideLayout.COLLAGE_2_UP, SlideLayout.COLLAGE_3_UP -> {
                PortraitCollageSlide(
                    slide = slide,
                    mediaBaseUrl = mediaBaseUrl,
                    sessionToken = sessionToken,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    slotW = slotW,
                    slotH = slotH,
                    config = config,
                    isPlaying = isPlaying,
                    activeSpotlightTileId = activeSpotlightTileId,
                    manualTransform = manualTransform
                )
            }

            SlideLayout.SINGLE_VIDEO -> Unit
        }
    }
}

@Composable
private fun AmbientPortraitSlide(
    slide: CompiledSlide,
    tile: CollageTile,
    mediaBaseUrl: String,
    sessionToken: String,
    slotW: Int,
    slotH: Int,
    config: SlideshowConfig,
    isPlaying: Boolean,
    manualTransform: ManualTransform
) {
    var blurredBackdrop by remember(tile.item.id) { mutableStateOf<ImageBitmap?>(null) }

    Box(modifier = Modifier.fillMaxSize()) {
        // Blurred dimmed parallax backdrop (zero black bars, API 28 safe)
        blurredBackdrop?.let { bmp ->
            Image(
                bitmap = bmp,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = 1.15f
                        scaleY = 1.15f
                        alpha = 0.62f
                    }
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(Color(0x44080A0F), Color(0xBB080A0F))
                    )
                )
        )

        // Crisp foreground portrait anchored cleanly in center
        val framePadding = when (config.collageFrameStyle) {
            CollageFrameStyle.CLEAN -> 24.dp
            CollageFrameStyle.SCRAPBOOK -> 32.dp
            CollageFrameStyle.BORDERLESS -> 0.dp
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(vertical = framePadding),
            contentAlignment = Alignment.Center
        ) {
            FramedTileWrapper(
                tile = tile,
                frameStyle = config.collageFrameStyle,
                tiltDegrees = if (config.collageFrameStyle == CollageFrameStyle.SCRAPBOOK) 1.0f else 0f,
                modifier = Modifier
                    .fillMaxHeight()
                    .applyManualTransform(manualTransform)
            ) {
                PhotoTileImage(
                    tile = tile,
                    mediaBaseUrl = mediaBaseUrl,
                    sessionToken = sessionToken,
                    slotW = slotW,
                    slotH = slotH,
                    contentScale = ContentScale.Fit,
                    onBitmapLoaded = { bmp ->
                        if (blurredBackdrop == null) {
                            blurredBackdrop = withContext(Dispatchers.Default) {
                                FastBoxBlur.createBlurredBackdrop(bmp)
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxHeight()
                        .kenBurnsMotion(
                            slideKey = "${slide.slideIndex}_${tile.item.id}",
                            level = config.kenBurnsLevel,
                            focalX = tile.focalPointX,
                            focalY = tile.focalPointY,
                            isPlaying = isPlaying,
                            durationMs = slide.durationMs,
                            seed = tile.item.id.hashCode()
                        )
                )
            }
        }
    }
}

@Composable
private fun PortraitCollageSlide(
    slide: CompiledSlide,
    mediaBaseUrl: String,
    sessionToken: String,
    screenWidth: Int,
    screenHeight: Int,
    slotW: Int,
    slotH: Int,
    config: SlideshowConfig,
    isPlaying: Boolean,
    activeSpotlightTileId: String?,
    manualTransform: ManualTransform
) {
    val frameStyle = config.collageFrameStyle
    val outerPadding = when (frameStyle) {
        CollageFrameStyle.CLEAN -> 24.dp
        CollageFrameStyle.SCRAPBOOK -> 30.dp
        CollageFrameStyle.BORDERLESS -> 0.dp
    }
    val gutter = when (frameStyle) {
        CollageFrameStyle.CLEAN -> 12.dp
        CollageFrameStyle.SCRAPBOOK -> 22.dp
        CollageFrameStyle.BORDERLESS -> 2.dp
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                if (frameStyle == CollageFrameStyle.CLEAN) {
                    Brush.linearGradient(
                        colors = listOf(Color(0xFF0B0E17), Color(0xFF13192A), Color(0xFF0B0E17))
                    )
                } else {
                    Brush.linearGradient(colors = listOf(Color(0xFF080A0F), Color(0xFF0D111B)))
                }
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(outerPadding),
            horizontalArrangement = Arrangement.spacedBy(gutter),
            verticalAlignment = Alignment.CenterVertically
        ) {
            slide.tiles.forEachIndexed { idx, tile ->
                val isSpotlighted = activeSpotlightTileId == tile.item.id
                val hasSpotlight = activeSpotlightTileId != null
                val siblingAlpha by animateFloatAsState(
                    targetValue = if (hasSpotlight && !isSpotlighted) 0.12f else 1f,
                    animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                    label = "siblingAlpha"
                )
                val entryProgress = remember(slide.slideIndex, tile.item.id) { Animatable(0f) }

                LaunchedEffect(slide.slideIndex, tile.item.id) {
                    entryProgress.snapTo(0f)
                    delay(idx * 150L) // Staggered 150ms entrance per tile
                    entryProgress.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing)
                    )
                }

                val tilt = if (frameStyle == CollageFrameStyle.SCRAPBOOK) {
                    if (idx % 2 == 0) -1.5f else 1.5f
                } else {
                    0f
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .graphicsLayer {
                            val ep = entryProgress.value
                            alpha = ep * siblingAlpha
                            translationY = (1f - ep) * 44f
                        },
                    contentAlignment = Alignment.Center
                ) {
                    FramedTileWrapper(
                        tile = tile,
                        frameStyle = frameStyle,
                        tiltDegrees = tilt,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        PhotoTileImage(
                            tile = tile,
                            mediaBaseUrl = mediaBaseUrl,
                            sessionToken = sessionToken,
                            slotW = slotW,
                            slotH = slotH,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .kenBurnsMotion(
                                    slideKey = "${slide.slideIndex}_${tile.item.id}",
                                    level = config.kenBurnsLevel,
                                    focalX = tile.focalPointX,
                                    focalY = tile.focalPointY,
                                    isPlaying = isPlaying,
                                    durationMs = slide.durationMs,
                                    seed = tile.item.id.hashCode() + idx * 31
                                )
                        )
                    }
                }
            }
        }

        // Smooth shared-bounds Spotlight expansion overlay for requested collage tile
        val spotlightTile = slide.tiles.firstOrNull { it.item.id == activeSpotlightTileId }
        val spotlightScale by animateFloatAsState(
            targetValue = if (spotlightTile != null) 1f else 0.85f,
            animationSpec = spring(
                dampingRatio = 0.82f,
                stiffness = Spring.StiffnessMediumLow
            ),
            label = "spotlightScale"
        )
        val spotlightAlpha by animateFloatAsState(
            targetValue = if (spotlightTile != null) 1f else 0f,
            animationSpec = tween(durationMillis = 280),
            label = "spotlightAlpha"
        )

        if (spotlightTile != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(10f)
                    .background(Color(0xCC06080D))
                    .graphicsLayer {
                        alpha = spotlightAlpha
                        scaleX = spotlightScale
                        scaleY = spotlightScale
                    },
                contentAlignment = Alignment.Center
            ) {
                val (fullW, fullH) = LookaheadPrefetcher.computeSlotPixels(
                    SlideLayout.SINGLE_LANDSCAPE,
                    screenWidth,
                    screenHeight
                )
                PhotoTileImage(
                    tile = spotlightTile,
                    mediaBaseUrl = mediaBaseUrl,
                    sessionToken = sessionToken,
                    slotW = fullW,
                    slotH = fullH,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp)
                        .applyManualTransform(manualTransform)
                )
            }
        }
    }
}

@Composable
private fun FramedTileWrapper(
    tile: CollageTile,
    frameStyle: CollageFrameStyle,
    tiltDegrees: Float,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    when (frameStyle) {
        CollageFrameStyle.CLEAN -> {
            Box(
                modifier = modifier
                    .shadow(14.dp, RoundedCornerShape(10.dp), ambientColor = Color.Black)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF121620))
            ) {
                content()
            }
        }

        CollageFrameStyle.SCRAPBOOK -> {
            val formattedDate = remember(tile.item.dateTakenEpochMs) {
                if (tile.item.dateTakenEpochMs > 0L) {
                    SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
                        .format(Date(tile.item.dateTakenEpochMs))
                } else {
                    null
                }
            }
            Column(
                modifier = modifier
                    .graphicsLayer { rotationZ = tiltDegrees }
                    .shadow(20.dp, RoundedCornerShape(4.dp), ambientColor = Color.Black)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color(0xFFF6F2EA))
                    .padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(2.dp))
                ) {
                    content()
                }
                if (formattedDate != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = formattedDate,
                        color = Color(0xFF4A4A52),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )
                } else {
                    Spacer(modifier = Modifier.height(14.dp))
                }
            }
        }

        CollageFrameStyle.BORDERLESS -> {
            Box(modifier = modifier.clip(RoundedCornerShape(0.dp))) {
                content()
            }
        }
    }
}

@Composable
private fun PhotoTileImage(
    tile: CollageTile,
    mediaBaseUrl: String,
    sessionToken: String,
    slotW: Int,
    slotH: Int,
    contentScale: ContentScale,
    modifier: Modifier = Modifier,
    onBitmapLoaded: (suspend (Bitmap) -> Unit)? = null
) {
    val context = LocalContext.current
    val url = remember(mediaBaseUrl, tile.item.slotThumbPath, slotW, slotH) {
        "${mediaBaseUrl.trimEnd('/')}${tile.item.slotThumbPath}?w=$slotW&h=$slotH&q=85"
    }
    var loadedBitmap by remember(tile.item.id) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(loadedBitmap) {
        val bmp = loadedBitmap ?: return@LaunchedEffect
        onBitmapLoaded?.invoke(bmp)
    }

    val request = remember(url, sessionToken, slotW, slotH) {
        val headers = if (sessionToken.isNotBlank()) {
            NetworkHeaders.Builder()
                .set(ProtocolConstants.HEADER_SESSION_TOKEN, sessionToken)
                .build()
        } else {
            NetworkHeaders.EMPTY
        }
        ImageRequest.Builder(context)
            .data(url)
            .httpHeaders(headers)
            .memoryCachePolicy(CachePolicy.ENABLED)
            .size(slotW, slotH)
            .allowHardware(onBitmapLoaded == null)
            .build()
    }

    AsyncImage(
        model = request,
        contentDescription = tile.item.fileName,
        contentScale = contentScale,
        onSuccess = { state ->
            if (onBitmapLoaded != null) {
                val drawable = state.result.image.asDrawable(context.resources)
                if (drawable is BitmapDrawable && drawable.bitmap != null) {
                    loadedBitmap = drawable.bitmap
                }
            }
        },
        modifier = modifier
    )
}

private fun Modifier.applyManualTransform(transform: ManualTransform): Modifier {
    return this.graphicsLayer {
        scaleX = transform.zoomScale.coerceIn(1f, 5f)
        scaleY = transform.zoomScale.coerceIn(1f, 5f)
        translationX = transform.panOffsetX * size.width * 0.5f
        translationY = transform.panOffsetY * size.height * 0.5f
        rotationZ = transform.rotationDegrees.toFloat()
    }
}
