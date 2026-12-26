package com.smartcast.protocol.collage

import com.smartcast.protocol.MediaItemDto
import kotlinx.serialization.Serializable

@Serializable
enum class SlideLayout {
    SINGLE_LANDSCAPE,
    SINGLE_AMBIENT_PORTRAIT,
    COLLAGE_2_UP,
    COLLAGE_3_UP,
    SINGLE_VIDEO
}

@Serializable
enum class TileCropMode {
    FIT_NATURAL,
    SMART_FOCAL_CROP
}

@Serializable
data class CollageTile(
    val item: MediaItemDto,
    val slotIndex: Int,
    val cropMode: TileCropMode,
    val focalPointX: Float,
    val focalPointY: Float
)

@Serializable
data class CompiledSlide(
    val slideIndex: Int,
    val layout: SlideLayout,
    val tiles: List<CollageTile>,
    val durationMs: Long,
    val durationMultiplier: Double
)
