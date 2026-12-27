@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.smartcast.tv.viewmodel

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.smartcast.protocol.BufferState
import com.smartcast.protocol.CastMessage
import com.smartcast.protocol.MediaItemDto
import com.smartcast.protocol.PlaybackAction
import com.smartcast.protocol.SlideshowConfig
import com.smartcast.protocol.collage.CollageQueueCompiler
import com.smartcast.protocol.collage.CompiledSlide
import com.smartcast.protocol.collage.SlideLayout
import com.smartcast.tv.data.TvPreferencesStore
import com.smartcast.tv.network.TvCapabilityProbe
import com.smartcast.tv.network.TvControlServer
import com.smartcast.tv.network.TvNsdAdvertiser
import com.smartcast.tv.player.AdaptiveBufferManager
import com.smartcast.tv.player.AmbientAudioController
import com.smartcast.tv.player.BandwidthEstimator
import com.smartcast.tv.player.LookaheadPrefetcher
import com.smartcast.tv.player.RollingLruVideoCache
import com.smartcast.tv.renderer.ManualTransform
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class TvCastViewModel(application: Application) : AndroidViewModel(application) {

    private val prefsStore = TvPreferencesStore(application)
    private val capabilityProbe = TvCapabilityProbe(application)
    private val nsdAdvertiser = TvNsdAdvertiser(application)
    private val controlServer = TvControlServer(viewModelScope)
    private val bandwidthEstimator = BandwidthEstimator()
    private val videoCache = RollingLruVideoCache(application)
    private val bufferManager = AdaptiveBufferManager(application, videoCache, bandwidthEstimator)
    private val lookaheadPrefetcher = LookaheadPrefetcher(
        application,
        viewModelScope,
        bufferManager,
        bandwidthEstimator
    )
    private val ambientAudio = AmbientAudioController(application, viewModelScope)

    val exoPlayer: ExoPlayer = bufferManager.createExoPlayer()

    private val _uiState = MutableStateFlow(TvUiState())
    val uiState: StateFlow<TvUiState> = _uiState.asStateFlow()

    private var rawQueueItems: List<MediaItemDto> = emptyList()
    private var sessionId: String = ""
    private var preRolledVideoId: String? = null
    private var activeVideoId: String? = null

    private var slideshowTimerJob: Job? = null
    private var videoProgressJob: Job? = null
    private var activePreBufferJob: Job? = null
    private var hudAutoHideJob: Job? = null
    private var noticeJob: Job? = null
    private val failedSlideIndices = HashSet<Int>()

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    if (_uiState.value.isVideoLayerActive) {
                        lookaheadPrefetcher.suspendVideoPrefetch()
                    }
                }

                Player.STATE_READY -> {
                    if (_uiState.value.isVideoLayerActive) {
                        val dur = exoPlayer.duration.takeIf { it > 0L } ?: _uiState.value.durationMs
                        _uiState.update {
                            it.copy(
                                durationMs = dur,
                                bufferState = if (it.bufferState == BufferState.PREBUFFERING) BufferState.PREBUFFERING else BufferState.READY,
                                bufferPercent = if (it.bufferState == BufferState.PREBUFFERING) it.bufferPercent else 100
                            )
                        }
                        pushPlaybackState()
                    }
                }

                Player.STATE_ENDED -> {
                    if (_uiState.value.isVideoLayerActive) {
                        val finishedId = activeVideoId
                        if (finishedId != null) {
                            videoCache.onVideoWatched(finishedId)
                        }
                        handleAutoAdvanceAfterFinish()
                    }
                }

                Player.STATE_IDLE -> Unit
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.e(TAG, "ExoPlayer error: ${error.errorCodeName} - ${error.message}")
            val state = _uiState.value
            val failedIdx = state.currentSlideIndex
            failedSlideIndices.add(failedIdx)

            val caps = state.capabilities
            val humanMessage = if (error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED && caps != null) {
                "Video format exceeds TV decoder (${caps.maxVideoWidth}×${caps.maxVideoHeight})"
            } else {
                "Video playback error (${error.errorCodeName})"
            }

            viewModelScope.launch {
                controlServer.sendMessage(
                    CastMessage.ProtocolError(
                        code = error.errorCodeName,
                        message = error.message ?: humanMessage
                    )
                )
            }

            // Avoid infinite retry loops when the queue only has 1 slide or all slides failed
            if (state.slides.size <= 1 || failedSlideIndices.size >= state.slides.size) {
                showNotice(humanMessage)
                videoProgressJob?.cancel()
                exoPlayer.stop()
                _uiState.update {
                    it.copy(
                        isPlaying = false,
                        bufferState = BufferState.READY,
                        bufferPercent = 100
                    )
                }
                pushPlaybackState()
                return
            }

            showNotice("$humanMessage — skipping")
            val nextValid = (1..state.slides.size)
                .map { offset -> (failedIdx + offset) % state.slides.size }
                .firstOrNull { it !in failedSlideIndices }
            if (nextValid != null) {
                presentSlideAt(nextValid)
            }
        }
    }

    init {
        exoPlayer.addListener(playerListener)
        startServerAndObserve()
    }

    private fun startServerAndObserve() {
        // Observe bandwidth updates
        viewModelScope.launch {
            bandwidthEstimator.measuredLanBps.collect { bps ->
                _uiState.update { it.copy(measuredLanMbps = bps / 1_000_000f) }
            }
        }
        // Observe cache stats
        viewModelScope.launch {
            videoCache.cacheUsedMb.collect { used ->
                _uiState.update { it.copy(cacheUsedMb = used) }
            }
        }
        viewModelScope.launch {
            videoCache.cacheCapMb.collect { cap ->
                _uiState.update { it.copy(cacheCapMb = cap) }
            }
        }
        viewModelScope.launch {
            videoCache.lowStorageWarning.collect { low ->
                _uiState.update { it.copy(lowStorageWarning = low) }
            }
        }
        // Observe WebSocket connection state
        viewModelScope.launch {
            controlServer.isClientConnected.collect { connected ->
                _uiState.update { it.copy(isClientConnected = connected) }
                if (connected) {
                    pushPlaybackState()
                }
            }
        }
        // Handle 60s grace expiry after disconnect
        viewModelScope.launch {
            controlServer.onGraceWindowExpired.collect {
                Log.i(TAG, "Reconnect grace window expired — ending session and purging cache")
                stopSessionInternal()
            }
        }
        // Handle incoming CastMessage frames
        viewModelScope.launch {
            controlServer.incomingMessages.collect { msg ->
                handleIncomingMessage(msg)
            }
        }
        // Periodic Wi-Fi network badge refresh while idle
        viewModelScope.launch {
            while (true) {
                val net = capabilityProbe.readNetworkInfo()
                _uiState.update { it.copy(networkInfo = net) }
                delay(10_000L)
            }
        }
        // Initialize prefs, start Ktor WS server & NSD advertisement
        viewModelScope.launch {
            val deviceId = prefsStore.ensureDeviceId()
            val initialPrefs = prefsStore.preferencesFlow.first()
            videoCache.configureCapOverride(initialPrefs.cacheCapMbOverride)
            ambientAudio.setEnabled(initialPrefs.ambientAudioEnabled)

            val caps = capabilityProbe.probeCapabilities(
                deviceId = deviceId,
                tvName = initialPrefs.tvName,
                cacheCapMbOverride = initialPrefs.cacheCapMbOverride
            )
            val port = controlServer.start()
            _uiState.update {
                it.copy(
                    deviceId = deviceId,
                    tvName = initialPrefs.tvName,
                    nsdPort = port,
                    capabilities = caps,
                    cacheCapOverrideMb = initialPrefs.cacheCapMbOverride,
                    overscanSafeEnabled = initialPrefs.overscanSafeEnabled,
                    ambientAudioEnabled = initialPrefs.ambientAudioEnabled,
                    networkInfo = capabilityProbe.readNetworkInfo()
                )
            }
            nsdAdvertiser.startAdvertising(port, initialPrefs.tvName, caps)

            // Keep reacting to live TV preference changes
            prefsStore.preferencesFlow.collect { prefs ->
                val prevName = _uiState.value.tvName
                val prevCap = _uiState.value.cacheCapOverrideMb
                if (prefs.cacheCapMbOverride != prevCap) {
                    videoCache.configureCapOverride(prefs.cacheCapMbOverride)
                }
                ambientAudio.setEnabled(prefs.ambientAudioEnabled)
                _uiState.update {
                    it.copy(
                        tvName = prefs.tvName,
                        cacheCapOverrideMb = prefs.cacheCapMbOverride,
                        overscanSafeEnabled = prefs.overscanSafeEnabled,
                        ambientAudioEnabled = prefs.ambientAudioEnabled
                    )
                }
                if (prefs.tvName != prevName && port > 0) {
                    val refreshedCaps = capabilityProbe.probeCapabilities(
                        deviceId = deviceId,
                        tvName = prefs.tvName,
                        cacheCapMbOverride = prefs.cacheCapMbOverride
                    )
                    _uiState.update { it.copy(capabilities = refreshedCaps) }
                    nsdAdvertiser.updateAdvertisement(port, prefs.tvName, refreshedCaps)
                }
            }
        }
    }

    private suspend fun handleIncomingMessage(message: CastMessage) {
        when (message) {
            is CastMessage.HelloHandshake -> {
                sessionId = message.sessionId
                val state = _uiState.value
                val caps = capabilityProbe.probeCapabilities(
                    deviceId = state.deviceId,
                    tvName = state.tvName,
                    cacheCapMbOverride = state.cacheCapOverrideMb
                )
                _uiState.update {
                    it.copy(
                        capabilities = caps,
                        mediaBaseUrl = message.mediaBaseUrl,
                        sessionToken = message.sessionToken,
                        senderName = message.senderName
                    )
                }
                controlServer.sendMessage(caps)
                pushPlaybackState()
                // Run real LAN throughput probe right after handshake
                viewModelScope.launch {
                    bandwidthEstimator.runBenchmark(message.mediaBaseUrl, message.sessionToken)
                    pushPlaybackState()
                }
            }

            is CastMessage.QueueManifest -> {
                sessionId = message.sessionId
                rawQueueItems = message.items
                failedSlideIndices.clear()
                val compiled = CollageQueueCompiler.compile(rawQueueItems, message.config)
                val startIdx = message.startSlideIndex.coerceIn(0, (compiled.size - 1).coerceAtLeast(0))
                _uiState.update {
                    it.copy(
                        screenMode = if (compiled.isNotEmpty()) TvScreenMode.PLAYBACK else TvScreenMode.AMBIENT_IDLE,
                        config = message.config,
                        slides = compiled,
                        currentSlideIndex = startIdx,
                        isPlaying = compiled.isNotEmpty(),
                        activeSpotlightTileId = null,
                        manualTransform = ManualTransform(),
                        isSettingsOpen = false
                    )
                }
                if (compiled.isNotEmpty()) {
                    presentSlideAt(startIdx)
                }
                pushPlaybackState()
            }

            is CastMessage.PlaybackCommand -> handlePlaybackCommand(message)

            is CastMessage.DeviceCapabilities,
            is CastMessage.TvPlaybackState,
            is CastMessage.Ping,
            is CastMessage.Pong,
            is CastMessage.ProtocolError -> Unit
        }
    }

    private fun handlePlaybackCommand(cmd: CastMessage.PlaybackCommand) {
        when (cmd.action) {
            PlaybackAction.PLAY -> setPlaying(true)
            PlaybackAction.PAUSE -> setPlaying(false)
            PlaybackAction.NEXT -> advanceSlide(forward = true)
            PlaybackAction.PREV -> advanceSlide(forward = false)
            PlaybackAction.SEEK_MS -> {
                val target = (cmd.seekPositionMs ?: 0L).coerceAtLeast(0L)
                if (_uiState.value.isVideoLayerActive) {
                    exoPlayer.seekTo(target)
                }
                _uiState.update { it.copy(positionMs = target) }
                pushPlaybackState()
            }

            PlaybackAction.JUMP_TO_INDEX -> {
                val slides = _uiState.value.slides
                if (slides.isNotEmpty()) {
                    val idx = (cmd.targetSlideIndex ?: 0).coerceIn(0, slides.lastIndex)
                    presentSlideAt(idx)
                }
            }

            PlaybackAction.SPOTLIGHT_TILE -> {
                val id = cmd.tileId
                if (!id.isNullOrBlank()) {
                    _uiState.update {
                        it.copy(
                            activeSpotlightTileId = id,
                            manualTransform = ManualTransform()
                        )
                    }
                    pushPlaybackState()
                }
            }

            PlaybackAction.CLEAR_SPOTLIGHT -> {
                _uiState.update {
                    it.copy(
                        activeSpotlightTileId = null,
                        manualTransform = ManualTransform()
                    )
                }
                pushPlaybackState()
            }

            PlaybackAction.ZOOM_PAN_TRANSFORM -> {
                _uiState.update {
                    it.copy(
                        manualTransform = it.manualTransform.copy(
                            zoomScale = (cmd.zoomScale ?: it.manualTransform.zoomScale).coerceIn(1f, 5f),
                            panOffsetX = (cmd.panOffsetX ?: it.manualTransform.panOffsetX).coerceIn(-1f, 1f),
                            panOffsetY = (cmd.panOffsetY ?: it.manualTransform.panOffsetY).coerceIn(-1f, 1f)
                        )
                    )
                }
            }

            PlaybackAction.ROTATE_90 -> {
                val delta = cmd.rotationDeltaDegrees ?: 90
                _uiState.update {
                    it.copy(
                        manualTransform = it.manualTransform.copy(
                            rotationDegrees = (it.manualTransform.rotationDegrees + delta) % 360
                        )
                    )
                }
            }

            PlaybackAction.UPDATE_CONFIG -> {
                cmd.config?.let { applyLiveConfigUpdate(it) }
            }

            PlaybackAction.STOP_SESSION -> stopSessionInternal()
        }
    }

    /**
     * Applies live [SlideshowConfig] changes with zero playback restart. If grouping
     * rules change, recompiles slides and anchors back to the currently visible item.
     */
    private fun applyLiveConfigUpdate(newConfig: SlideshowConfig) {
        val currentState = _uiState.value
        val needsRecompile = newConfig.collageMode != currentState.config.collageMode ||
            newConfig.photoDurationSec != currentState.config.photoDurationSec ||
            newConfig.autoScaleCollageDuration != currentState.config.autoScaleCollageDuration

        val prevAnchorId = currentState.activeSlide?.tiles?.firstOrNull()?.item?.id
        val updatedSlides = if (needsRecompile && rawQueueItems.isNotEmpty()) {
            CollageQueueCompiler.compile(rawQueueItems, newConfig)
        } else {
            currentState.slides
        }
        val newIndex = if (prevAnchorId != null && updatedSlides.isNotEmpty()) {
            updatedSlides.indexOfFirst { s -> s.tiles.any { it.item.id == prevAnchorId } }
                .takeIf { it >= 0 } ?: currentState.currentSlideIndex.coerceIn(0, updatedSlides.lastIndex)
        } else {
            currentState.currentSlideIndex.coerceIn(0, (updatedSlides.size - 1).coerceAtLeast(0))
        }

        val updatedDuration = updatedSlides.getOrNull(newIndex)?.durationMs ?: currentState.durationMs
        _uiState.update {
            it.copy(
                config = newConfig,
                slides = updatedSlides,
                currentSlideIndex = newIndex,
                durationMs = if (it.isVideoLayerActive) it.durationMs else updatedDuration,
                ambientAudioEnabled = if (newConfig.backgroundMusicEnabled) true else it.ambientAudioEnabled
            )
        }
        if (newConfig.backgroundMusicEnabled != currentState.config.backgroundMusicEnabled) {
            ambientAudio.setEnabled(newConfig.backgroundMusicEnabled)
        }
        pushPlaybackState()
    }

    private fun presentSlideAt(index: Int) {
        val state = _uiState.value
        val slides = state.slides
        val slide = slides.getOrNull(index) ?: return

        slideshowTimerJob?.cancel()
        videoProgressJob?.cancel()
        activePreBufferJob?.cancel()

        val prevVideoId = activeVideoId
        val nextIsVideo = slide.layout == SlideLayout.SINGLE_VIDEO
        if (!nextIsVideo && prevVideoId != null) {
            videoCache.onVideoWatched(prevVideoId)
            activeVideoId = null
        }

        _uiState.update {
            it.copy(
                screenMode = TvScreenMode.PLAYBACK,
                currentSlideIndex = index,
                positionMs = 0L,
                durationMs = slide.durationMs,
                activeSpotlightTileId = null,
                manualTransform = ManualTransform(),
                isVideoLayerActive = nextIsVideo,
                bufferState = if (nextIsVideo) BufferState.STREAMING else BufferState.READY,
                bufferPercent = 100
            )
        }

        val caps = state.capabilities
        lookaheadPrefetcher.updateLookahead(
            slides = slides,
            currentIndex = index,
            mediaBaseUrl = state.mediaBaseUrl,
            sessionToken = state.sessionToken,
            screenWidth = caps?.screenWidth ?: 1920,
            screenHeight = caps?.screenHeight ?: 1080,
            config = state.config
        )

        if (nextIsVideo) {
            ambientAudio.setDuckedForVideo(true)
            startVideoSlide(slide)
        } else {
            ambientAudio.setDuckedForVideo(false)
            if (exoPlayer.isPlaying) exoPlayer.pause()
            startPhotoSlideTimer(slide, index)
        }
        pushPlaybackState()
    }

    private fun startPhotoSlideTimer(slide: CompiledSlide, slideIndex: Int) {
        val nextSlide = _uiState.value.slides.getOrNull(slideIndex + 1)
        var didPreRoll = false

        slideshowTimerJob = viewModelScope.launch {
            var elapsed = _uiState.value.positionMs.coerceIn(0L, slide.durationMs)
            val tickMs = 100L
            while (elapsed < slide.durationMs) {
                delay(tickMs)
                val s = _uiState.value
                if (!s.isPlaying || s.activeSpotlightTileId != null || s.isSettingsOpen) {
                    continue
                }
                elapsed += tickMs
                _uiState.update { it.copy(positionMs = elapsed.coerceAtMost(slide.durationMs)) }

                // Pre-roll hidden ExoPlayer ~1s before photo slide finishes into next video
                val remaining = slide.durationMs - elapsed
                if (!didPreRoll && remaining <= VIDEO_PREROLL_LEAD_MS && nextSlide?.layout == SlideLayout.SINGLE_VIDEO) {
                    didPreRoll = true
                    preRollVideo(nextSlide)
                }
            }
            if (_uiState.value.isPlaying && _uiState.value.currentSlideIndex == slideIndex) {
                handleAutoAdvanceAfterFinish()
            }
        }
    }

    private fun preRollVideo(videoSlide: CompiledSlide) {
        val item = videoSlide.tiles.firstOrNull()?.item ?: return
        val state = _uiState.value
        if (state.mediaBaseUrl.isBlank()) return
        if (preRolledVideoId == item.id) return

        preRolledVideoId = item.id
        val url = "${state.mediaBaseUrl.trimEnd('/')}${item.streamPath}"
        val source = ProgressiveMediaSource.Factory(
            bufferManager.buildDataSourceFactory(state.sessionToken)
        ).createMediaSource(
            MediaItem.Builder()
                .setUri(Uri.parse(url))
                .setCustomCacheKey(item.id)
                .build()
        )
        exoPlayer.setMediaSource(source)
        exoPlayer.playWhenReady = false
        exoPlayer.prepare()
    }

    private fun startVideoSlide(slide: CompiledSlide) {
        val item = slide.tiles.firstOrNull()?.item ?: return
        val state = _uiState.value
        if (state.mediaBaseUrl.isBlank()) return

        activeVideoId = item.id
        val url = "${state.mediaBaseUrl.trimEnd('/')}${item.streamPath}"
        val needsPreBuffer = bufferManager.shouldUsePreBuffer(
            item = item,
            config = state.config,
            measuredLanBps = bandwidthEstimator.measuredLanBps.value
        )

        if (needsPreBuffer) {
            val targetBytes = bufferManager.calculateTargetPreBufferBytes(
                item = item,
                measuredLanBps = bandwidthEstimator.measuredLanBps.value
            )
            if (targetBytes > 0L && videoCache.getCachedBytes(item.id) < targetBytes) {
                _uiState.update {
                    it.copy(bufferState = BufferState.PREBUFFERING, bufferPercent = 0)
                }
                pushPlaybackState()
                activePreBufferJob = viewModelScope.launch {
                    val ready = bufferManager.preBufferVideo(
                        url = url,
                        cacheKey = item.id,
                        targetBytes = targetBytes,
                        sessionToken = state.sessionToken,
                        onProgress = { pct, _ ->
                            _uiState.update {
                                it.copy(bufferState = BufferState.PREBUFFERING, bufferPercent = pct)
                            }
                            viewModelScope.launch { pushPlaybackState() }
                        }
                    )
                    if (activeVideoId == item.id && ready) {
                        beginExoPlayback(item, url)
                    } else if (activeVideoId == item.id) {
                        beginExoPlayback(item, url)
                    }
                }
                return
            }
        }

        beginExoPlayback(item, url)
    }

    private fun beginExoPlayback(item: MediaItemDto, url: String) {
        if (preRolledVideoId != item.id) {
            val source = ProgressiveMediaSource.Factory(
                bufferManager.buildDataSourceFactory(_uiState.value.sessionToken)
            ).createMediaSource(
                MediaItem.Builder()
                    .setUri(Uri.parse(url))
                    .setCustomCacheKey(item.id)
                    .build()
            )
            exoPlayer.setMediaSource(source)
            exoPlayer.prepare()
        }
        preRolledVideoId = null
        exoPlayer.playWhenReady = _uiState.value.isPlaying
        _uiState.update {
            it.copy(bufferState = BufferState.STREAMING, bufferPercent = 100)
        }
        pushPlaybackState()

        videoProgressJob?.cancel()
        videoProgressJob = viewModelScope.launch {
            while (_uiState.value.isVideoLayerActive && activeVideoId == item.id) {
                val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                val dur = exoPlayer.duration.takeIf { it > 0L } ?: _uiState.value.durationMs
                _uiState.update {
                    it.copy(
                        positionMs = pos,
                        durationMs = dur,
                        isPlaying = exoPlayer.playWhenReady
                    )
                }
                pushPlaybackState()
                delay(500L)
            }
        }
    }

    private fun handleAutoAdvanceAfterFinish() {
        val state = _uiState.value
        val slides = state.slides
        if (slides.isEmpty()) return
        if (state.currentSlideIndex + 1 < slides.size) {
            presentSlideAt(state.currentSlideIndex + 1)
        } else {
            // Queue complete — stop cleanly at the final slide until user replays
            slideshowTimerJob?.cancel()
            videoProgressJob?.cancel()
            _uiState.update {
                it.copy(
                    isPlaying = false,
                    positionMs = it.durationMs,
                    bufferState = BufferState.READY
                )
            }
            showNotice("Playback finished")
            pushPlaybackState()
        }
    }

    fun setPlaying(playing: Boolean) {
        val state = _uiState.value
        val isAtQueueEnd = playing &&
            state.slides.isNotEmpty() &&
            state.currentSlideIndex == state.slides.lastIndex &&
            state.durationMs > 0L &&
            state.positionMs >= state.durationMs - 250L
        if (isAtQueueEnd) {
            presentSlideAt(0)
            return
        }
        _uiState.update { it.copy(isPlaying = playing) }
        if (_uiState.value.isVideoLayerActive) {
            exoPlayer.playWhenReady = playing
        }
        pushPlaybackState()
    }

    fun togglePlayPause() {
        setPlaying(!_uiState.value.isPlaying)
        wakeHud()
    }

    fun advanceSlide(forward: Boolean) {
        val slides = _uiState.value.slides
        if (slides.isEmpty()) return
        val current = _uiState.value.currentSlideIndex
        val next = if (forward) {
            if (current + 1 < slides.size) current + 1 else 0
        } else {
            if (current - 1 >= 0) current - 1 else slides.lastIndex
        }
        presentSlideAt(next)
    }

    fun toggleSpotlightNextTile() {
        val slide = _uiState.value.activeSlide ?: return
        if (slide.tiles.size < 2) return
        val activeId = _uiState.value.activeSpotlightTileId
        val nextId = if (activeId == null) {
            slide.tiles.first().item.id
        } else {
            val idx = slide.tiles.indexOfFirst { it.item.id == activeId }
            if (idx == -1 || idx + 1 >= slide.tiles.size) null else slide.tiles[idx + 1].item.id
        }
        _uiState.update { it.copy(activeSpotlightTileId = nextId, manualTransform = ManualTransform()) }
        wakeHud()
        pushPlaybackState()
    }

    fun stopSessionInternal() {
        slideshowTimerJob?.cancel()
        videoProgressJob?.cancel()
        activePreBufferJob?.cancel()
        lookaheadPrefetcher.cancelAll()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        ambientAudio.setDuckedForVideo(false)
        preRolledVideoId = null
        activeVideoId = null
        rawQueueItems = emptyList()
        videoCache.purgeAll()

        _uiState.update {
            it.copy(
                screenMode = TvScreenMode.AMBIENT_IDLE,
                slides = emptyList(),
                currentSlideIndex = 0,
                isPlaying = false,
                positionMs = 0L,
                durationMs = 0L,
                bufferState = BufferState.READY,
                bufferPercent = 100,
                activeSpotlightTileId = null,
                manualTransform = ManualTransform(),
                isHudVisible = false,
                isVideoLayerActive = false
            )
        }
    }

    // --- D-Pad / TV Settings Actions ---

    fun wakeHud() {
        if (_uiState.value.screenMode != TvScreenMode.PLAYBACK) return
        _uiState.update { it.copy(isHudVisible = true) }
        hudAutoHideJob?.cancel()
        hudAutoHideJob = viewModelScope.launch {
            delay(HUD_AUTO_HIDE_MS)
            if (!_uiState.value.isSettingsOpen && _uiState.value.isPlaying) {
                _uiState.update { it.copy(isHudVisible = false) }
            }
        }
    }

    fun hideHud() {
        hudAutoHideJob?.cancel()
        _uiState.update { it.copy(isHudVisible = false) }
    }

    fun toggleSettings() {
        val open = !_uiState.value.isSettingsOpen
        _uiState.update { it.copy(isSettingsOpen = open) }
        if (open) {
            hudAutoHideJob?.cancel()
            videoCache.refreshUsage()
        } else if (_uiState.value.screenMode == TvScreenMode.PLAYBACK) {
            wakeHud()
        }
    }

    fun closeSettings() {
        _uiState.update { it.copy(isSettingsOpen = false) }
    }

    fun renameTv(newName: String) {
        viewModelScope.launch {
            prefsStore.setTvName(newName)
            showNotice("Renamed to ${newName.trim().take(36)}")
        }
    }

    fun setCacheCapMb(capMb: Int) {
        viewModelScope.launch {
            prefsStore.setCacheCapMbOverride(capMb)
            videoCache.configureCapOverride(capMb)
        }
    }

    fun clearCacheNow() {
        videoCache.purgeAll()
        showNotice("Temporary cache cleared")
        pushPlaybackState()
    }

    fun toggleOverscanSafe() {
        viewModelScope.launch {
            prefsStore.setOverscanSafeEnabled(!_uiState.value.overscanSafeEnabled)
        }
    }

    fun toggleAmbientAudio() {
        viewModelScope.launch {
            prefsStore.setAmbientAudioEnabled(!_uiState.value.ambientAudioEnabled)
        }
    }

    fun open4kTest() {
        _uiState.update {
            it.copy(
                screenMode = TvScreenMode.DIAGNOSTIC_4K_TEST,
                isSettingsOpen = false,
                isHudVisible = false
            )
        }
    }

    fun close4kTest() {
        _uiState.update {
            it.copy(
                screenMode = if (it.slides.isNotEmpty()) TvScreenMode.PLAYBACK else TvScreenMode.AMBIENT_IDLE
            )
        }
    }

    fun handleBackPress(): Boolean {
        val s = _uiState.value
        return when {
            s.activeSpotlightTileId != null -> {
                _uiState.update { it.copy(activeSpotlightTileId = null, manualTransform = ManualTransform()) }
                pushPlaybackState()
                true
            }
            s.isSettingsOpen -> {
                closeSettings()
                true
            }
            s.screenMode == TvScreenMode.DIAGNOSTIC_4K_TEST -> {
                close4kTest()
                true
            }
            s.isHudVisible -> {
                hideHud()
                true
            }
            else -> false
        }
    }

    private fun pushPlaybackState() {
        val s = _uiState.value
        val msg = CastMessage.TvPlaybackState(
            currentSlideIndex = s.currentSlideIndex,
            totalSlides = s.slides.size,
            isPlaying = s.isPlaying,
            positionMs = s.positionMs,
            durationMs = s.durationMs,
            bufferState = s.bufferState,
            bufferPercent = s.bufferPercent,
            measuredLanMbps = s.measuredLanMbps,
            cacheUsedMb = s.cacheUsedMb,
            activeSpotlightTileId = s.activeSpotlightTileId,
            activePreset = s.config.preset
        )
        viewModelScope.launch {
            controlServer.sendMessage(msg)
        }
    }

    private fun showNotice(text: String) {
        noticeJob?.cancel()
        _uiState.update { it.copy(statusNotice = text) }
        noticeJob = viewModelScope.launch {
            delay(3_000L)
            _uiState.update { it.copy(statusNotice = null) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        slideshowTimerJob?.cancel()
        videoProgressJob?.cancel()
        activePreBufferJob?.cancel()
        hudAutoHideJob?.cancel()
        lookaheadPrefetcher.cancelAll()
        nsdAdvertiser.stopAdvertising()
        controlServer.stop()
        bandwidthEstimator.close()
        ambientAudio.release()
        exoPlayer.removeListener(playerListener)
        exoPlayer.release()
        videoCache.purgeAll()
        videoCache.release()
    }

    private companion object {
        const val TAG = "TvCastViewModel"
        const val VIDEO_PREROLL_LEAD_MS = 1_100L
        const val HUD_AUTO_HIDE_MS = 4_000L
    }
}
