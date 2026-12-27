package com.smartcast.mobile.service

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import com.smartcast.mobile.cast.GoogleCastManager
import com.smartcast.mobile.data.MobilePreferencesStore
import com.smartcast.mobile.data.SavedTvTarget
import com.smartcast.mobile.data.toSavedTarget
import com.smartcast.mobile.discovery.DiscoveredTv
import com.smartcast.mobile.discovery.TvNsdDiscovery
import com.smartcast.mobile.discovery.TvProtocol
import com.smartcast.mobile.dlna.DlnaCastClient
import com.smartcast.mobile.dlna.DlnaVideoQuality
import com.smartcast.mobile.dlna.SsdpDiscovery
import com.smartcast.mobile.media.FaceFocalPointAnalyzer
import com.smartcast.mobile.media.LocalMediaEntry
import com.smartcast.mobile.media.MediaMetadataExtractor
import com.smartcast.mobile.media.SafFolderScanner
import com.smartcast.mobile.media.VideoTranscoder
import com.smartcast.mobile.server.MediaHttpServer
import com.smartcast.mobile.server.RegisteredMedia
import com.smartcast.protocol.BufferState
import com.smartcast.protocol.CastMessage
import com.smartcast.protocol.MediaType
import com.smartcast.protocol.MoodPreset
import com.smartcast.protocol.SlideshowConfig
import com.smartcast.protocol.collage.CollageQueueCompiler
import com.smartcast.protocol.collage.CompiledSlide
import com.smartcast.protocol.collage.SlideLayout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class MobileCastState(
    val discoveredTvs: List<DiscoveredTv> = emptyList(),
    val isSearching: Boolean = false,
    val lastTv: SavedTvTarget? = null,
    val autoCastLastTv: Boolean = false,
    val dlnaVideoQuality: DlnaVideoQuality = DlnaVideoQuality.AUTO,
    val autoRotatePortraitVideos: Boolean = false,
    val rotatedVideoIds: Set<String> = emptySet(),
    val activeProtocol: TvProtocol = TvProtocol.CINECAST_PRO,
    val connectedTvName: String? = null,
    val isConnected: Boolean = false,
    val isSessionActive: Boolean = false,
    val isScanningMedia: Boolean = false,
    val statusMessage: String? = null,
    val tvCapabilities: CastMessage.DeviceCapabilities? = null,
    val config: SlideshowConfig = SlideshowConfig.fromPreset(MoodPreset.CINEMA),
    val queueEntries: List<LocalMediaEntry> = emptyList(),
    val compiledSlides: List<CompiledSlide> = emptyList(),
    val optimizedVideoIds: Set<String> = emptySet(),
    val tvState: CastMessage.TvPlaybackState = CastMessage.TvPlaybackState(
        currentSlideIndex = 0,
        totalSlides = 0,
        isPlaying = false,
        positionMs = 0L,
        durationMs = 0L,
        bufferState = BufferState.READY,
        bufferPercent = 100,
        measuredLanMbps = 0f,
        cacheUsedMb = 0L,
        activeSpotlightTileId = null,
        activePreset = MoodPreset.CINEMA
    )
) {
    val activeSlide: CompiledSlide?
        get() = compiledSlides.getOrNull(tvState.currentSlideIndex)

    fun uriForItemId(itemId: String): Uri? =
        queueEntries.firstOrNull { it.dto.id == itemId }?.uri
}

/**
 * Process-scoped state orchestrator powering `MainActivity`, `ShareCastActivity`,
 * and `CastServerService` without leaking any Activity references.
 *
 * Supports triple casting backends:
 * - [TvProtocol.CINECAST_PRO]: SmartCAST `:tv` companion app over WebSocket + 60fps GPU collages.
 * - [TvProtocol.GOOGLE_CAST]: Official Google Cast Default Media Receiver (`CC1AD845`) for
 *   Chromecast, Google TV, TCL, Vu, Hisense, and Sony Cast-enabled TVs without `:tv`.
 * - [TvProtocol.DLNA]: Universal UPnP/DLNA SOAP + server-rendered 1080p JPEG collages for
 *   Samsung (Tizen), LG (webOS), Sony (BRAVIA), and Jio Set-Top Boxes.
 */
class CastSessionController(private val appContext: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefsStore = MobilePreferencesStore(appContext)
    private val nsdDiscovery = TvNsdDiscovery(appContext, scope)
    private val googleCastManager = GoogleCastManager(appContext)
    private val ssdpDiscovery = SsdpDiscovery(appContext, scope)
    private val dlnaClient = DlnaCastClient()
    private val metadataExtractor = MediaMetadataExtractor(appContext)
    private val faceAnalyzer = FaceFocalPointAnalyzer(appContext)
    private val folderScanner = SafFolderScanner(appContext)
    private val videoTranscoder = VideoTranscoder(appContext)

    private val mediaRegistry = ConcurrentHashMap<String, RegisteredMedia>()
    private val originalVideoRegistry = ConcurrentHashMap<String, RegisteredMedia>()
    private val transcodeMutex = Mutex()
    private var sessionId: String = ""
    private var sessionToken: String = ""
    private var activeTarget: SavedTvTarget? = null
    @Volatile
    private var capabilitiesDeferred: CompletableDeferred<CastMessage.DeviceCapabilities>? = null

    private var dlnaTimerJob: Job? = null
    private var dlnaPollJob: Job? = null
    private var dlnaPrefetchJob: Job? = null
    private var dlnaSlideVersion: Int = 0
    private var dlnaPausedRemainingMs: Long = 0L
    private var externalSlideSeq: Long = 0L

    private val httpServer = MediaHttpServer(
        context = appContext,
        mediaRegistry = mediaRegistry,
        sessionTokenProvider = { sessionToken },
        slideProvider = { idx -> _state.value.compiledSlides.getOrNull(idx) },
        configProvider = { _state.value.config }
    )
    private val wsClient = ControlWebSocketClient(scope)

    private val _state = MutableStateFlow(MobileCastState())
    val state: StateFlow<MobileCastState> = _state.asStateFlow()

    init {
        scope.launch {
            prefsStore.preferencesFlow.collect { prefs ->
                _state.update {
                    it.copy(
                        lastTv = prefs.lastTv,
                        autoCastLastTv = prefs.autoCastLastTv,
                        dlnaVideoQuality = prefs.dlnaVideoQuality,
                        autoRotatePortraitVideos = prefs.autoRotatePortraitVideos,
                        config = if (!it.isSessionActive) prefs.slideshowConfig else it.config
                    )
                }
            }
        }
        scope.launch {
            combine(
                nsdDiscovery.discoveredTvs,
                googleCastManager.discoveredTvs,
                ssdpDiscovery.discoveredTvs
            ) { nsdList, gcastList, ssdpList ->
                val merged = LinkedHashMap<String, DiscoveredTv>()
                nsdList.forEach { merged[it.id] = it }
                gcastList.forEach { merged.putIfAbsent(it.id, it) }
                ssdpList.forEach { merged.putIfAbsent(it.id, it) }
                val lastId = _state.value.lastTv?.id
                merged.values.sortedWith(
                    compareByDescending<DiscoveredTv> { it.id == lastId }
                        .thenBy { protocolRank(it.protocol) }
                        .thenBy { it.name.lowercase() }
                )
            }.collect { combined ->
                _state.update { it.copy(discoveredTvs = combined) }
            }
        }
        scope.launch {
            combine(
                nsdDiscovery.isSearching,
                googleCastManager.isSearching,
                ssdpDiscovery.isSearching
            ) { nsd, gcast, ssdp -> nsd || gcast || ssdp }
                .collect { searching ->
                    _state.update { it.copy(isSearching = searching) }
                }
        }
        scope.launch {
            wsClient.isConnected.collect { connected ->
                if (_state.value.activeProtocol == TvProtocol.CINECAST_PRO) {
                    _state.update { it.copy(isConnected = connected) }
                }
            }
        }
        scope.launch {
            wsClient.incomingMessages.collect { msg ->
                if (_state.value.activeProtocol != TvProtocol.CINECAST_PRO) return@collect
                when (msg) {
                    is CastMessage.DeviceCapabilities -> {
                        _state.update { it.copy(tvCapabilities = msg) }
                        capabilitiesDeferred?.complete(msg)
                    }

                    is CastMessage.TvPlaybackState -> {
                        _state.update { st ->
                            val slideChanged = st.tvState.currentSlideIndex != msg.currentSlideIndex
                            st.copy(
                                tvState = msg,
                                rotatedVideoIds = if (slideChanged) emptySet() else st.rotatedVideoIds
                            )
                        }
                    }

                    is CastMessage.ProtocolError -> {
                        _state.update { it.copy(statusMessage = msg.message) }
                    }

                    else -> Unit
                }
            }
        }
        nsdDiscovery.startDiscovery()
        googleCastManager.onActiveVideoFinished = { contentId ->
            if (_state.value.isSessionActive && _state.value.activeProtocol == TvProtocol.GOOGLE_CAST) {
                val curIdx = _state.value.tvState.currentSlideIndex
                val totalSlides = _state.value.compiledSlides.size
                val seqSnapshot = externalSlideSeq
                Log.i(TAG, "onActiveVideoFinished ($contentId) slide=$curIdx/$totalSlides seq=$seqSnapshot")
                handleExternalSlideComplete(curIdx, expectedSeq = seqSnapshot)
            }
        }
        googleCastManager.startDiscovery()
        ssdpDiscovery.startDiscovery()
    }

    fun refreshDiscovery() {
        nsdDiscovery.stopDiscovery()
        googleCastManager.stopDiscovery()
        ssdpDiscovery.stopDiscovery()
        nsdDiscovery.startDiscovery()
        googleCastManager.onActiveVideoFinished = { contentId ->
            if (_state.value.isSessionActive && _state.value.activeProtocol == TvProtocol.GOOGLE_CAST) {
                val curIdx = _state.value.tvState.currentSlideIndex
                val totalSlides = _state.value.compiledSlides.size
                val seqSnapshot = externalSlideSeq
                Log.i(TAG, "onActiveVideoFinished ($contentId) slide=$curIdx/$totalSlides seq=$seqSnapshot")
                handleExternalSlideComplete(curIdx, expectedSeq = seqSnapshot)
            }
        }
        googleCastManager.startDiscovery()
        ssdpDiscovery.startDiscovery()
    }

    private fun protocolRank(protocol: TvProtocol): Int = when (protocol) {
        TvProtocol.CINECAST_PRO -> 0
        TvProtocol.GOOGLE_CAST -> 1
        TvProtocol.DLNA -> 2
    }

    private fun isExternalProtocol(protocol: TvProtocol): Boolean =
        protocol == TvProtocol.DLNA || protocol == TvProtocol.GOOGLE_CAST

    fun setAutoCastLastTv(enabled: Boolean) {
        scope.launch { prefsStore.setAutoCastLastTv(enabled) }
    }

    fun setDlnaVideoQuality(quality: DlnaVideoQuality) {
        scope.launch {
            prefsStore.setDlnaVideoQuality(quality)
            _state.update { it.copy(dlnaVideoQuality = quality) }
        }
    }

    fun setAutoRotatePortraitVideos(enabled: Boolean) {
        scope.launch {
            prefsStore.setAutoRotatePortraitVideos(enabled)
            _state.update { it.copy(autoRotatePortraitVideos = enabled) }
        }
    }

    fun startCastingToTv(
        target: SavedTvTarget,
        uris: List<Uri>,
        presetOverride: MoodPreset? = null
    ) {
        scope.launch {
            if (uris.isEmpty()) return@launch

            cancelDlnaJobs()
            httpServer.collageRenderer.clearCache()
            dlnaSlideVersion++
            dlnaPausedRemainingMs = 0L

            val config = presetOverride?.let { SlideshowConfig.fromPreset(it) } ?: _state.value.config
            if (presetOverride != null) {
                prefsStore.saveSlideshowConfig(config)
            }

            sessionId = "sess-" + UUID.randomUUID().toString().replace("-", "").take(8)
            sessionToken = UUID.randomUUID().toString().replace("-", "")
            activeTarget = target
            prefsStore.saveLastTv(target)
            val capsWaiter = CompletableDeferred<CastMessage.DeviceCapabilities>()
            capabilitiesDeferred = capsWaiter
            videoTranscoder.purgeAll()

            _state.update {
                it.copy(
                    activeProtocol = target.protocol,
                    connectedTvName = target.name,
                    isSessionActive = true,
                    isConnected = false,
                    isScanningMedia = true,
                    config = config,
                    tvCapabilities = null,
                    optimizedVideoIds = emptySet(),
                    rotatedVideoIds = emptySet(),
                    statusMessage = "Preparing ${uris.size} items…"
                )
            }

            CastServerService.startServiceWithGrants(appContext, uris)
            httpServer.start()

            val entries = extractEntries(uris)
            if (entries.isEmpty()) {
                _state.update {
                    it.copy(isScanningMedia = false, statusMessage = "No supported photos or videos found")
                }
                return@launch
            }

            registerEntries(entries, clearFirst = true)
            val compiled = CollageQueueCompiler.compile(entries.map { it.dto }, config)
            _state.update {
                it.copy(
                    queueEntries = entries,
                    compiledSlides = compiled,
                    statusMessage = "Connecting to ${target.name}…"
                )
            }

            when (target.protocol) {
                TvProtocol.DLNA -> startDlnaSession(target, entries, config)
                TvProtocol.GOOGLE_CAST -> startGoogleCastSession(target, entries, config)
                TvProtocol.CINECAST_PRO -> startCineCastProSession(target, entries, capsWaiter)
            }

            // Enrich photo focal points offline via bundled ML Kit in background without blocking cast start
            enrichFocalPointsAsync(entries)
        }
    }

    private fun startCineCastProSession(
        target: SavedTvTarget,
        entries: List<LocalMediaEntry>,
        capsWaiter: CompletableDeferred<CastMessage.DeviceCapabilities>
    ) {
        val baseUrl = httpServer.getMediaBaseUrl() ?: ""
        wsClient.connect(
            host = target.host,
            port = target.port,
            helloProvider = {
                CastMessage.HelloHandshake(
                    sessionId = sessionId,
                    sessionToken = sessionToken,
                    mediaBaseUrl = baseUrl,
                    senderName = Build.MODEL ?: "Android Phone"
                )
            },
            onConnected = {
                // Wait for TV hardware decoder limits BEFORE sending QueueManifest
                val tvCaps = withTimeoutOrNull(3_000L) { capsWaiter.await() }
                    ?: _state.value.tvCapabilities
                Log.i(
                    TAG,
                    "Handshake caps received: ${tvCaps?.deviceName} max=${tvCaps?.maxVideoWidth}x${tvCaps?.maxVideoHeight}"
                )
                val prepared = prepareEntriesForTv(entries, tvCaps)
                pushQueueManifest(prepared, _state.value.config, startSlideIndex = 0)
                _state.update { it.copy(isScanningMedia = false, statusMessage = null) }
            }
        )
    }

    private suspend fun startGoogleCastSession(
        target: SavedTvTarget,
        entries: List<LocalMediaEntry>,
        config: SlideshowConfig
    ) {
        val session = googleCastManager.connectToRoute(target.id)
        if (session == null) {
            _state.update {
                it.copy(
                    isScanningMedia = false,
                    statusMessage = "Could not connect to Google Cast TV ${target.name}"
                )
            }
            return
        }

        val liveTv = _state.value.discoveredTvs.firstOrNull { it.id == target.id }
        val quality = _state.value.dlnaVideoQuality
        val maxW = liveTv?.maxWidth ?: 1920
        val maxH = liveTv?.maxHeight ?: 1080
        val supportsHevc = liveTv?.supportsHevc == true

        val syntheticCaps = CastMessage.DeviceCapabilities(
            deviceId = target.id,
            deviceName = target.name,
            model = liveTv?.model.orEmpty(),
            screenWidth = maxW,
            screenHeight = maxH,
            supportedCodecs = buildList {
                add("video/avc")
                if (supportsHevc || quality == DlnaVideoQuality.DIRECT_4K) {
                    add("video/hevc")
                }
            },
            maxVideoWidth = maxW,
            maxVideoHeight = maxH,
            hdrSupported = false,
            freeStorageMb = 0L,
            wifiLinkSpeedMbps = 0
        )
        _state.update { it.copy(tvCapabilities = syntheticCaps) }

        val prepared = prepareEntriesForDlna(entries, syntheticCaps, quality, forceInlineFirst = true)
        val compiled = CollageQueueCompiler.compile(prepared.map { it.dto }, config)
        _state.update {
            it.copy(
                queueEntries = prepared,
                compiledSlides = compiled,
                isScanningMedia = false,
                statusMessage = null
            )
        }
        presentExternalSlide(0)
    }

    private suspend fun startDlnaSession(
        target: SavedTvTarget,
        entries: List<LocalMediaEntry>,
        config: SlideshowConfig
    ) {
        val avUrl = target.avTransportControlUrl
        if (avUrl.isNullOrBlank()) {
            _state.update {
                it.copy(
                    isScanningMedia = false,
                    statusMessage = "${target.name} did not expose a DLNA AVTransport URL"
                )
            }
            return
        }

        val liveTv = _state.value.discoveredTvs.firstOrNull { it.id == target.id }
        val protoHints = dlnaClient.getProtocolInfo(
            target.connectionManagerUrl ?: liveTv?.connectionManagerUrl
        )
        val quality = _state.value.dlnaVideoQuality
        val maxW = liveTv?.maxWidth ?: 1920
        val maxH = liveTv?.maxHeight ?: 1080
        val supportsHevc = protoHints.supportsHevc || (liveTv?.supportsHevc == true)

        val syntheticCaps = CastMessage.DeviceCapabilities(
            deviceId = target.id,
            deviceName = target.name,
            model = liveTv?.model.orEmpty(),
            screenWidth = maxW,
            screenHeight = maxH,
            supportedCodecs = buildList {
                add("video/avc")
                if (supportsHevc || quality == DlnaVideoQuality.DIRECT_4K) {
                    add("video/hevc")
                }
            },
            maxVideoWidth = maxW,
            maxVideoHeight = maxH,
            hdrSupported = false,
            freeStorageMb = 0L,
            wifiLinkSpeedMbps = 0
        )
        _state.update { it.copy(tvCapabilities = syntheticCaps) }

        val prepared = prepareEntriesForDlna(entries, syntheticCaps, quality, forceInlineFirst = true)
        val compiled = CollageQueueCompiler.compile(prepared.map { it.dto }, config)
        _state.update {
            it.copy(
                queueEntries = prepared,
                compiledSlides = compiled,
                isScanningMedia = false,
                statusMessage = null
            )
        }
        presentDlnaSlide(0)
    }

    fun startCastingFolder(treeUri: Uri, target: SavedTvTarget? = null) {
        scope.launch {
            _state.update { it.copy(isScanningMedia = true, statusMessage = "Scanning folder…") }
            val uris = folderScanner.scanTreeChronologically(treeUri)
            if (uris.isEmpty()) {
                _state.update {
                    it.copy(isScanningMedia = false, statusMessage = "Folder has no supported photos or videos")
                }
                return@launch
            }
            val chosen = target
                ?: _state.value.discoveredTvs.firstOrNull { it.id == _state.value.lastTv?.id }?.toSavedTarget()
                ?: _state.value.discoveredTvs.firstOrNull()?.toSavedTarget()
                ?: _state.value.lastTv

            if (chosen == null) {
                _state.update {
                    it.copy(isScanningMedia = false, statusMessage = "No TV found on Wi-Fi")
                }
                return@launch
            }
            startCastingToTv(chosen, uris)
        }
    }

    fun appendUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            _state.update { it.copy(isScanningMedia = true, statusMessage = "Adding ${uris.size} items…") }
            val added = extractEntries(uris)
            if (added.isNotEmpty()) {
                CastServerService.grantExtraUris(appContext, uris)
                registerEntries(added, clearFirst = false)
                val preparedAdded = if (isExternalProtocol(_state.value.activeProtocol)) {
                    val caps = _state.value.tvCapabilities
                    if (caps != null) {
                        prepareEntriesForDlna(added, caps, _state.value.dlnaVideoQuality, forceInlineFirst = false)
                    } else {
                        added
                    }
                } else {
                    prepareEntriesForTv(added, _state.value.tvCapabilities, forceInlineFirst = false)
                }
                val combined = _state.value.queueEntries + preparedAdded
                val compiled = CollageQueueCompiler.compile(combined.map { it.dto }, _state.value.config)
                _state.update {
                    it.copy(
                        queueEntries = combined,
                        compiledSlides = compiled,
                        tvState = it.tvState.copy(totalSlides = compiled.size),
                        isScanningMedia = false,
                        statusMessage = null
                    )
                }
                if (_state.value.activeProtocol == TvProtocol.CINECAST_PRO) {
                    pushQueueManifest(combined, _state.value.config, _state.value.tvState.currentSlideIndex)
                }
                enrichFocalPointsAsync(preparedAdded)
            } else {
                _state.update { it.copy(isScanningMedia = false, statusMessage = null) }
            }
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val current = _state.value.queueEntries
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) return
        val mutable = current.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        val compiled = CollageQueueCompiler.compile(mutable.map { it.dto }, _state.value.config)
        _state.update {
            it.copy(
                queueEntries = mutable,
                compiledSlides = compiled,
                tvState = it.tvState.copy(totalSlides = compiled.size)
            )
        }
        if (_state.value.activeProtocol == TvProtocol.CINECAST_PRO) {
            scope.launch {
                pushQueueManifest(mutable, _state.value.config, _state.value.tvState.currentSlideIndex)
            }
        }
    }

    fun applyConfig(newConfig: SlideshowConfig) {
        val oldConfig = _state.value.config
        val recompiled = CollageQueueCompiler.compile(
            _state.value.queueEntries.map { it.dto },
            newConfig
        )
        _state.update {
            it.copy(
                config = newConfig,
                compiledSlides = recompiled,
                tvState = it.tvState.copy(
                    totalSlides = recompiled.size,
                    activePreset = newConfig.preset
                )
            )
        }
        scope.launch {
            prefsStore.saveSlideshowConfig(newConfig)
            if (isExternalProtocol(_state.value.activeProtocol)) {
                val frameChanged = oldConfig.collageFrameStyle != newConfig.collageFrameStyle
                val modeChanged = oldConfig.collageMode != newConfig.collageMode
                if (frameChanged || modeChanged) {
                    httpServer.collageRenderer.clearCache()
                    dlnaSlideVersion++
                    val idx = _state.value.tvState.currentSlideIndex.coerceIn(0, (recompiled.size - 1).coerceAtLeast(0))
                    val slide = recompiled.getOrNull(idx)
                    if (slide != null && slide.layout != SlideLayout.SINGLE_VIDEO) {
                        presentExternalSlide(idx)
                    }
                }
            } else {
                wsClient.send(CastMessage.PlaybackCommand.updateConfig(newConfig))
            }
        }
    }

    fun applyPreset(preset: MoodPreset) {
        applyConfig(SlideshowConfig.fromPreset(preset))
    }

    fun togglePlayPause() {
        val protocol = _state.value.activeProtocol
        if (isExternalProtocol(protocol)) {
            val activeSlide = _state.value.activeSlide ?: return
            val currentlyPlaying = _state.value.tvState.isPlaying
            scope.launch {
                val st = _state.value
                val isAtQueueEnd = !currentlyPlaying &&
                    st.compiledSlides.isNotEmpty() &&
                    st.tvState.currentSlideIndex == st.compiledSlides.lastIndex &&
                    st.tvState.durationMs > 0L &&
                    st.tvState.positionMs >= st.tvState.durationMs - 250L
                if (isAtQueueEnd) {
                    // User tapped Play after queue finished — restart cleanly from slide 0
                    presentExternalSlide(0)
                    return@launch
                }
                if (activeSlide.layout == SlideLayout.SINGLE_VIDEO) {
                    if (protocol == TvProtocol.GOOGLE_CAST) {
                        if (currentlyPlaying) googleCastManager.pause() else googleCastManager.play()
                        _state.update { it.copy(tvState = it.tvState.copy(isPlaying = !currentlyPlaying)) }
                    } else {
                        val avUrl = activeTarget?.avTransportControlUrl ?: return@launch
                        if (currentlyPlaying) dlnaClient.pause(avUrl) else dlnaClient.play(avUrl)
                        _state.update { it.copy(tvState = it.tvState.copy(isPlaying = !currentlyPlaying)) }
                    }
                } else {
                    if (currentlyPlaying) {
                        dlnaTimerJob?.cancel()
                        dlnaTimerJob = null
                        dlnaPausedRemainingMs = (_state.value.tvState.durationMs - _state.value.tvState.positionMs)
                            .coerceAtLeast(500L)
                        _state.update { it.copy(tvState = it.tvState.copy(isPlaying = false)) }
                    } else {
                        val resumeMs = if (dlnaPausedRemainingMs > 0L) dlnaPausedRemainingMs else activeSlide.durationMs
                        dlnaPausedRemainingMs = 0L
                        _state.update { it.copy(tvState = it.tvState.copy(isPlaying = true)) }
                        startDlnaPhotoTimer(
                            slideIndex = _state.value.tvState.currentSlideIndex,
                            totalDurationMs = activeSlide.durationMs,
                            remainingMs = resumeMs
                        )
                    }
                }
            }
        } else {
            val cmd = if (_state.value.tvState.isPlaying) {
                CastMessage.PlaybackCommand.pause()
            } else {
                CastMessage.PlaybackCommand.play()
            }
            sendCommand(cmd)
        }
    }

    fun nextSlide() {
        if (isExternalProtocol(_state.value.activeProtocol)) {
            val size = _state.value.compiledSlides.size
            if (size == 0) return
            val next = (_state.value.tvState.currentSlideIndex + 1) % size
            scope.launch { presentExternalSlide(next) }
        } else {
            sendCommand(CastMessage.PlaybackCommand.next())
        }
    }

    fun prevSlide() {
        if (isExternalProtocol(_state.value.activeProtocol)) {
            val size = _state.value.compiledSlides.size
            if (size == 0) return
            val prev = (_state.value.tvState.currentSlideIndex - 1 + size) % size
            scope.launch { presentExternalSlide(prev) }
        } else {
            sendCommand(CastMessage.PlaybackCommand.prev())
        }
    }

    fun jumpToSlide(index: Int) {
        if (isExternalProtocol(_state.value.activeProtocol)) {
            if (index !in _state.value.compiledSlides.indices) return
            scope.launch { presentExternalSlide(index) }
        } else {
            sendCommand(CastMessage.PlaybackCommand.jumpToIndex(index))
        }
    }

    fun seekToMs(ms: Long) {
        val protocol = _state.value.activeProtocol
        if (isExternalProtocol(protocol)) {
            val slide = _state.value.activeSlide ?: return
            if (slide.layout == SlideLayout.SINGLE_VIDEO) {
                scope.launch {
                    if (protocol == TvProtocol.GOOGLE_CAST) {
                        googleCastManager.seekTo(ms)
                    } else {
                        val avUrl = activeTarget?.avTransportControlUrl ?: return@launch
                        dlnaClient.seek(avUrl, ms)
                    }
                    _state.update { it.copy(tvState = it.tvState.copy(positionMs = ms)) }
                }
            }
        } else {
            sendCommand(CastMessage.PlaybackCommand.seekMs(ms))
        }
    }

    fun toggleSpotlight(tileId: String) {
        if (isExternalProtocol(_state.value.activeProtocol)) {
            val active = _state.value.tvState.activeSpotlightTileId
            if (active == tileId) {
                clearSpotlight()
            } else {
                showExternalSpotlight(tileId)
            }
        } else {
            val active = _state.value.tvState.activeSpotlightTileId
            if (active == tileId) {
                sendCommand(CastMessage.PlaybackCommand.clearSpotlight())
            } else {
                sendCommand(CastMessage.PlaybackCommand.spotlightTile(tileId))
            }
        }
    }

    fun clearSpotlight() {
        if (isExternalProtocol(_state.value.activeProtocol)) {
            val idx = _state.value.tvState.currentSlideIndex
            scope.launch { presentExternalSlide(idx) }
        } else {
            sendCommand(CastMessage.PlaybackCommand.clearSpotlight())
        }
    }

    private fun showExternalSpotlight(tileId: String) {
        val baseUrl = httpServer.getMediaBaseUrl() ?: return
        val entry = _state.value.queueEntries.firstOrNull { it.dto.id == tileId } ?: return
        dlnaTimerJob?.cancel()
        dlnaTimerJob = null
        scope.launch {
            val photoUrl = "$baseUrl/s/$sessionToken/photo/$tileId?w=1920&h=1080&q=90"
            val ok = if (_state.value.activeProtocol == TvProtocol.GOOGLE_CAST) {
                googleCastManager.loadMedia(
                    mediaUrl = photoUrl,
                    contentType = "image/jpeg",
                    title = entry.dto.fileName,
                    isVideo = false
                )
            } else {
                val avUrl = activeTarget?.avTransportControlUrl ?: return@launch
                val setOk = dlnaClient.setAvTransportUri(
                    controlUrl = avUrl,
                    mediaUrl = photoUrl,
                    title = entry.dto.fileName,
                    mimeType = "image/jpeg",
                    isVideo = false,
                    width = 1920,
                    height = 1080
                )
                if (setOk) dlnaClient.play(avUrl)
                setOk
            }
            if (ok) {
                _state.update {
                    it.copy(
                        tvState = it.tvState.copy(
                            activeSpotlightTileId = tileId,
                            isPlaying = false
                        )
                    )
                }
            }
        }
    }

    fun sendZoomPan(scale: Float, offsetX: Float, offsetY: Float) {
        if (_state.value.activeProtocol == TvProtocol.CINECAST_PRO) {
            sendCommand(CastMessage.PlaybackCommand.zoomPanTransform(scale, offsetX, offsetY))
        }
    }

    fun sendRotate90() {
        val protocol = _state.value.activeProtocol
        val activeSlide = _state.value.activeSlide
        val primaryItem = activeSlide?.tiles?.firstOrNull()?.item

        if (protocol == TvProtocol.CINECAST_PRO) {
            if (primaryItem != null && primaryItem.type == MediaType.VIDEO) {
                val currentlyRotated = primaryItem.id in _state.value.rotatedVideoIds
                if (currentlyRotated) {
                    sendCommand(CastMessage.PlaybackCommand.rotate90(270))
                    _state.update { it.copy(rotatedVideoIds = it.rotatedVideoIds - primaryItem.id) }
                } else {
                    sendCommand(CastMessage.PlaybackCommand.rotate90(90))
                    _state.update { it.copy(rotatedVideoIds = it.rotatedVideoIds + primaryItem.id) }
                }
            } else {
                sendCommand(CastMessage.PlaybackCommand.rotate90(90))
            }
            return
        }

        // On Google Cast / DLNA, toggle horizontal (90° CW) <-> original (0°) for active video on the go
        if (primaryItem == null || primaryItem.type != MediaType.VIDEO) return
        val currentlyRotated = primaryItem.id in _state.value.rotatedVideoIds
        val targetRot = if (currentlyRotated) 0 else 90
        val resumePosMs = _state.value.tvState.positionMs.coerceAtLeast(0L)
        val slideIdx = _state.value.tvState.currentSlideIndex
        val entry = _state.value.queueEntries.firstOrNull { it.dto.id == primaryItem.id } ?: return
        val origReg = originalVideoRegistry[primaryItem.id] ?: mediaRegistry[primaryItem.id] ?: return
        val caps = _state.value.tvCapabilities ?: CastMessage.DeviceCapabilities(
            deviceId = activeTarget?.id.orEmpty(),
            deviceName = activeTarget?.name ?: "TV",
            screenWidth = 1920,
            screenHeight = 1080,
            supportedCodecs = listOf("video/avc"),
            maxVideoWidth = 1920,
            maxVideoHeight = 1080,
            hdrSupported = false,
            freeStorageMb = 0L,
            wifiLinkSpeedMbps = 0
        )

        scope.launch {
            if (targetRot == 0) {
                // Instant toggle back to un-rotated original stream
                mediaRegistry[primaryItem.id] = origReg
                _state.update {
                    it.copy(
                        rotatedVideoIds = it.rotatedVideoIds - primaryItem.id,
                        statusMessage = null
                    )
                }
                hotReloadExternalVideo(slideIdx, primaryItem.id, rotTag = 0, resumePosMs = resumePosMs)
            } else {
                val (maxHeightOverride, targetBitrateOverride) = when (_state.value.dlnaVideoQuality) {
                    DlnaVideoQuality.FAST_720P -> 720 to 6_000_000
                    DlnaVideoQuality.SMOOTH_1080P -> 1080 to VideoTranscoder.TARGET_1080P_BITRATE_BPS
                    else -> null to null
                }
                val (tw, th) = videoTranscoder.computeTargetDimensions(
                    srcW = entry.dto.height,
                    srcH = entry.dto.width,
                    caps = caps,
                    maxHeightOverride = maxHeightOverride
                )
                _state.update {
                    it.copy(
                        isScanningMedia = true,
                        statusMessage = "Rotating video to landscape (${tw}×${th})… 0%"
                    )
                }
                val outFile = transcodeMutex.withLock {
                    videoTranscoder.transcodeToFit(
                        uri = entry.uri,
                        itemId = entry.dto.id,
                        srcW = entry.dto.width,
                        srcH = entry.dto.height,
                        caps = caps,
                        maxHeightOverride = maxHeightOverride,
                        targetBitrateOverride = targetBitrateOverride,
                        extraRotationDegrees = 90,
                        onProgress = { pct ->
                            _state.update {
                                it.copy(
                                    isScanningMedia = true,
                                    statusMessage = "Rotating video to landscape (${tw}×${th})… $pct%"
                                )
                            }
                        }
                    )
                }
                if (outFile != null) {
                    val (newSize, newBitrate) = videoTranscoder.probeTranscodedBitrateAndSize(outFile, entry.dto.durationMs)
                    mediaRegistry[entry.dto.id] = RegisteredMedia(
                        id = entry.dto.id,
                        uri = entry.uri,
                        mimeType = "video/mp4",
                        type = MediaType.VIDEO,
                        fileSizeBytes = newSize,
                        localFile = outFile
                    )
                    _state.update { st ->
                        val newQueue = st.queueEntries.map { qe ->
                            if (qe.dto.id == entry.dto.id) {
                                qe.copy(
                                    dto = qe.dto.copy(
                                        width = tw,
                                        height = th,
                                        mimeType = "video/mp4",
                                        fileSizeBytes = newSize,
                                        bitrateBps = newBitrate,
                                        rotationDegrees = 0
                                    )
                                )
                            } else qe
                        }
                        st.copy(
                            isScanningMedia = false,
                            statusMessage = null,
                            queueEntries = newQueue,
                            compiledSlides = CollageQueueCompiler.compile(newQueue.map { it.dto }, st.config),
                            rotatedVideoIds = st.rotatedVideoIds + entry.dto.id,
                            optimizedVideoIds = st.optimizedVideoIds + entry.dto.id
                        )
                    }
                    hotReloadExternalVideo(slideIdx, entry.dto.id, rotTag = 90, resumePosMs = resumePosMs)
                } else {
                    _state.update {
                        it.copy(isScanningMedia = false, statusMessage = "Could not rotate video")
                    }
                }
            }
        }
    }

    private suspend fun hotReloadExternalVideo(slideIdx: Int, itemId: String, rotTag: Int, resumePosMs: Long) {
        val baseUrl = httpServer.getMediaBaseUrl() ?: return
        val latestItem = _state.value.queueEntries.firstOrNull { it.dto.id == itemId }?.dto ?: return
        val videoUrl = "$baseUrl/s/$sessionToken/media/${latestItem.id}?rot=$rotTag"

        cancelDlnaJobs()
        externalSlideSeq++
        if (_state.value.activeProtocol == TvProtocol.GOOGLE_CAST) {
            val ok = googleCastManager.loadMedia(
                mediaUrl = videoUrl,
                contentType = "video/mp4",
                title = latestItem.fileName,
                isVideo = true,
                durationMs = latestItem.durationMs
            )
            if (ok) {
                if (resumePosMs > 2_000L) {
                    delay(400L)
                    googleCastManager.seekTo(resumePosMs)
                }
                startGoogleCastVideoPolling(slideIdx, latestItem.durationMs ?: 0L)
            }
        } else if (_state.value.activeProtocol == TvProtocol.DLNA) {
            val avUrl = activeTarget?.avTransportControlUrl ?: return
            val ok = dlnaClient.setAvTransportUri(
                controlUrl = avUrl,
                mediaUrl = videoUrl,
                title = latestItem.fileName,
                mimeType = "video/mp4",
                isVideo = true,
                durationMs = latestItem.durationMs,
                width = latestItem.width,
                height = latestItem.height,
                fileSizeBytes = latestItem.fileSizeBytes
            )
            if (ok) {
                dlnaClient.play(avUrl)
                if (resumePosMs > 2_000L) {
                    delay(700L)
                    dlnaClient.seek(avUrl, resumePosMs)
                }
                startDlnaVideoPolling(slideIdx, avUrl, latestItem.durationMs ?: 0L)
            }
        }
    }

    fun stopSession() {
        scope.launch {
            cancelDlnaJobs()
            when (_state.value.activeProtocol) {
                TvProtocol.GOOGLE_CAST -> googleCastManager.stopAndDisconnect()
                TvProtocol.DLNA -> activeTarget?.avTransportControlUrl?.let { url ->
                    runCatching { dlnaClient.stop(url) }
                }
                TvProtocol.CINECAST_PRO -> {
                    wsClient.send(CastMessage.PlaybackCommand.stopSession())
                    wsClient.disconnect()
                }
            }
            httpServer.collageRenderer.clearCache()
            httpServer.stop()
            mediaRegistry.clear()
            originalVideoRegistry.clear()
            videoTranscoder.purgeAll()
            capabilitiesDeferred = null
            CastServerService.stopService(appContext)
            _state.update {
                it.copy(
                    isSessionActive = false,
                    isConnected = false,
                    connectedTvName = null,
                    queueEntries = emptyList(),
                    compiledSlides = emptyList(),
                    optimizedVideoIds = emptySet(),
                    rotatedVideoIds = emptySet(),
                    statusMessage = null
                )
            }
        }
    }

    private fun handleExternalSlideComplete(slideIndex: Int, expectedSeq: Long? = null) {
        if (expectedSeq != null && externalSlideSeq != expectedSeq) return
        val totalSlides = _state.value.compiledSlides.size
        if (slideIndex + 1 < totalSlides) {
            advanceToExternalSlide(slideIndex + 1, expectedSeq = expectedSeq)
        } else {
            // Reached the end of the queue — stop cleanly and wait for manual Play
            Log.i(TAG, "Queue finished at slide ${slideIndex + 1}/$totalSlides — stopping playback")
            externalSlideSeq++
            dlnaTimerJob = null
            dlnaPollJob = null
            dlnaPausedRemainingMs = 0L
            _state.update {
                it.copy(
                    tvState = it.tvState.copy(
                        isPlaying = false,
                        positionMs = it.tvState.durationMs,
                        bufferState = BufferState.READY
                    )
                )
            }
        }
    }

    private fun advanceToExternalSlide(nextIndex: Int, expectedSeq: Long? = null) {
        if (expectedSeq != null && externalSlideSeq != expectedSeq) return
        // Always launch in a fresh coroutine so cancelDlnaJobs() inside presentExternalSlide()
        // never cancels the timer/poll coroutine that triggered the advance.
        externalSlideSeq++
        dlnaTimerJob = null
        dlnaPollJob = null
        scope.launch {
            presentExternalSlide(nextIndex)
        }
    }

    private suspend fun presentExternalSlide(index: Int) {
        externalSlideSeq++
        if (_state.value.activeProtocol == TvProtocol.GOOGLE_CAST) {
            presentGoogleCastSlide(index)
        } else {
            presentDlnaSlide(index)
        }
    }

    private suspend fun presentGoogleCastSlide(index: Int) {
        val slides = _state.value.compiledSlides
        val slide = slides.getOrNull(index) ?: return
        val baseUrl = httpServer.getMediaBaseUrl() ?: return

        cancelDlnaJobs()
        dlnaPausedRemainingMs = 0L

        if (slide.layout == SlideLayout.SINGLE_VIDEO) {
            val item = slide.tiles.firstOrNull()?.item ?: return
            val reg = mediaRegistry[item.id]
            if (reg?.pendingReady != null && !reg.pendingReady.isCompleted) {
                _state.update {
                    it.copy(
                        isScanningMedia = true,
                        statusMessage = "Preparing ${item.fileName} for ${_state.value.connectedTvName ?: "TV"}…"
                    )
                }
                reg.pendingReady.await()
                _state.update { it.copy(isScanningMedia = false, statusMessage = null) }
            }
            val latestItem = _state.value.queueEntries.firstOrNull { it.dto.id == item.id }?.dto ?: item
            val videoUrl = "$baseUrl/s/$sessionToken/media/${latestItem.id}"
            val ok = googleCastManager.loadMedia(
                mediaUrl = videoUrl,
                contentType = "video/mp4",
                title = latestItem.fileName,
                isVideo = true,
                durationMs = latestItem.durationMs
            )
            if (ok) {
                _state.update {
                    it.copy(
                        isConnected = true,
                        statusMessage = null,
                        tvState = it.tvState.copy(
                            currentSlideIndex = index,
                            totalSlides = slides.size,
                            isPlaying = true,
                            positionMs = 0L,
                            durationMs = latestItem.durationMs ?: 0L,
                            bufferState = BufferState.STREAMING,
                            bufferPercent = 100,
                            activeSpotlightTileId = null,
                            activePreset = it.config.preset
                        )
                    )
                }
                startGoogleCastVideoPolling(index, latestItem.durationMs ?: 0L)
            } else {
                _state.update {
                    it.copy(statusMessage = "Google Cast could not load video — try 1080p or 720p quality")
                }
            }
        } else {
            val slideUrl = "$baseUrl/s/$sessionToken/slide/$index?v=$dlnaSlideVersion"
            val title = slide.tiles.firstOrNull()?.item?.fileName ?: "Slide ${index + 1}"
            val ok = googleCastManager.loadMedia(
                mediaUrl = slideUrl,
                contentType = "image/jpeg",
                title = title,
                isVideo = false
            )
            if (ok) {
                _state.update {
                    it.copy(
                        isConnected = true,
                        statusMessage = null,
                        tvState = it.tvState.copy(
                            currentSlideIndex = index,
                            totalSlides = slides.size,
                            isPlaying = true,
                            positionMs = 0L,
                            durationMs = slide.durationMs,
                            bufferState = BufferState.READY,
                            bufferPercent = 100,
                            activeSpotlightTileId = null,
                            activePreset = it.config.preset
                        )
                    )
                }
                startDlnaPhotoTimer(index, slide.durationMs, slide.durationMs)
            } else {
                _state.update {
                    it.copy(statusMessage = "Could not push slide to ${_state.value.connectedTvName ?: "TV"}")
                }
            }
        }
        prefetchNextDlnaSlides(index)
    }

    private fun startGoogleCastVideoPolling(slideIndex: Int, fallbackDurationMs: Long) {
        val seqSnapshot = externalSlideSeq
        dlnaPollJob?.cancel()
        dlnaPollJob = scope.launch {
            delay(1_200L)
            var sawPlaying = false
            while (isActive && _state.value.isSessionActive && _state.value.tvState.currentSlideIndex == slideIndex) {
                val status = googleCastManager.getPlaybackStatus()
                if (status != null) {
                    if (status.isPlaying) sawPlaying = true
                    val dur = status.durationMs.takeIf { it > 0L } ?: fallbackDurationMs
                    val nearEnd = sawPlaying && status.isIdle
                    _state.update {
                        it.copy(
                            tvState = it.tvState.copy(
                                positionMs = status.positionMs,
                                durationMs = dur,
                                isPlaying = status.isPlaying,
                                bufferState = if (status.isBuffering) BufferState.PREBUFFERING else BufferState.STREAMING
                            )
                        )
                    }
                    if (status.finished || nearEnd) {
                        handleExternalSlideComplete(slideIndex, expectedSeq = seqSnapshot)
                        return@launch
                    }
                } else if (sawPlaying) {
                    // Receiver cleared mediaStatus immediately after clip ended
                    handleExternalSlideComplete(slideIndex, expectedSeq = seqSnapshot)
                    return@launch
                }
                delay(600L)
            }
        }
    }

    private suspend fun presentDlnaSlide(index: Int) {
        val slides = _state.value.compiledSlides
        val slide = slides.getOrNull(index) ?: return
        val avUrl = activeTarget?.avTransportControlUrl ?: return
        val baseUrl = httpServer.getMediaBaseUrl() ?: return

        cancelDlnaJobs()
        dlnaPausedRemainingMs = 0L

        if (slide.layout == SlideLayout.SINGLE_VIDEO) {
            val item = slide.tiles.firstOrNull()?.item ?: return
            val reg = mediaRegistry[item.id]
            // If a background transcode is still finishing for this video, show a brief status
            if (reg?.pendingReady != null && !reg.pendingReady.isCompleted) {
                _state.update {
                    it.copy(
                        isScanningMedia = true,
                        statusMessage = "Preparing ${item.fileName} for ${_state.value.connectedTvName ?: "TV"}…"
                    )
                }
                reg.pendingReady.await()
                _state.update { it.copy(isScanningMedia = false, statusMessage = null) }
            }
            val latestItem = _state.value.queueEntries.firstOrNull { it.dto.id == item.id }?.dto ?: item
            val videoUrl = "$baseUrl/s/$sessionToken/media/${latestItem.id}"
            val ok = dlnaClient.setAvTransportUri(
                controlUrl = avUrl,
                mediaUrl = videoUrl,
                title = latestItem.fileName,
                mimeType = "video/mp4",
                isVideo = true,
                durationMs = latestItem.durationMs,
                width = latestItem.width,
                height = latestItem.height,
                fileSizeBytes = latestItem.fileSizeBytes
            )
            if (ok) {
                dlnaClient.play(avUrl)
                _state.update {
                    it.copy(
                        isConnected = true,
                        statusMessage = null,
                        tvState = it.tvState.copy(
                            currentSlideIndex = index,
                            totalSlides = slides.size,
                            isPlaying = true,
                            positionMs = 0L,
                            durationMs = latestItem.durationMs ?: 0L,
                            bufferState = BufferState.STREAMING,
                            bufferPercent = 100,
                            activeSpotlightTileId = null,
                            activePreset = it.config.preset
                        )
                    )
                }
                startDlnaVideoPolling(index, avUrl, latestItem.durationMs ?: 0L)
            } else {
                _state.update {
                    it.copy(statusMessage = "TV rejected video URI — try 1080p or 720p quality")
                }
            }
        } else {
            val slideUrl = "$baseUrl/s/$sessionToken/slide/$index?v=$dlnaSlideVersion"
            val title = slide.tiles.firstOrNull()?.item?.fileName ?: "Slide ${index + 1}"
            val ok = dlnaClient.setAvTransportUri(
                controlUrl = avUrl,
                mediaUrl = slideUrl,
                title = title,
                mimeType = "image/jpeg",
                isVideo = false,
                width = 1920,
                height = 1080
            )
            if (ok) {
                dlnaClient.play(avUrl)
                _state.update {
                    it.copy(
                        isConnected = true,
                        statusMessage = null,
                        tvState = it.tvState.copy(
                            currentSlideIndex = index,
                            totalSlides = slides.size,
                            isPlaying = true,
                            positionMs = 0L,
                            durationMs = slide.durationMs,
                            bufferState = BufferState.READY,
                            bufferPercent = 100,
                            activeSpotlightTileId = null,
                            activePreset = it.config.preset
                        )
                    )
                }
                startDlnaPhotoTimer(index, slide.durationMs, slide.durationMs)
            } else {
                _state.update {
                    it.copy(statusMessage = "Could not push slide to ${_state.value.connectedTvName ?: "TV"}")
                }
            }
        }

        // Lookahead pre-render next 2 photo slides in background for instant switches
        prefetchNextDlnaSlides(index)
    }

    private fun startDlnaPhotoTimer(slideIndex: Int, totalDurationMs: Long, remainingMs: Long) {
        val seqSnapshot = externalSlideSeq
        dlnaTimerJob?.cancel()
        dlnaTimerJob = scope.launch {
            val safeTotal = totalDurationMs.coerceAtLeast(1_000L)
            var elapsed = (safeTotal - remainingMs).coerceIn(0L, safeTotal)
            val tickMs = 250L
            while (isActive && elapsed < safeTotal) {
                delay(tickMs)
                if (!_state.value.tvState.isPlaying || _state.value.tvState.activeSpotlightTileId != null) {
                    return@launch
                }
                elapsed = (elapsed + tickMs).coerceAtMost(safeTotal)
                _state.update {
                    if (it.tvState.currentSlideIndex == slideIndex) {
                        it.copy(tvState = it.tvState.copy(positionMs = elapsed, durationMs = safeTotal))
                    } else {
                        it
                    }
                }
            }
            if (!isActive || !_state.value.isSessionActive) return@launch
            if (_state.value.tvState.currentSlideIndex != slideIndex) return@launch
            Log.i(TAG, "Photo timer complete at slide $slideIndex")
            handleExternalSlideComplete(slideIndex, expectedSeq = seqSnapshot)
        }
    }

    private fun startDlnaVideoPolling(slideIndex: Int, avUrl: String, fallbackDurationMs: Long) {
        val seqSnapshot = externalSlideSeq
        dlnaPollJob?.cancel()
        dlnaPollJob = scope.launch {
            delay(1_500L)
            var sawPlaying = false
            while (isActive && _state.value.isSessionActive && _state.value.tvState.currentSlideIndex == slideIndex) {
                val transport = dlnaClient.getTransportState(avUrl)
                val pos = dlnaClient.getPositionInfo(avUrl)
                if (transport.equals("PLAYING", true) || transport.equals("TRANSITIONING", true)) {
                    sawPlaying = true
                }
                val dur = (pos?.durationMs ?: 0L).takeIf { it > 0L } ?: fallbackDurationMs
                val cur = pos?.positionMs ?: _state.value.tvState.positionMs
                val isPlayingNow = transport == null ||
                    transport.equals("PLAYING", true) ||
                    transport.equals("TRANSITIONING", true)
                _state.update {
                    it.copy(
                        tvState = it.tvState.copy(
                            positionMs = cur,
                            durationMs = dur,
                            isPlaying = isPlayingNow
                        )
                    )
                }
                if (sawPlaying && (transport.equals("STOPPED", true) || transport.equals("NO_MEDIA_PRESENT", true))) {
                    handleExternalSlideComplete(slideIndex, expectedSeq = seqSnapshot)
                    return@launch
                }
                delay(1_000L)
            }
        }
    }

    private fun prefetchNextDlnaSlides(currentIndex: Int) {
        dlnaPrefetchJob?.cancel()
        dlnaPrefetchJob = scope.launch(Dispatchers.Default) {
            val slides = _state.value.compiledSlides
            val cfg = _state.value.config
            for (offset in 1..2) {
                val idx = currentIndex + offset
                val slide = slides.getOrNull(idx) ?: break
                if (slide.layout != SlideLayout.SINGLE_VIDEO) {
                    httpServer.collageRenderer.renderSlideJpeg(
                        slide = slide,
                        config = cfg,
                        uriLookup = { id -> mediaRegistry[id]?.uri }
                    )
                }
            }
        }
    }

    private fun cancelDlnaJobs() {
        dlnaTimerJob?.cancel()
        dlnaTimerJob = null
        dlnaPollJob?.cancel()
        dlnaPollJob = null
        dlnaPrefetchJob?.cancel()
        dlnaPrefetchJob = null
    }

    private suspend fun prepareEntriesForDlna(
        entries: List<LocalMediaEntry>,
        caps: CastMessage.DeviceCapabilities,
        quality: DlnaVideoQuality,
        forceInlineFirst: Boolean
    ): List<LocalMediaEntry> {
        if (quality == DlnaVideoQuality.DIRECT_4K && !_state.value.autoRotatePortraitVideos) {
            return entries
        }

        val (maxHeightOverride, targetBitrateOverride) = when (quality) {
            DlnaVideoQuality.FAST_720P -> 720 to 6_000_000
            DlnaVideoQuality.SMOOTH_1080P -> 1080 to VideoTranscoder.TARGET_1080P_BITRATE_BPS
            DlnaVideoQuality.AUTO, DlnaVideoQuality.DIRECT_4K -> null to null
        }

        val autoRotate = _state.value.autoRotatePortraitVideos
        val updated = entries.toMutableList()
        for (i in entries.indices) {
            val entry = entries[i]
            if (entry.dto.type != MediaType.VIDEO) continue

            val isPortraitVideo = entry.dto.height > entry.dto.width
            val extraRot = if (autoRotate && isPortraitVideo) 90 else 0
            val needsRotationBake = entry.dto.rotationDegrees != 0 || extraRot != 0
            val shouldTranscode = when (quality) {
                DlnaVideoQuality.FAST_720P, DlnaVideoQuality.SMOOTH_1080P -> true
                DlnaVideoQuality.AUTO -> needsRotationBake || videoTranscoder.needsTranscode(entry.dto, caps)
                DlnaVideoQuality.DIRECT_4K -> extraRot != 0
            }
            if (!shouldTranscode) {
                Log.i(TAG, "DLNA Direct OK for ${entry.dto.id} (${entry.dto.width}x${entry.dto.height})")
                continue
            }

            val effW = if (extraRot == 90) entry.dto.height else entry.dto.width
            val effH = if (extraRot == 90) entry.dto.width else entry.dto.height
            val (tw, th) = videoTranscoder.computeTargetDimensions(
                srcW = effW,
                srcH = effH,
                caps = caps,
                maxHeightOverride = maxHeightOverride
            )
            val labelRes = "${tw}×${th}"

            if (i == 0 && forceInlineFirst) {
                _state.update {
                    it.copy(
                        isScanningMedia = true,
                        statusMessage = if (extraRot != 0) {
                            "Rotating portrait video to landscape ($labelRes)… 0%"
                        } else {
                            "Optimizing video for ${caps.deviceName} ($labelRes)… 0%"
                        }
                    )
                }
                val outFile = videoTranscoder.transcodeToFit(
                    uri = entry.uri,
                    itemId = entry.dto.id,
                    srcW = entry.dto.width,
                    srcH = entry.dto.height,
                    caps = caps,
                    maxHeightOverride = maxHeightOverride,
                    targetBitrateOverride = targetBitrateOverride,
                    extraRotationDegrees = extraRot,
                    onProgress = { pct ->
                        _state.update {
                            it.copy(
                                isScanningMedia = true,
                                statusMessage = if (extraRot != 0) {
                                    "Rotating portrait video to landscape ($labelRes)… $pct%"
                                } else {
                                    "Optimizing video for ${caps.deviceName} ($labelRes)… $pct%"
                                }
                            )
                        }
                    }
                )
                if (outFile != null) {
                    val (newSize, newBitrate) = videoTranscoder.probeTranscodedBitrateAndSize(outFile, entry.dto.durationMs)
                    val newDto = entry.dto.copy(
                        width = tw,
                        height = th,
                        mimeType = "video/mp4",
                        fileSizeBytes = newSize,
                        bitrateBps = newBitrate,
                        rotationDegrees = 0
                    )
                    updated[i] = entry.copy(dto = newDto)
                    _state.update {
                        it.copy(
                            optimizedVideoIds = it.optimizedVideoIds + entry.dto.id,
                            rotatedVideoIds = if (extraRot != 0) it.rotatedVideoIds + entry.dto.id else it.rotatedVideoIds
                        )
                    }
                    mediaRegistry[entry.dto.id] = RegisteredMedia(
                        id = entry.dto.id,
                        uri = entry.uri,
                        mimeType = "video/mp4",
                        type = MediaType.VIDEO,
                        fileSizeBytes = newSize,
                        localFile = outFile
                    )
                }
            } else {
                val estBitrate = (targetBitrateOverride ?: VideoTranscoder.TARGET_1080P_BITRATE_BPS).toLong()
                updated[i] = entry.copy(
                    dto = entry.dto.copy(
                        width = tw,
                        height = th,
                        mimeType = "video/mp4",
                        bitrateBps = estBitrate,
                        rotationDegrees = 0
                    )
                )
                val deferred = scope.async<File?>(Dispatchers.IO) {
                    transcodeMutex.withLock {
                        val outFile = videoTranscoder.transcodeToFit(
                            uri = entry.uri,
                            itemId = entry.dto.id,
                            srcW = entry.dto.width,
                            srcH = entry.dto.height,
                            caps = caps,
                            maxHeightOverride = maxHeightOverride,
                            targetBitrateOverride = targetBitrateOverride,
                            extraRotationDegrees = extraRot,
                            onProgress = { pct ->
                                Log.d(TAG, "DLNA bg transcode ${entry.dto.id}: $pct%")
                            }
                        )
                        if (outFile != null) {
                            val (newSize, newBitrate) = videoTranscoder.probeTranscodedBitrateAndSize(outFile, entry.dto.durationMs)
                            mediaRegistry[entry.dto.id] = RegisteredMedia(
                                id = entry.dto.id,
                                uri = entry.uri,
                                mimeType = "video/mp4",
                                type = MediaType.VIDEO,
                                fileSizeBytes = newSize,
                                localFile = outFile
                            )
                            _state.update { st ->
                                val newQueue = st.queueEntries.map { qe ->
                                    if (qe.dto.id == entry.dto.id) {
                                        qe.copy(
                                            dto = qe.dto.copy(
                                                width = tw,
                                                height = th,
                                                mimeType = "video/mp4",
                                                fileSizeBytes = newSize,
                                                bitrateBps = newBitrate,
                                                rotationDegrees = 0
                                            )
                                        )
                                    } else qe
                                }
                                st.copy(
                                    queueEntries = newQueue,
                                    compiledSlides = CollageQueueCompiler.compile(newQueue.map { it.dto }, st.config),
                                    optimizedVideoIds = st.optimizedVideoIds + entry.dto.id,
                                    rotatedVideoIds = if (extraRot != 0) st.rotatedVideoIds + entry.dto.id else st.rotatedVideoIds
                                )
                            }
                        }
                        outFile
                    }
                }
                mediaRegistry[entry.dto.id] = RegisteredMedia(
                    id = entry.dto.id,
                    uri = entry.uri,
                    mimeType = "video/mp4",
                    type = MediaType.VIDEO,
                    fileSizeBytes = entry.dto.fileSizeBytes,
                    pendingReady = deferred
                )
            }
        }
        return updated
    }

    /**
     * Checks each video against the connected TV's [CastMessage.DeviceCapabilities].
     * - If the starting item is an oversized video, transcodes it immediately with live progress.
     * - For later oversized videos in a mixed queue, starts background transcoding and attaches
     *   a [RegisteredMedia.pendingReady] deferred so [MediaHttpServer] never serves raw unplayable 4K.
     */
    private suspend fun prepareEntriesForTv(
        entries: List<LocalMediaEntry>,
        caps: CastMessage.DeviceCapabilities?,
        forceInlineFirst: Boolean = true
    ): List<LocalMediaEntry> {
        if (caps == null) return entries
        val updated = entries.toMutableList()
        val firstNeedsTranscode = forceInlineFirst &&
            entries.firstOrNull()?.let { videoTranscoder.needsTranscode(it.dto, caps) } == true

        for (i in entries.indices) {
            val entry = entries[i]
            if (entry.dto.type == MediaType.VIDEO && !videoTranscoder.needsTranscode(entry.dto, caps)) {
                Log.i(
                    TAG,
                    "4K/Direct OK for ${entry.dto.id} (${entry.dto.width}x${entry.dto.height}) — TV supports ${caps.maxVideoWidth}x${caps.maxVideoHeight}"
                )
                continue
            }
            if (!videoTranscoder.needsTranscode(entry.dto, caps)) continue
            val (tw, th) = videoTranscoder.computeTargetDimensions(
                srcW = entry.dto.width,
                srcH = entry.dto.height,
                caps = caps
            )
            Log.i(TAG, "Transcoding ${entry.dto.id} to ${tw}x$th @ 12 Mbps for ${caps.deviceName}")

            if (i == 0 && firstNeedsTranscode) {
                _state.update {
                    it.copy(
                        isScanningMedia = true,
                        statusMessage = "Optimizing 4K video for ${caps.deviceName} (${tw}×${th})… 0%"
                    )
                }
                val outFile = videoTranscoder.transcodeToFit(
                    uri = entry.uri,
                    itemId = entry.dto.id,
                    srcW = entry.dto.width,
                    srcH = entry.dto.height,
                    caps = caps,
                    onProgress = { pct ->
                        _state.update {
                            it.copy(
                                isScanningMedia = true,
                                statusMessage = "Optimizing 4K video for ${caps.deviceName} (${tw}×${th})… $pct%"
                            )
                        }
                    }
                )
                if (outFile != null) {
                    val (newSize, newBitrate) = videoTranscoder.probeTranscodedBitrateAndSize(outFile, entry.dto.durationMs)
                    val newDto = entry.dto.copy(
                        width = tw,
                        height = th,
                        mimeType = "video/mp4",
                        fileSizeBytes = newSize,
                        bitrateBps = newBitrate
                    )
                    updated[i] = entry.copy(dto = newDto)
                    _state.update { it.copy(optimizedVideoIds = it.optimizedVideoIds + entry.dto.id) }
                    mediaRegistry[entry.dto.id] = RegisteredMedia(
                        id = entry.dto.id,
                        uri = entry.uri,
                        mimeType = "video/mp4",
                        type = MediaType.VIDEO,
                        fileSizeBytes = newSize,
                        localFile = outFile
                    )
                }
            } else {
                // Immediately report target 1080p metadata so TV doesn't assume raw 56 Mbps while awaiting transcode
                updated[i] = entry.copy(
                    dto = entry.dto.copy(
                        width = tw,
                        height = th,
                        mimeType = "video/mp4",
                        bitrateBps = VideoTranscoder.TARGET_1080P_BITRATE_BPS.toLong()
                    )
                )
                // Serialize background transcodes 1-by-1 to avoid contending on the single hardware encoder
                val deferred = scope.async<File?>(Dispatchers.IO) {
                    transcodeMutex.withLock {
                        val outFile = videoTranscoder.transcodeToFit(
                            uri = entry.uri,
                            itemId = entry.dto.id,
                            srcW = entry.dto.width,
                            srcH = entry.dto.height,
                            caps = caps,
                            onProgress = { pct ->
                                Log.d(TAG, "Background transcode ${entry.dto.id}: $pct%")
                            }
                        )
                        if (outFile != null) {
                            val (newSize, newBitrate) = videoTranscoder.probeTranscodedBitrateAndSize(outFile, entry.dto.durationMs)
                            mediaRegistry[entry.dto.id] = RegisteredMedia(
                                id = entry.dto.id,
                                uri = entry.uri,
                                mimeType = "video/mp4",
                                type = MediaType.VIDEO,
                                fileSizeBytes = newSize,
                                localFile = outFile
                            )
                            _state.update { st ->
                                val newQueue = st.queueEntries.map { qe ->
                                    if (qe.dto.id == entry.dto.id) {
                                        qe.copy(
                                            dto = qe.dto.copy(
                                                width = tw,
                                                height = th,
                                                mimeType = "video/mp4",
                                                fileSizeBytes = newSize,
                                                bitrateBps = newBitrate
                                            )
                                        )
                                    } else qe
                                }
                                st.copy(
                                    queueEntries = newQueue,
                                    compiledSlides = CollageQueueCompiler.compile(newQueue.map { it.dto }, st.config),
                                    optimizedVideoIds = st.optimizedVideoIds + entry.dto.id
                                )
                            }
                        }
                        outFile
                    }
                }
                mediaRegistry[entry.dto.id] = RegisteredMedia(
                    id = entry.dto.id,
                    uri = entry.uri,
                    mimeType = "video/mp4",
                    type = MediaType.VIDEO,
                    fileSizeBytes = entry.dto.fileSizeBytes,
                    pendingReady = deferred
                )
            }
        }

        val finalCompiled = CollageQueueCompiler.compile(updated.map { it.dto }, _state.value.config)
        _state.update { it.copy(queueEntries = updated, compiledSlides = finalCompiled) }
        return updated
    }

    private fun sendCommand(cmd: CastMessage.PlaybackCommand) {
        scope.launch { wsClient.send(cmd) }
    }

    private suspend fun pushQueueManifest(
        entries: List<LocalMediaEntry>,
        config: SlideshowConfig,
        startSlideIndex: Int
    ) {
        wsClient.send(
            CastMessage.QueueManifest(
                sessionId = sessionId,
                items = entries.map { it.dto },
                startSlideIndex = startSlideIndex,
                config = config
            )
        )
    }

    private suspend fun extractEntries(uris: List<Uri>): List<LocalMediaEntry> {
        val semaphore = Semaphore(4)
        return uris.map { uri ->
            scope.async(Dispatchers.IO) {
                semaphore.withPermit { metadataExtractor.extract(uri) }
            }
        }.awaitAll().filterNotNull()
    }

    private fun registerEntries(entries: List<LocalMediaEntry>, clearFirst: Boolean) {
        if (clearFirst) {
            mediaRegistry.clear()
            originalVideoRegistry.clear()
        }
        for (entry in entries) {
            val reg = RegisteredMedia(
                id = entry.dto.id,
                uri = entry.uri,
                mimeType = entry.dto.mimeType,
                type = entry.dto.type,
                fileSizeBytes = entry.dto.fileSizeBytes
            )
            mediaRegistry[entry.dto.id] = reg
            if (entry.dto.type == MediaType.VIDEO) {
                originalVideoRegistry[entry.dto.id] = reg
            }
        }
    }

    private fun enrichFocalPointsAsync(entries: List<LocalMediaEntry>) {
        val photos = entries.filter { it.dto.type == MediaType.IMAGE }
        if (photos.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            val semaphore = Semaphore(2)
            val updates = HashMap<String, Pair<Float, Float>>()
            photos.map { entry ->
                async {
                    semaphore.withPermit {
                        val fp = faceAnalyzer.detectFocalPoint(entry.uri)
                        synchronized(updates) {
                            updates[entry.dto.id] = fp.x to fp.y
                        }
                    }
                }
            }.awaitAll()

            if (updates.isEmpty() || !_state.value.isSessionActive) return@launch
            val current = _state.value.queueEntries
            val enriched = current.map { entry ->
                val fp = updates[entry.dto.id]
                if (fp != null) {
                    entry.copy(dto = entry.dto.copy(focalPointX = fp.first, focalPointY = fp.second))
                } else {
                    entry
                }
            }
            val compiled = CollageQueueCompiler.compile(enriched.map { it.dto }, _state.value.config)
            _state.update { it.copy(queueEntries = enriched, compiledSlides = compiled) }
            Log.i(TAG, "Offline ML Kit focal points enriched for ${updates.size} photos")
        }
    }

    private companion object {
        const val TAG = "CastSessionController"
    }
}
