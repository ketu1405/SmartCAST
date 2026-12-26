package com.smartcast.protocol.collage

import com.smartcast.protocol.CollageMode
import com.smartcast.protocol.MediaItemDto
import com.smartcast.protocol.MediaType
import com.smartcast.protocol.MoodPreset
import com.smartcast.protocol.SlideshowConfig
import kotlin.math.roundToLong

/**
 * Pure deterministic compiler shared by `:mobile` and `:tv` so both apps produce
 * identical slide indices, collage groupings, crop hints, and auto-scaled durations.
 *
 * Never reorders media items.
 */
object CollageQueueCompiler {
    const val PORTRAIT_ASPECT_THRESHOLD = MediaItemDto.PORTRAIT_ASPECT_THRESHOLD
    const val TALL_PORTRAIT_ASPECT_MAX = 0.65f
    const val ULTRA_TALL_FOR_2UP_THRESHOLD = 0.58f

    const val MULTIPLIER_SINGLE = 1.0
    const val MULTIPLIER_2_UP = 1.5
    const val MULTIPLIER_3_UP = 2.1

    private const val MIN_PHOTO_DURATION_MS = 1_000L

    fun compile(
        items: List<MediaItemDto>,
        config: SlideshowConfig = SlideshowConfig.fromPreset(MoodPreset.CINEMA)
    ): List<CompiledSlide> {
        if (items.isEmpty()) return emptyList()

        val basePhotoMs = (config.photoDurationSec * 1000.0)
            .roundToLong()
            .coerceAtLeast(MIN_PHOTO_DURATION_MS)

        val compiled = ArrayList<CompiledSlide>(items.size)
        val pendingPortraits = ArrayList<MediaItemDto>()

        fun flushPortraitRun() {
            if (pendingPortraits.isEmpty()) return
            val chunkSizes = computeBalancedChunkSizes(pendingPortraits)
            var cursor = 0
            for (size in chunkSizes) {
                val group = pendingPortraits.subList(cursor, cursor + size)
                cursor += size
                val layout = when (size) {
                    2 -> SlideLayout.COLLAGE_2_UP
                    3 -> SlideLayout.COLLAGE_3_UP
                    else -> SlideLayout.SINGLE_AMBIENT_PORTRAIT
                }
                compiled += buildPhotoSlide(
                    slideIndex = compiled.size,
                    layout = layout,
                    group = group,
                    basePhotoMs = basePhotoMs,
                    autoScaleCollageDuration = config.autoScaleCollageDuration
                )
            }
            pendingPortraits.clear()
        }

        for (item in items) {
            when {
                item.type == MediaType.VIDEO -> {
                    flushPortraitRun()
                    compiled += CompiledSlide(
                        slideIndex = compiled.size,
                        layout = SlideLayout.SINGLE_VIDEO,
                        tiles = listOf(buildTile(item, slotIndex = 0, layout = SlideLayout.SINGLE_VIDEO)),
                        durationMs = (item.durationMs ?: 0L).coerceAtLeast(0L),
                        durationMultiplier = MULTIPLIER_SINGLE
                    )
                }

                item.isPortraitPhoto -> {
                    if (config.collageMode == CollageMode.AUTO) {
                        pendingPortraits += item
                    } else {
                        flushPortraitRun()
                        compiled += buildPhotoSlide(
                            slideIndex = compiled.size,
                            layout = SlideLayout.SINGLE_AMBIENT_PORTRAIT,
                            group = listOf(item),
                            basePhotoMs = basePhotoMs,
                            autoScaleCollageDuration = config.autoScaleCollageDuration
                        )
                    }
                }

                else -> {
                    flushPortraitRun()
                    compiled += buildPhotoSlide(
                        slideIndex = compiled.size,
                        layout = SlideLayout.SINGLE_LANDSCAPE,
                        group = listOf(item),
                        basePhotoMs = basePhotoMs,
                        autoScaleCollageDuration = config.autoScaleCollageDuration
                    )
                }
            }
        }

        flushPortraitRun()
        return compiled
    }

    /**
     * Computes balanced collage chunk sizes without ever stranding a trailing `1`
     * for runs of length >= 2:
     * - `1 -> [1]`
     * - `2 -> [2]`
     * - `3 -> [3]`
     * - `4 -> [2, 2]`
     * - `5 -> [3, 2]`
     * - `>= 6`: tall (~9:16, mean AR <= 0.65) prefers 3-up; classic (~3:4, mean AR > 0.65) prefers 2-up.
     */
    internal fun computeBalancedChunkSizes(portraits: List<MediaItemDto>): List<Int> {
        val count = portraits.size
        if (count <= 0) return emptyList()
        if (count == 1) return listOf(1)

        val meanAspectRatio = portraits.map { it.aspectRatio }.average()
        val preferredChunk = if (meanAspectRatio <= TALL_PORTRAIT_ASPECT_MAX) 3 else 2

        val sizes = ArrayList<Int>()
        var remaining = count
        while (remaining > 0) {
            when (remaining) {
                2 -> {
                    sizes += 2
                    remaining = 0
                }

                3 -> {
                    sizes += 3
                    remaining = 0
                }

                4 -> {
                    sizes += 2
                    sizes += 2
                    remaining = 0
                }

                5 -> {
                    sizes += 3
                    sizes += 2
                    remaining = 0
                }

                else -> {
                    sizes += preferredChunk
                    remaining -= preferredChunk
                }
            }
        }
        return sizes
    }

    private fun buildPhotoSlide(
        slideIndex: Int,
        layout: SlideLayout,
        group: List<MediaItemDto>,
        basePhotoMs: Long,
        autoScaleCollageDuration: Boolean
    ): CompiledSlide {
        val multiplier = if (autoScaleCollageDuration) {
            when (layout) {
                SlideLayout.COLLAGE_2_UP -> MULTIPLIER_2_UP
                SlideLayout.COLLAGE_3_UP -> MULTIPLIER_3_UP
                else -> MULTIPLIER_SINGLE
            }
        } else {
            MULTIPLIER_SINGLE
        }

        val tiles = group.mapIndexed { idx, item ->
            buildTile(item = item, slotIndex = idx, layout = layout)
        }
        val durationMs = (basePhotoMs * multiplier).roundToLong()

        return CompiledSlide(
            slideIndex = slideIndex,
            layout = layout,
            tiles = tiles,
            durationMs = durationMs,
            durationMultiplier = multiplier
        )
    }

    private fun buildTile(
        item: MediaItemDto,
        slotIndex: Int,
        layout: SlideLayout
    ): CollageTile {
        val cropMode = when (layout) {
            SlideLayout.COLLAGE_3_UP ->
                if (item.aspectRatio > TALL_PORTRAIT_ASPECT_MAX) TileCropMode.SMART_FOCAL_CROP
                else TileCropMode.FIT_NATURAL

            SlideLayout.COLLAGE_2_UP ->
                if (item.aspectRatio < ULTRA_TALL_FOR_2UP_THRESHOLD) TileCropMode.SMART_FOCAL_CROP
                else TileCropMode.FIT_NATURAL

            else -> TileCropMode.FIT_NATURAL
        }

        return CollageTile(
            item = item,
            slotIndex = slotIndex,
            cropMode = cropMode,
            focalPointX = item.focalPointX.coerceIn(0f, 1f),
            focalPointY = item.focalPointY.coerceIn(0f, 1f)
        )
    }
}
