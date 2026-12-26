package com.smartcast.protocol

import com.smartcast.protocol.ProtocolConstants.CastProtocolJson
import com.smartcast.protocol.collage.CollageQueueCompiler
import com.smartcast.protocol.collage.CompiledSlide
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CastMessageSerializationTest {

    private fun roundTrip(message: CastMessage, expectedType: String): CastMessage {
        val encoded = CastProtocolJson.encodeToString<CastMessage>(message)
        val jsonObj = CastProtocolJson.parseToJsonElement(encoded).jsonObject
        assertEquals(expectedType, jsonObj["type"]?.jsonPrimitive?.content)
        val decoded = CastProtocolJson.decodeFromString<CastMessage>(encoded)
        assertEquals(message, decoded)
        return decoded
    }

    @Test
    fun `hello handshake round trips with discriminator`() {
        val msg = CastMessage.HelloHandshake(
            sessionId = "sess-01",
            sessionToken = "tok-abcdef",
            mediaBaseUrl = "http://192.168.1.42:54321",
            senderName = "Pixel 9"
        )
        roundTrip(msg, "hello_handshake")
    }

    @Test
    fun `device capabilities round trips`() {
        val msg = CastMessage.DeviceCapabilities(
            deviceId = "a3f9c2b1",
            deviceName = "Living Room TV",
            model = "AFTMM",
            sdkInt = 28,
            screenWidth = 1920,
            screenHeight = 1080,
            refreshRateHz = 60f,
            supportedCodecs = listOf("video/avc", "video/hevc"),
            maxVideoWidth = 3840,
            maxVideoHeight = 2160,
            maxVideoFrameRate = 60,
            hdrSupported = true,
            freeStorageMb = 1840L,
            cacheCapMb = 736L,
            wifiBand = "5 GHz",
            wifiLinkSpeedMbps = 866
        )
        roundTrip(msg, "device_capabilities")
    }

    @Test
    fun `queue manifest with image and video items round trips`() {
        val msg = CastMessage.QueueManifest(
            sessionId = "sess-01",
            startSlideIndex = 1,
            config = SlideshowConfig.fromPreset(MoodPreset.ALBUM),
            items = listOf(
                MediaItemDto(
                    id = "img_1",
                    type = MediaType.IMAGE,
                    fileName = "IMG_001.jpg",
                    mimeType = "image/jpeg",
                    width = 3024,
                    height = 4032,
                    dateTakenEpochMs = 1_766_752_452_000L,
                    focalPointX = 0.49f,
                    focalPointY = 0.34f,
                    streamPath = "/media/img_1",
                    slotThumbPath = "/photo/img_1"
                ),
                MediaItemDto(
                    id = "vid_1",
                    type = MediaType.VIDEO,
                    fileName = "VID_001.mp4",
                    mimeType = "video/mp4",
                    width = 3840,
                    height = 2160,
                    durationMs = 24_000L,
                    bitrateBps = 45_000_000L,
                    dateTakenEpochMs = 1_766_753_100_000L,
                    streamPath = "/media/vid_1",
                    slotThumbPath = "/photo/vid_1",
                    fileSizeBytes = 135_000_000L
                )
            )
        )
        roundTrip(msg, "queue_manifest")
    }

    @Test
    fun `all playback command actions round trip`() {
        val commands = listOf(
            CastMessage.PlaybackCommand.play(),
            CastMessage.PlaybackCommand.pause(),
            CastMessage.PlaybackCommand.next(),
            CastMessage.PlaybackCommand.prev(),
            CastMessage.PlaybackCommand.seekMs(12_345L),
            CastMessage.PlaybackCommand.jumpToIndex(4),
            CastMessage.PlaybackCommand.spotlightTile("img_2"),
            CastMessage.PlaybackCommand.clearSpotlight(),
            CastMessage.PlaybackCommand.zoomPanTransform(zoomScale = 2.0f, panOffsetX = 0.1f, panOffsetY = -0.2f),
            CastMessage.PlaybackCommand.rotate90(90),
            CastMessage.PlaybackCommand.updateConfig(SlideshowConfig.fromPreset(MoodPreset.DYNAMIC)),
            CastMessage.PlaybackCommand.stopSession()
        )
        assertEquals(PlaybackAction.entries.toSet(), commands.map { it.action }.toSet())
        commands.forEach { cmd ->
            roundTrip(cmd, "playback_command")
        }
    }

    @Test
    fun `tv playback state round trips across buffer states`() {
        BufferState.entries.forEachIndexed { idx, state ->
            val msg = CastMessage.TvPlaybackState(
                currentSlideIndex = idx,
                totalSlides = 10,
                isPlaying = state != BufferState.PREBUFFERING,
                positionMs = idx * 1000L,
                durationMs = 12_000L,
                bufferState = state,
                bufferPercent = if (state == BufferState.PREBUFFERING) 64 else 100,
                measuredLanMbps = 78.5f,
                cacheUsedMb = 240L,
                activeSpotlightTileId = if (idx == 1) "img_1" else null,
                activePreset = MoodPreset.CINEMA
            )
            roundTrip(msg, "tv_playback_state")
        }
    }

    @Test
    fun `ping pong and protocol error round trip`() {
        roundTrip(CastMessage.Ping(timestampMs = 1000L), "ping")
        roundTrip(CastMessage.Pong(timestampMs = 1005L), "pong")
        roundTrip(CastMessage.ProtocolError(code = "UNSUPPORTED_CODEC", message = "HDR10 fallback"), "protocol_error")
    }

    @Test
    fun `unknown json fields are ignored for forward compatibility`() {
        val raw = """
            {
              "type": "ping",
              "timestampMs": 4242,
              "futureField": "ignored"
            }
        """.trimIndent()
        val decoded = CastProtocolJson.decodeFromString<CastMessage>(raw)
        assertEquals(CastMessage.Ping(timestampMs = 4242L), decoded)
    }

    @Test
    fun `presets and custom edit behave deterministically`() {
        val cinema = SlideshowConfig.fromPreset(MoodPreset.CINEMA)
        assertEquals(8f, cinema.photoDurationSec)
        assertEquals(CollageFrameStyle.BORDERLESS, cinema.collageFrameStyle)
        assertEquals(TransitionMode.CROSSFADE, cinema.transitionMode)

        val album = SlideshowConfig.fromPreset(MoodPreset.ALBUM)
        assertEquals(5f, album.photoDurationSec)
        assertEquals(CollageFrameStyle.SCRAPBOOK, album.collageFrameStyle)
        assertEquals(TransitionMode.RANDOM, album.transitionMode)

        val dynamic = SlideshowConfig.fromPreset(MoodPreset.DYNAMIC)
        assertEquals(4f, dynamic.photoDurationSec)
        assertEquals(CollageFrameStyle.CLEAN, dynamic.collageFrameStyle)
        assertEquals(TransitionSpeed.FAST, dynamic.transitionSpeed)

        val edited = cinema.asCustomEdit { copy(photoDurationSec = 12f, bufferPolicy = BufferPolicy.PREBUFFER_ALWAYS) }
        assertEquals(MoodPreset.CUSTOM, edited.preset)
        assertEquals(12f, edited.photoDurationSec)
        assertEquals(BufferPolicy.PREBUFFER_ALWAYS, edited.bufferPolicy)
        assertTrue(edited.autoScaleCollageDuration)
    }

    @Test
    fun `compiled slide json round trip`() {
        val items = listOf(
            MediaItemDto(
                id = "a",
                type = MediaType.IMAGE,
                fileName = "a.jpg",
                mimeType = "image/jpeg",
                width = 1080,
                height = 1920,
                streamPath = "/media/a",
                slotThumbPath = "/photo/a"
            ),
            MediaItemDto(
                id = "b",
                type = MediaType.IMAGE,
                fileName = "b.jpg",
                mimeType = "image/jpeg",
                width = 1080,
                height = 1920,
                streamPath = "/media/b",
                slotThumbPath = "/photo/b"
            )
        )
        val slides = CollageQueueCompiler.compile(items)
        val json = CastProtocolJson.encodeToString<List<CompiledSlide>>(slides)
        val decoded = CastProtocolJson.decodeFromString<List<CompiledSlide>>(json)
        assertEquals(slides, decoded)
    }
}
