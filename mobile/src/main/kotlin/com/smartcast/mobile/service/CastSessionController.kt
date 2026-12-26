package com.smartcast.mobile.service

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import com.smartcast.mobile.data.MobilePreferencesStore
import com.smartcast.mobile.data.SavedTvTarget
import com.smartcast.mobile.discovery.DiscoveredTv
import com.smartcast.mobile.discovery.TvNsdDiscovery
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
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
 */
class CastSessionController(private val appContext: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefsStore = MobilePreferencesStore(appContext)
    private val nsdDiscovery = TvNsdDiscovery(appContext, scope)
    private val metadataExtractor = MediaMetadataExtractor(appContext)
    private val faceAnalyzer = FaceFocalPointAnalyzer(appContext)
    private val folderScanner = SafFolderScanner(appContext)
    private val videoTranscoder = VideoTranscoder(appContext)

    private val mediaRegistry = ConcurrentHashMap<String, RegisteredMedia>()
    private val transcodeMutex = Mutex()
    private var sessionId: String = ""
    private var sessionToken: String = ""
    private var activeTarget: SavedTvTarget? = null
    @Volatile
    private var capabilitiesDeferred: CompletableDeferred<CastMessage.DeviceCapabilities>? = null

    private val httpServer = MediaHttpServer(
        context = appContext,
        mediaRegistry = mediaRegistry,
        sessionTokenProvider = { sessionToken }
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
                        config = if (!it.isSessionActive) prefs.slideshowConfig else it.config
                    )
                }
            }
        }
        scope.launch {
            nsdDiscovery.discoveredTvs.collect { list ->
                _state.update { it.copy(discoveredTvs = list) }
            }
        }
        scope.launch {
            nsdDiscovery.isSearching.collect { searching ->
                _state.update { it.copy(isSearching = searching) }
            }
        }
        scope.launch {
            wsClient.isConnected.collect { connected ->
                _state.update { it.copy(isConnected = connected) }
            }
        }
        scope.launch {
            wsClient.incomingMessages.collect { msg ->
                when (msg) {
                    is CastMessage.DeviceCapabilities -> {
                        _state.update { it.copy(tvCapabilities = msg) }
                        capabilitiesDeferred?.complete(msg)
                    }

                    is CastMessage.TvPlaybackState -> {
                        _state.update { it.copy(tvState = msg) }
                    }

                    is CastMessage.ProtocolError -> {
                        _state.update { it.copy(statusMessage = msg.message) }
                    }

                    else -> Unit
                }
            }
        }
        nsdDiscovery.startDiscovery()
    }

    fun refreshDiscovery() {
        nsdDiscovery.stopDiscovery()
        nsdDiscovery.startDiscovery()
    }

    fun setAutoCastLastTv(enabled: Boolean) {
        scope.launch { prefsStore.setAutoCastLastTv(enabled) }
    }

    fun startCastingToTv(
        target: SavedTvTarget,
        uris: List<Uri>,
        presetOverride: MoodPreset? = null
    ) {
        scope.launch {
            if (uris.isEmpty()) return@launch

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
                    connectedTvName = target.name,
                    isSessionActive = true,
                    isScanningMedia = true,
                    config = config,
                    tvCapabilities = null,
                    optimizedVideoIds = emptySet(),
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

            // Enrich photo focal points offline via bundled ML Kit in background without blocking cast start
            enrichFocalPointsAsync(entries)
        }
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
                ?: _state.value.discoveredTvs.firstOrNull { it.id == _state.value.lastTv?.id }
                    ?.let { SavedTvTarget(it.id, it.name, it.host, it.port) }
                ?: _state.value.discoveredTvs.firstOrNull()
                    ?.let { SavedTvTarget(it.id, it.name, it.host, it.port) }
                ?: _state.value.lastTv

            if (chosen == null) {
                _state.update {
                    it.copy(isScanningMedia = false, statusMessage = "No SmartCAST TV found on Wi-Fi")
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
                val preparedAdded = prepareEntriesForTv(added, _state.value.tvCapabilities, forceInlineFirst = false)
                val combined = _state.value.queueEntries + preparedAdded
                val compiled = CollageQueueCompiler.compile(combined.map { it.dto }, _state.value.config)
                _state.update {
                    it.copy(
                        queueEntries = combined,
                        compiledSlides = compiled,
                        isScanningMedia = false,
                        statusMessage = null
                    )
                }
                pushQueueManifest(combined, _state.value.config, _state.value.tvState.currentSlideIndex)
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
        _state.update { it.copy(queueEntries = mutable, compiledSlides = compiled) }
        scope.launch {
            pushQueueManifest(mutable, _state.value.config, _state.value.tvState.currentSlideIndex)
        }
    }

    fun applyConfig(newConfig: SlideshowConfig) {
        val recompiled = CollageQueueCompiler.compile(
            _state.value.queueEntries.map { it.dto },
            newConfig
        )
        _state.update { it.copy(config = newConfig, compiledSlides = recompiled) }
        scope.launch {
            prefsStore.saveSlideshowConfig(newConfig)
            wsClient.send(CastMessage.PlaybackCommand.updateConfig(newConfig))
        }
    }

    fun applyPreset(preset: MoodPreset) {
        applyConfig(SlideshowConfig.fromPreset(preset))
    }

    fun togglePlayPause() {
        val cmd = if (_state.value.tvState.isPlaying) {
            CastMessage.PlaybackCommand.pause()
        } else {
            CastMessage.PlaybackCommand.play()
        }
        sendCommand(cmd)
    }

    fun nextSlide() = sendCommand(CastMessage.PlaybackCommand.next())
    fun prevSlide() = sendCommand(CastMessage.PlaybackCommand.prev())
    fun jumpToSlide(index: Int) = sendCommand(CastMessage.PlaybackCommand.jumpToIndex(index))
    fun seekToMs(ms: Long) = sendCommand(CastMessage.PlaybackCommand.seekMs(ms))

    fun toggleSpotlight(tileId: String) {
        val active = _state.value.tvState.activeSpotlightTileId
        if (active == tileId) {
            sendCommand(CastMessage.PlaybackCommand.clearSpotlight())
        } else {
            sendCommand(CastMessage.PlaybackCommand.spotlightTile(tileId))
        }
    }

    fun clearSpotlight() = sendCommand(CastMessage.PlaybackCommand.clearSpotlight())

    fun sendZoomPan(scale: Float, offsetX: Float, offsetY: Float) =
        sendCommand(CastMessage.PlaybackCommand.zoomPanTransform(scale, offsetX, offsetY))

    fun sendRotate90() = sendCommand(CastMessage.PlaybackCommand.rotate90(90))

    fun stopSession() {
        scope.launch {
            wsClient.send(CastMessage.PlaybackCommand.stopSession())
            wsClient.disconnect()
            httpServer.stop()
            mediaRegistry.clear()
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
                    statusMessage = null
                )
            }
        }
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
        if (clearFirst) mediaRegistry.clear()
        for (entry in entries) {
            mediaRegistry[entry.dto.id] = RegisteredMedia(
                id = entry.dto.id,
                uri = entry.uri,
                mimeType = entry.dto.mimeType,
                type = entry.dto.type,
                fileSizeBytes = entry.dto.fileSizeBytes
            )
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
