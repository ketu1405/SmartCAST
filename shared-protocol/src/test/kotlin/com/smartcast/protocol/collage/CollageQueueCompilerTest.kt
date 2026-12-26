package com.smartcast.protocol.collage

import com.smartcast.protocol.CollageMode
import com.smartcast.protocol.MediaItemDto
import com.smartcast.protocol.MediaType
import com.smartcast.protocol.MoodPreset
import com.smartcast.protocol.SlideshowConfig
import kotlin.test.Test
import kotlin.test.assertEquals

class CollageQueueCompilerTest {

    private fun portrait9x16(id: String, focalX: Float = 0.5f, focalY: Float = 0.35f) = MediaItemDto(
        id = id,
        type = MediaType.IMAGE,
        fileName = "$id.jpg",
        mimeType = "image/jpeg",
        width = 1080,
        height = 1920,
        focalPointX = focalX,
        focalPointY = focalY,
        streamPath = "/media/$id",
        slotThumbPath = "/photo/$id"
    )

    private fun portrait3x4(id: String, focalX: Float = 0.48f, focalY: Float = 0.32f) = MediaItemDto(
        id = id,
        type = MediaType.IMAGE,
        fileName = "$id.jpg",
        mimeType = "image/jpeg",
        width = 3000,
        height = 4000,
        focalPointX = focalX,
        focalPointY = focalY,
        streamPath = "/media/$id",
        slotThumbPath = "/photo/$id"
    )

    private fun landscape(id: String) = MediaItemDto(
        id = id,
        type = MediaType.IMAGE,
        fileName = "$id.jpg",
        mimeType = "image/jpeg",
        width = 4032,
        height = 3024,
        streamPath = "/media/$id",
        slotThumbPath = "/photo/$id"
    )

    private fun square(id: String) = MediaItemDto(
        id = id,
        type = MediaType.IMAGE,
        fileName = "$id.jpg",
        mimeType = "image/jpeg",
        width = 2048,
        height = 2048,
        streamPath = "/media/$id",
        slotThumbPath = "/photo/$id"
    )

    private fun video(id: String, durationMs: Long = 24_000L) = MediaItemDto(
        id = id,
        type = MediaType.VIDEO,
        fileName = "$id.mp4",
        mimeType = "video/mp4",
        width = 3840,
        height = 2160,
        durationMs = durationMs,
        bitrateBps = 45_000_000L,
        streamPath = "/media/$id",
        slotThumbPath = "/photo/$id"
    )

    @Test
    fun `empty input returns empty list`() {
        assertEquals(emptyList(), CollageQueueCompiler.compile(emptyList()))
    }

    @Test
    fun `isolated portrait compiles to single ambient portrait`() {
        val slides = CollageQueueCompiler.compile(listOf(portrait3x4("p1")))
        assertEquals(1, slides.size)
        assertEquals(SlideLayout.SINGLE_AMBIENT_PORTRAIT, slides[0].layout)
        assertEquals(listOf("p1"), slides[0].tiles.map { it.item.id })
        assertEquals(TileCropMode.FIT_NATURAL, slides[0].tiles[0].cropMode)
    }

    @Test
    fun `balanced splits for runs of 2, 3, 4, and 5`() {
        val two = CollageQueueCompiler.compile((1..2).map { portrait3x4("p$it") })
        assertEquals(listOf(2), two.map { it.tiles.size })
        assertEquals(listOf(SlideLayout.COLLAGE_2_UP), two.map { it.layout })

        val three = CollageQueueCompiler.compile((1..3).map { portrait9x16("p$it") })
        assertEquals(listOf(3), three.map { it.tiles.size })
        assertEquals(listOf(SlideLayout.COLLAGE_3_UP), three.map { it.layout })

        val four = CollageQueueCompiler.compile((1..4).map { portrait3x4("p$it") })
        assertEquals(listOf(2, 2), four.map { it.tiles.size })
        assertEquals(listOf(SlideLayout.COLLAGE_2_UP, SlideLayout.COLLAGE_2_UP), four.map { it.layout })

        val five = CollageQueueCompiler.compile((1..5).map { portrait3x4("p$it") })
        assertEquals(listOf(3, 2), five.map { it.tiles.size })
        assertEquals(listOf(SlideLayout.COLLAGE_3_UP, SlideLayout.COLLAGE_2_UP), five.map { it.layout })
    }

    @Test
    fun `tall 9x16 runs prefer 3-up triptych with natural fit`() {
        val six = CollageQueueCompiler.compile((1..6).map { portrait9x16("t$it") })
        assertEquals(listOf(3, 3), six.map { it.tiles.size })
        six.flatMap { it.tiles }.forEach {
            assertEquals(TileCropMode.FIT_NATURAL, it.cropMode)
        }

        val seven = CollageQueueCompiler.compile((1..7).map { portrait9x16("t$it") })
        assertEquals(listOf(3, 2, 2), seven.map { it.tiles.size })

        val eight = CollageQueueCompiler.compile((1..8).map { portrait9x16("t$it") })
        assertEquals(listOf(3, 3, 2), eight.map { it.tiles.size })

        val nine = CollageQueueCompiler.compile((1..9).map { portrait9x16("t$it") })
        assertEquals(listOf(3, 3, 3), nine.map { it.tiles.size })
    }

    @Test
    fun `standard 3x4 runs prefer 2-up and focal-crop when placed in 3-up`() {
        val six = CollageQueueCompiler.compile((1..6).map { portrait3x4("s$it") })
        assertEquals(listOf(2, 2, 2), six.map { it.tiles.size })
        six.flatMap { it.tiles }.forEach {
            assertEquals(TileCropMode.FIT_NATURAL, it.cropMode)
        }

        val eight = CollageQueueCompiler.compile((1..8).map { portrait3x4("s$it") })
        assertEquals(listOf(2, 2, 2, 2), eight.map { it.tiles.size })

        val threeClassic = CollageQueueCompiler.compile(
            listOf(
                portrait3x4("c1", focalX = 0.25f, focalY = 0.30f),
                portrait3x4("c2", focalX = 0.72f, focalY = 0.40f),
                portrait3x4("c3", focalX = 0.50f, focalY = 0.28f)
            )
        )
        assertEquals(listOf(SlideLayout.COLLAGE_3_UP), threeClassic.map { it.layout })
        threeClassic[0].tiles.forEach {
            assertEquals(TileCropMode.SMART_FOCAL_CROP, it.cropMode)
        }
        assertEquals(0.25f, threeClassic[0].tiles[0].focalPointX)
        assertEquals(0.30f, threeClassic[0].tiles[0].focalPointY)
        assertEquals(0.72f, threeClassic[0].tiles[1].focalPointX)
    }

    @Test
    fun `strict chronological order preserved across mixed boundaries`() {
        val input = listOf(
            portrait3x4("p1"),
            portrait3x4("p2"),
            portrait3x4("p3"),
            portrait3x4("p4"),
            landscape("l1"),
            portrait9x16("p5"),
            portrait9x16("p6"),
            square("sq1"),
            video("v1", durationMs = 15_000L),
            portrait3x4("p7")
        )

        val slides = CollageQueueCompiler.compile(input)
        assertEquals(
            listOf(
                SlideLayout.COLLAGE_2_UP,
                SlideLayout.COLLAGE_2_UP,
                SlideLayout.SINGLE_LANDSCAPE,
                SlideLayout.COLLAGE_2_UP,
                SlideLayout.SINGLE_LANDSCAPE,
                SlideLayout.SINGLE_VIDEO,
                SlideLayout.SINGLE_AMBIENT_PORTRAIT
            ),
            slides.map { it.layout }
        )

        // Exact input order retained across flattened slide tiles
        assertEquals(
            input.map { it.id },
            slides.flatMap { slide -> slide.tiles.map { it.item.id } }
        )
        // Sequential slide indices
        assertEquals((0 until slides.size).toList(), slides.map { it.slideIndex })
        // Video retains its native duration
        assertEquals(15_000L, slides[5].durationMs)
    }

    @Test
    fun `collage mode off emits every portrait individually`() {
        val config = SlideshowConfig.fromPreset(MoodPreset.CINEMA).copy(collageMode = CollageMode.OFF)
        val input = listOf(portrait3x4("p1"), portrait3x4("p2"), portrait9x16("p3"))
        val slides = CollageQueueCompiler.compile(input, config)
        assertEquals(3, slides.size)
        slides.forEach {
            assertEquals(SlideLayout.SINGLE_AMBIENT_PORTRAIT, it.layout)
            assertEquals(1, it.tiles.size)
        }
    }

    @Test
    fun `auto-scaled collage durations match 1x, 1_5x, and 2_1x`() {
        val input = listOf(
            landscape("l1"),
            portrait3x4("p1"),
            portrait3x4("p2"),
            landscape("l2"),
            portrait9x16("p3"),
            portrait9x16("p4"),
            portrait9x16("p5"),
            video("v1", durationMs = 32_500L)
        )

        val scaledConfig = SlideshowConfig.fromPreset(MoodPreset.CINEMA).copy(
            photoDurationSec = 10f,
            autoScaleCollageDuration = true
        )
        val scaledSlides = CollageQueueCompiler.compile(input, scaledConfig)
        assertEquals(10_000L, scaledSlides[0].durationMs)
        assertEquals(1.0, scaledSlides[0].durationMultiplier)
        assertEquals(15_000L, scaledSlides[1].durationMs)
        assertEquals(1.5, scaledSlides[1].durationMultiplier)
        assertEquals(21_000L, scaledSlides[3].durationMs)
        assertEquals(2.1, scaledSlides[3].durationMultiplier)
        assertEquals(32_500L, scaledSlides[4].durationMs)

        val unscaledConfig = scaledConfig.copy(autoScaleCollageDuration = false)
        val unscaledSlides = CollageQueueCompiler.compile(input, unscaledConfig)
        assertEquals(10_000L, unscaledSlides[0].durationMs)
        assertEquals(10_000L, unscaledSlides[1].durationMs)
        assertEquals(10_000L, unscaledSlides[3].durationMs)
        assertEquals(32_500L, unscaledSlides[4].durationMs)
    }

    @Test
    fun `focal points are clamped to unit range`() {
        val item = portrait3x4("p1", focalX = -0.5f, focalY = 1.8f)
        val slide = CollageQueueCompiler.compile(listOf(item)).single()
        assertEquals(0f, slide.tiles[0].focalPointX)
        assertEquals(1f, slide.tiles[0].focalPointY)
    }
}
