@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.smartcast.tv.renderer

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.smartcast.tv.R

/**
 * Persistent Media3 [PlayerView] backed by `TextureView` so Fire OS 7/8 and MediaTek
 * OMX decoders properly apply 90°/180°/270° MP4 rotation metadata and smooth Compose
 * alpha crossfades work cleanly with zero black flash.
 */
@Composable
fun VideoPlayerLayer(
    player: ExoPlayer,
    alphaProvider: () -> Float,
    modifier: Modifier = Modifier
) {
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
        },
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = alphaProvider().coerceIn(0f, 1f)
            }
    )
}
