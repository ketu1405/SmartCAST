package com.smartcast.tv.renderer

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import com.smartcast.protocol.KenBurnsLevel
import kotlin.math.abs

/**
 * Zero-recomposition GPU Ken Burns motion anchored around `(focalX, focalY)`.
 * Translation is clamped strictly to `(scale - 1) * size / 2` so black edges never appear.
 */
fun Modifier.kenBurnsMotion(
    slideKey: Any,
    level: KenBurnsLevel,
    focalX: Float,
    focalY: Float,
    isPlaying: Boolean,
    durationMs: Long,
    seed: Int = 0
): Modifier = composed {
    if (level == KenBurnsLevel.OFF) return@composed this

    val progress = remember(slideKey, seed) { Animatable(0f) }

    LaunchedEffect(slideKey, seed, isPlaying, durationMs) {
        if (!isPlaying) {
            progress.stop()
            return@LaunchedEffect
        }
        val remaining = (1f - progress.value).coerceIn(0f, 1f)
        val remainingMs = (durationMs.coerceAtLeast(2_000L) * remaining).toInt().coerceAtLeast(250)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = remainingMs, easing = LinearEasing)
        )
    }

    val maxScale = when (level) {
        KenBurnsLevel.OFF -> 1.00f
        KenBurnsLevel.SUBTLE -> 1.05f
        KenBurnsLevel.CINEMATIC -> 1.12f
    }

    val zoomIn = (abs(seed) % 2) == 0
    val clampedFx = focalX.coerceIn(0f, 1f)
    val clampedFy = focalY.coerceIn(0f, 1f)
    val driftXSign = if ((abs(seed) / 2) % 2 == 0) 1f else -1f

    this.graphicsLayer {
        val t = progress.value
        val s = if (zoomIn) {
            1.0f + (maxScale - 1.0f) * t
        } else {
            maxScale - (maxScale - 1.0f) * t
        }
        val maxTx = ((s - 1.0f) * size.width) / 2f
        val maxTy = ((s - 1.0f) * size.height) / 2f

        val focalBiasX = (0.5f - clampedFx) * 2f // [-1, 1]
        val focalBiasY = (0.5f - clampedFy) * 2f // [-1, 1]
        val driftX = (t - 0.5f) * 0.45f * driftXSign

        scaleX = s
        scaleY = s
        translationX = ((focalBiasX + driftX) * maxTx).coerceIn(-maxTx, maxTx)
        translationY = (focalBiasY * maxTy).coerceIn(-maxTy, maxTy)
    }
}
