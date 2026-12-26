package com.smartcast.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class MediaType {
    IMAGE,
    VIDEO
}

@Serializable
enum class PlaybackAction {
    PLAY,
    PAUSE,
    NEXT,
    PREV,
    SEEK_MS,
    JUMP_TO_INDEX,
    SPOTLIGHT_TILE,
    CLEAR_SPOTLIGHT,
    ZOOM_PAN_TRANSFORM,
    ROTATE_90,
    UPDATE_CONFIG,
    STOP_SESSION
}

@Serializable
enum class BufferState {
    READY,
    PREBUFFERING,
    STREAMING
}

/**
 * Metadata DTO representing a single image or video in the cast queue.
 * `width` and `height` are expected to be EXIF/rotation-normalized display dimensions.
 */
@Serializable
data class MediaItemDto(
    val id: String,
    val type: MediaType,
    val fileName: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val durationMs: Long? = null,
    val bitrateBps: Long? = null,
    val dateTakenEpochMs: Long = 0L,
    val focalPointX: Float = DEFAULT_FOCAL_X,
    val focalPointY: Float = DEFAULT_FOCAL_Y,
    val streamPath: String,
    val slotThumbPath: String,
    val fileSizeBytes: Long = 0L,
    val rotationDegrees: Int = 0
) {
    /** Display aspect ratio (`width / height`). Returns `1f` when dimensions are invalid. */
    val aspectRatio: Float
        get() = if (width > 0 && height > 0) width.toFloat() / height.toFloat() else 1f

    /** True for image items whose normalized aspect ratio is portrait (`< 0.95`). */
    val isPortraitPhoto: Boolean
        get() = type == MediaType.IMAGE && aspectRatio < PORTRAIT_ASPECT_THRESHOLD

    companion object {
        const val DEFAULT_FOCAL_X = 0.50f
        const val DEFAULT_FOCAL_Y = 0.38f
        const val PORTRAIT_ASPECT_THRESHOLD = 0.95f
    }
}

/**
 * Root polymorphic envelope for all bidirectional WebSocket messages between `:mobile` and `:tv`.
 * Discriminated by the JSON `"type"` field via [ProtocolConstants.CastProtocolJson].
 */
@Serializable
sealed interface CastMessage {

    @Serializable
    @SerialName("hello_handshake")
    data class HelloHandshake(
        val protocolVersion: Int = ProtocolConstants.PROTOCOL_VERSION,
        val sessionId: String,
        val sessionToken: String,
        val mediaBaseUrl: String,
        val senderName: String
    ) : CastMessage

    @Serializable
    @SerialName("device_capabilities")
    data class DeviceCapabilities(
        val deviceId: String = "",
        val deviceName: String = "SmartCAST TV",
        val model: String = "",
        val sdkInt: Int = 28,
        val screenWidth: Int,
        val screenHeight: Int,
        val refreshRateHz: Float = 60f,
        val supportedCodecs: List<String>,
        val maxVideoWidth: Int,
        val maxVideoHeight: Int,
        val maxVideoFrameRate: Int = 60,
        val hdrSupported: Boolean,
        val freeStorageMb: Long,
        val cacheCapMb: Long = 0L,
        val wifiBand: String = "Unknown",
        val wifiLinkSpeedMbps: Int
    ) : CastMessage

    @Serializable
    @SerialName("queue_manifest")
    data class QueueManifest(
        val sessionId: String,
        val items: List<MediaItemDto>,
        val startSlideIndex: Int = 0,
        val config: SlideshowConfig = SlideshowConfig.fromPreset(MoodPreset.CINEMA)
    ) : CastMessage

    @Serializable
    @SerialName("playback_command")
    data class PlaybackCommand(
        val action: PlaybackAction,
        val seekPositionMs: Long? = null,
        val targetSlideIndex: Int? = null,
        val tileId: String? = null,
        val zoomScale: Float? = null,
        val panOffsetX: Float? = null,
        val panOffsetY: Float? = null,
        val rotationDeltaDegrees: Int? = null,
        val config: SlideshowConfig? = null
    ) : CastMessage {
        companion object {
            fun play() = PlaybackCommand(action = PlaybackAction.PLAY)
            fun pause() = PlaybackCommand(action = PlaybackAction.PAUSE)
            fun next() = PlaybackCommand(action = PlaybackAction.NEXT)
            fun prev() = PlaybackCommand(action = PlaybackAction.PREV)
            fun seekMs(positionMs: Long) =
                PlaybackCommand(action = PlaybackAction.SEEK_MS, seekPositionMs = positionMs)

            fun jumpToIndex(slideIndex: Int) =
                PlaybackCommand(action = PlaybackAction.JUMP_TO_INDEX, targetSlideIndex = slideIndex)

            fun spotlightTile(tileId: String) =
                PlaybackCommand(action = PlaybackAction.SPOTLIGHT_TILE, tileId = tileId)

            fun clearSpotlight() = PlaybackCommand(action = PlaybackAction.CLEAR_SPOTLIGHT)

            fun zoomPanTransform(zoomScale: Float, panOffsetX: Float, panOffsetY: Float) =
                PlaybackCommand(
                    action = PlaybackAction.ZOOM_PAN_TRANSFORM,
                    zoomScale = zoomScale,
                    panOffsetX = panOffsetX,
                    panOffsetY = panOffsetY
                )

            fun rotate90(deltaDegrees: Int = 90) =
                PlaybackCommand(action = PlaybackAction.ROTATE_90, rotationDeltaDegrees = deltaDegrees)

            fun updateConfig(config: SlideshowConfig) =
                PlaybackCommand(action = PlaybackAction.UPDATE_CONFIG, config = config)

            fun stopSession() = PlaybackCommand(action = PlaybackAction.STOP_SESSION)
        }
    }

    @Serializable
    @SerialName("tv_playback_state")
    data class TvPlaybackState(
        val currentSlideIndex: Int,
        val totalSlides: Int = 0,
        val isPlaying: Boolean,
        val positionMs: Long,
        val durationMs: Long,
        val bufferState: BufferState,
        val bufferPercent: Int,
        val measuredLanMbps: Float,
        val cacheUsedMb: Long,
        val activeSpotlightTileId: String? = null,
        val activePreset: MoodPreset = MoodPreset.CINEMA
    ) : CastMessage

    @Serializable
    @SerialName("ping")
    data class Ping(
        val timestampMs: Long
    ) : CastMessage

    @Serializable
    @SerialName("pong")
    data class Pong(
        val timestampMs: Long
    ) : CastMessage

    @Serializable
    @SerialName("protocol_error")
    data class ProtocolError(
        val code: String,
        val message: String
    ) : CastMessage
}
