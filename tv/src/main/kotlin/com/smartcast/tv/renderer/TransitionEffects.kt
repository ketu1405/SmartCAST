package com.smartcast.tv.renderer

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.smartcast.protocol.SlideshowConfig
import com.smartcast.protocol.TransitionMode
import com.smartcast.protocol.TransitionType
import kotlin.random.Random

/**
 * Selects transitions matching [SlideshowConfig] while preventing the exact same
 * transition from repeating back-to-back in RANDOM/CUSTOM modes.
 */
class TransitionSelector {
    private var lastPicked: TransitionType? = null

    fun pickNext(config: SlideshowConfig): TransitionType {
        val pool = when (config.transitionMode) {
            TransitionMode.CROSSFADE -> listOf(TransitionType.CROSS_DISSOLVE)
            TransitionMode.RANDOM -> TransitionType.entries
            TransitionMode.CUSTOM -> config.enabledTransitions.toList().ifEmpty {
                listOf(TransitionType.CROSS_DISSOLVE)
            }
        }
        val candidates = if (pool.size > 1) {
            pool.filter { it != lastPicked }.ifEmpty { pool }
        } else {
            pool
        }
        val picked = candidates[Random.nextInt(candidates.size)]
        lastPicked = picked
        return picked
    }
}

private class WipeClipShape(
    private val progressProvider: () -> Float,
    private val fromRight: Boolean
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density
    ): Outline {
        val p = progressProvider().coerceIn(0f, 1f)
        val rect = if (fromRight) {
            Rect(
                left = size.width * (1f - p),
                top = 0f,
                right = size.width,
                bottom = size.height
            )
        } else {
            Rect(
                left = 0f,
                top = 0f,
                right = size.width * p,
                bottom = size.height
            )
        }
        return Outline.Rectangle(rect)
    }
}

/**
 * Applies one of the 6 curated cinema transitions strictly inside GPU `graphicsLayer`
 * (API 28 / Fire OS 7+ safe — zero AGSL or RenderEffect dependencies).
 */
fun Modifier.applySlideTransition(
    transition: TransitionType,
    progress: () -> Float,
    isIncoming: Boolean
): Modifier {
    return this.graphicsLayer {
        val p = progress().coerceIn(0f, 1f)
        when (transition) {
            TransitionType.CROSS_DISSOLVE -> {
                alpha = if (isIncoming) p else 1f - p
            }

            TransitionType.PARALLAX_SLIDE -> {
                if (isIncoming) {
                    translationX = (1f - p) * size.width
                    alpha = (0.35f + 0.65f * p).coerceIn(0f, 1f)
                } else {
                    translationX = -p * size.width * 0.35f
                    alpha = (1f - 0.5f * p).coerceIn(0f, 1f)
                }
            }

            TransitionType.ZOOM_THROUGH -> {
                if (isIncoming) {
                    val s = 0.90f + 0.10f * p
                    scaleX = s
                    scaleY = s
                    alpha = p
                } else {
                    val s = 1.0f + 0.18f * p
                    scaleX = s
                    scaleY = s
                    alpha = 1f - p
                }
            }

            TransitionType.BLUR_FADE -> {
                // Fire OS 7/8 safe atmospheric soften via slight bloom scale + smooth envelope
                if (isIncoming) {
                    val s = 1.04f - 0.04f * p
                    scaleX = s
                    scaleY = s
                    alpha = p * p
                } else {
                    val s = 1.0f + 0.05f * p
                    scaleX = s
                    scaleY = s
                    alpha = (1f - p) * (1f - p)
                }
            }

            TransitionType.DIRECTIONAL_WIPE -> {
                if (isIncoming) {
                    clip = true
                    shape = WipeClipShape(progressProvider = progress, fromRight = true)
                    alpha = 1f
                } else {
                    translationX = -p * size.width * 0.12f
                    alpha = 1f - 0.35f * p
                }
            }

            TransitionType.POLAROID_CARD -> {
                if (isIncoming) {
                    val eased = 1f - (1f - p) * (1f - p) * (1f - p)
                    translationY = (1f - eased) * size.height * 0.45f
                    rotationZ = (1f - eased) * -4.5f
                    val s = 0.92f + 0.08f * eased
                    scaleX = s
                    scaleY = s
                    alpha = (p * 1.4f).coerceIn(0f, 1f)
                } else {
                    val s = 1.0f - 0.04f * p
                    scaleX = s
                    scaleY = s
                    alpha = (1f - p * 0.85f).coerceIn(0f, 1f)
                }
            }
        }
    }
}
