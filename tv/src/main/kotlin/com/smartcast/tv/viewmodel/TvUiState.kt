package com.smartcast.tv.viewmodel

import com.smartcast.protocol.BufferState
import com.smartcast.protocol.CastMessage
import com.smartcast.protocol.MoodPreset
import com.smartcast.protocol.SlideshowConfig
import com.smartcast.protocol.collage.CompiledSlide
import com.smartcast.tv.network.TvNetworkInfo
import com.smartcast.tv.renderer.ManualTransform

enum class TvScreenMode {
    AMBIENT_IDLE,
    PLAYBACK,
    DIAGNOSTIC_4K_TEST
}

data class TvUiState(
    val screenMode: TvScreenMode = TvScreenMode.AMBIENT_IDLE,
    val tvName: String = "SmartCAST TV",
    val deviceId: String = "",
    val nsdPort: Int = 0,
    val isClientConnected: Boolean = false,
    val senderName: String = "",
    val networkInfo: TvNetworkInfo = TvNetworkInfo("Wi-Fi", 0, false, null),
    val capabilities: CastMessage.DeviceCapabilities? = null,
    val mediaBaseUrl: String = "",
    val sessionToken: String = "",
    val config: SlideshowConfig = SlideshowConfig.fromPreset(MoodPreset.CINEMA),
    val slides: List<CompiledSlide> = emptyList(),
    val currentSlideIndex: Int = 0,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferState: BufferState = BufferState.READY,
    val bufferPercent: Int = 100,
    val measuredLanMbps: Float = 50f,
    val cacheUsedMb: Long = 0L,
    val cacheCapMb: Long = 0L,
    val cacheCapOverrideMb: Int = 0,
    val lowStorageWarning: Boolean = false,
    val activeSpotlightTileId: String? = null,
    val manualTransform: ManualTransform = ManualTransform(),
    val isHudVisible: Boolean = false,
    val isSettingsOpen: Boolean = false,
    val overscanSafeEnabled: Boolean = true,
    val ambientAudioEnabled: Boolean = false,
    val isVideoLayerActive: Boolean = false,
    val statusNotice: String? = null
) {
    val activeSlide: CompiledSlide?
        get() = slides.getOrNull(currentSlideIndex)
}
