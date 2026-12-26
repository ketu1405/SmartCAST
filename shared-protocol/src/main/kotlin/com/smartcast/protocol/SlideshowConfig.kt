package com.smartcast.protocol

import kotlinx.serialization.Serializable

@Serializable
enum class MoodPreset {
    CINEMA,
    ALBUM,
    DYNAMIC,
    CUSTOM
}

@Serializable
enum class CollageMode {
    AUTO,
    OFF
}

@Serializable
enum class CollageFrameStyle {
    CLEAN,
    SCRAPBOOK,
    BORDERLESS
}

@Serializable
enum class KenBurnsLevel {
    OFF,
    SUBTLE,
    CINEMATIC
}

@Serializable
enum class TransitionMode {
    RANDOM,
    CROSSFADE,
    CUSTOM
}

@Serializable
enum class TransitionType {
    CROSS_DISSOLVE,
    PARALLAX_SLIDE,
    ZOOM_THROUGH,
    BLUR_FADE,
    DIRECTIONAL_WIPE,
    POLAROID_CARD
}

@Serializable
enum class TransitionSpeed(val durationMs: Long) {
    FAST(400L),
    SMOOTH(750L),
    DREAMY(1200L)
}

@Serializable
enum class BufferPolicy {
    AUTO,
    PREBUFFER_ALWAYS
}

/**
 * Live-synced slideshow and buffering configuration shared across `:mobile` and `:tv`.
 * Every field can be mutated live over WebSocket without restarting playback.
 */
@Serializable
data class SlideshowConfig(
    val preset: MoodPreset = MoodPreset.CINEMA,
    val photoDurationSec: Float = 8f,
    val autoScaleCollageDuration: Boolean = true,
    val collageMode: CollageMode = CollageMode.AUTO,
    val collageFrameStyle: CollageFrameStyle = CollageFrameStyle.BORDERLESS,
    val kenBurnsLevel: KenBurnsLevel = KenBurnsLevel.CINEMATIC,
    val transitionMode: TransitionMode = TransitionMode.CROSSFADE,
    val enabledTransitions: Set<TransitionType> = setOf(TransitionType.CROSS_DISSOLVE),
    val transitionSpeed: TransitionSpeed = TransitionSpeed.SMOOTH,
    val bufferPolicy: BufferPolicy = BufferPolicy.AUTO,
    val backgroundMusicEnabled: Boolean = false
) {
    /** Returns a copy applying [transform] and automatically marking the preset as [MoodPreset.CUSTOM]. */
    fun asCustomEdit(transform: SlideshowConfig.() -> SlideshowConfig): SlideshowConfig =
        transform().copy(preset = MoodPreset.CUSTOM)

    companion object {
        fun fromPreset(preset: MoodPreset): SlideshowConfig = when (preset) {
            MoodPreset.CINEMA -> SlideshowConfig(
                preset = MoodPreset.CINEMA,
                photoDurationSec = 8f,
                autoScaleCollageDuration = true,
                collageMode = CollageMode.AUTO,
                collageFrameStyle = CollageFrameStyle.BORDERLESS,
                kenBurnsLevel = KenBurnsLevel.CINEMATIC,
                transitionMode = TransitionMode.CROSSFADE,
                enabledTransitions = setOf(TransitionType.CROSS_DISSOLVE),
                transitionSpeed = TransitionSpeed.DREAMY,
                bufferPolicy = BufferPolicy.AUTO,
                backgroundMusicEnabled = false
            )

            MoodPreset.ALBUM -> SlideshowConfig(
                preset = MoodPreset.ALBUM,
                photoDurationSec = 5f,
                autoScaleCollageDuration = true,
                collageMode = CollageMode.AUTO,
                collageFrameStyle = CollageFrameStyle.SCRAPBOOK,
                kenBurnsLevel = KenBurnsLevel.SUBTLE,
                transitionMode = TransitionMode.RANDOM,
                enabledTransitions = TransitionType.entries.toSet(),
                transitionSpeed = TransitionSpeed.SMOOTH,
                bufferPolicy = BufferPolicy.AUTO,
                backgroundMusicEnabled = false
            )

            MoodPreset.DYNAMIC -> SlideshowConfig(
                preset = MoodPreset.DYNAMIC,
                photoDurationSec = 4f,
                autoScaleCollageDuration = true,
                collageMode = CollageMode.AUTO,
                collageFrameStyle = CollageFrameStyle.CLEAN,
                kenBurnsLevel = KenBurnsLevel.CINEMATIC,
                transitionMode = TransitionMode.RANDOM,
                enabledTransitions = TransitionType.entries.toSet(),
                transitionSpeed = TransitionSpeed.FAST,
                bufferPolicy = BufferPolicy.AUTO,
                backgroundMusicEnabled = false
            )

            MoodPreset.CUSTOM -> SlideshowConfig(preset = MoodPreset.CUSTOM)
        }
    }
}
