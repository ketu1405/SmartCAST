@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.smartcast.tv.renderer

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.smartcast.tv.R
import kotlin.math.min

/**
 * Persistent Media3 [PlayerView] backed by `TextureView` so Fire OS 7/8 and MediaTek
 * OMX decoders properly apply 90°/180°/270° MP4 rotation metadata, smooth Compose
 * alpha crossfades, and live on-the-go Landscape/Zoom rotation with zero clipping.
 */
@Composable
fun VideoPlayerLayer(
    player: ExoPlayer,
    alphaProvider: () -> Float,
    manualTransform: ManualTransform = ManualTransform(),
    modifier: Modifier = Modifier
) {
    var videoW by remember(player) { mutableIntStateOf(player.videoSize.width) }
    var videoH by remember(player) { mutableIntStateOf(player.videoSize.height) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoW = videoSize.width
                    videoH = videoSize.height
                }
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    AndroidView(
        factory = { ctx ->
            (LayoutInflater.from(ctx).inflate(R.layout.tv_video_player_view, null) as PlayerView).apply {
                setKeepContentOnPlayerReset(true)
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                this.player = player
            }
        },
        update = { view ->
            if (view.player !== player) {
                view.player = player
            }
            val rot = ((manualTransform.rotationDegrees % 360) + 360) % 360
            val baseScale = computeRotatedFitScale(
                containerW = view.width.toFloat(),
                containerH = view.height.toFloat(),
                videoW = videoW.toFloat(),
                videoH = videoH.toFloat(),
                rotationDegrees = rot
            )
            val totalScale = baseScale * manualTransform.zoomScale.coerceIn(1f, 5f)
            view.pivotX = view.width / 2f
            view.pivotY = view.height / 2f
            view.rotation = rot.toFloat()
            view.scaleX = totalScale
            view.scaleY = totalScale
            view.translationX = manualTransform.panOffsetX * view.width * 0.5f
            view.translationY = manualTransform.panOffsetY * view.height * 0.5f
        },
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = alphaProvider().coerceIn(0f, 1f)
            }
    )
}

/**
 * Computes exact uniform scale so a FIT-rendered video rotated by 90°/270°
 * fills the TV screen without cropping (e.g., 9:16 portrait -> full 16:9 landscape).
 */
private fun computeRotatedFitScale(
    containerW: Float,
    containerH: Float,
    videoW: Float,
    videoH: Float,
    rotationDegrees: Int
): Float {
    if (rotationDegrees != 90 && rotationDegrees != 270) return 1f
    if (containerW <= 0f || containerH <= 0f) return 1f
    if (videoW <= 0f || videoH <= 0f) {
        return min(containerW / containerH, containerH / containerW)
    }
    val fitScale = min(containerW / videoW, containerH / videoH)
    val renderedW = videoW * fitScale
    val renderedH = videoH * fitScale
    // After 90°/270° rotation, width & height swap
    return min(containerW / renderedH, containerH / renderedW)
}
