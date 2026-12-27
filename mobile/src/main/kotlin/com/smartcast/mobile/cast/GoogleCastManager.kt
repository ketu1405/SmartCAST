package com.smartcast.mobile.cast

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastDevice
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.smartcast.mobile.discovery.DiscoveredTv
import com.smartcast.mobile.discovery.TvProtocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

data class GoogleCastPlaybackStatus(
    val positionMs: Long,
    val durationMs: Long,
    val isPlaying: Boolean,
    val isBuffering: Boolean,
    val isIdle: Boolean,
    val finished: Boolean
)

/**
 * Discovers and controls Google Cast–enabled TVs (Chromecast, TCL, Vu, Hisense, Sony,
 * Google TV without `:tv` installed) using the official Cast sender SDK and MediaRouter.
 *
 * Designed to degrade gracefully if a phone lacks Google Play Services.
 */
class GoogleCastManager(private val appContext: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val routeMap = ConcurrentHashMap<String, MediaRouter.RouteInfo>()
    private val tvMap = LinkedHashMap<String, DiscoveredTv>()

    private val _discoveredTvs = MutableStateFlow<List<DiscoveredTv>>(emptyList())
    val discoveredTvs: StateFlow<List<DiscoveredTv>> = _discoveredTvs.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    /** Invoked on the main thread when the active Cast video finishes naturally. */
    @Volatile
    var onActiveVideoFinished: ((String) -> Unit)? = null

    @Volatile
    private var activeContentId: String? = null
    @Volatile
    private var activeIsVideo: Boolean = false
    @Volatile
    private var sawPlayingForActiveVideo: Boolean = false
    @Volatile
    private var firedFinishedForContentId: String? = null
    private var registeredClient: RemoteMediaClient? = null

    @Volatile
    private var castContext: CastContext? = null
    @Volatile
    private var mediaRouter: MediaRouter? = null
    @Volatile
    private var routeSelector: MediaRouteSelector? = null
    @Volatile
    private var pendingSessionWaiter: CompletableDeferred<CastSession?>? = null
    private var isCallbackRegistered = false

    private val remoteCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            val remote = registeredClient ?: return
            if (!activeIsVideo) return
            val contentId = activeContentId ?: return
            val status = remote.mediaStatus ?: return
            val state = status.playerState
            val idleReason = status.idleReason

            if (state == MediaStatus.PLAYER_STATE_PLAYING ||
                state == MediaStatus.PLAYER_STATE_BUFFERING ||
                state == MediaStatus.PLAYER_STATE_LOADING
            ) {
                sawPlayingForActiveVideo = true
                return
            }

            if (state == MediaStatus.PLAYER_STATE_IDLE) {
                val naturalEnd = idleReason == MediaStatus.IDLE_REASON_FINISHED ||
                    (sawPlayingForActiveVideo &&
                        idleReason != MediaStatus.IDLE_REASON_CANCELED &&
                        idleReason != MediaStatus.IDLE_REASON_INTERRUPTED &&
                        idleReason != MediaStatus.IDLE_REASON_ERROR)
                if (naturalEnd && firedFinishedForContentId != contentId) {
                    firedFinishedForContentId = contentId
                    Log.i(TAG, "Cast video finished naturally (idleReason=$idleReason) id=$contentId")
                    onActiveVideoFinished?.invoke(contentId)
                }
            }
        }
    }

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) = Unit

        override fun onSessionStarted(session: CastSession, sessionId: String) {
            Log.i(TAG, "Cast session started: ${session.castDevice?.friendlyName}")
            attachRemoteCallback(session.remoteMediaClient)
            pendingSessionWaiter?.complete(session)
        }

        override fun onSessionStartFailed(session: CastSession, error: Int) {
            Log.w(TAG, "Cast session start failed: error=$error")
            pendingSessionWaiter?.complete(null)
        }

        override fun onSessionEnding(session: CastSession) {
            detachRemoteCallback()
        }

        override fun onSessionEnded(session: CastSession, error: Int) {
            Log.i(TAG, "Cast session ended: error=$error")
            detachRemoteCallback()
        }

        override fun onSessionResuming(session: CastSession, sessionId: String) = Unit

        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
            attachRemoteCallback(session.remoteMediaClient)
            pendingSessionWaiter?.complete(session)
        }

        override fun onSessionResumeFailed(session: CastSession, error: Int) {
            pendingSessionWaiter?.complete(null)
        }

        override fun onSessionSuspended(session: CastSession, reason: Int) = Unit
    }

    private val routeCallback = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) {
            upsertRoute(route)
        }

        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) {
            upsertRoute(route)
        }

        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) {
            val id = buildTvId(route)
            routeMap.remove(id)
            synchronized(this@GoogleCastManager) {
                tvMap.remove(id)
                _discoveredTvs.value = tvMap.values.toList()
            }
        }
    }

    fun startDiscovery() {
        runOnMain {
            if (!ensureInitialized()) return@runOnMain
            val router = mediaRouter ?: return@runOnMain
            val selector = routeSelector ?: return@runOnMain
            if (!isCallbackRegistered) {
                router.addCallback(
                    selector,
                    routeCallback,
                    MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY or
                        MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN
                )
                isCallbackRegistered = true
            }
            _isSearching.value = true
            router.routes.forEach { route ->
                if (!route.isDefault && route.matchesSelector(selector)) {
                    upsertRoute(route)
                }
            }
        }
    }

    fun stopDiscovery() {
        runOnMain {
            if (isCallbackRegistered) {
                runCatching { mediaRouter?.removeCallback(routeCallback) }
                isCallbackRegistered = false
            }
            _isSearching.value = false
        }
    }

    suspend fun connectToRoute(tvId: String, timeoutMs: Long = 12_000L): CastSession? {
        return withContext(Dispatchers.Main.immediate) {
            if (!ensureInitialized()) return@withContext null
            val ctx = castContext ?: return@withContext null
            val router = mediaRouter ?: return@withContext null
            val targetRoute = routeMap[tvId] ?: router.routes.firstOrNull { buildTvId(it) == tvId }
                ?: return@withContext null

            val existing = ctx.sessionManager.currentCastSession
            if (existing != null && existing.isConnected && existing.castDevice?.deviceId != null) {
                val existingDevice = existing.castDevice
                if (existingDevice?.friendlyName == targetRoute.name) {
                    attachRemoteCallback(existing.remoteMediaClient)
                    return@withContext existing
                }
                ctx.sessionManager.endCurrentSession(true)
            }

            val waiter = CompletableDeferred<CastSession?>()
            pendingSessionWaiter = waiter
            Log.i(TAG, "Selecting Google Cast route: ${targetRoute.name} ($tvId)")
            router.selectRoute(targetRoute)

            val session = withTimeoutOrNull(timeoutMs) { waiter.await() }
            pendingSessionWaiter = null
            if (session != null && session.isConnected) {
                attachRemoteCallback(session.remoteMediaClient)
                session
            } else {
                null
            }
        }
    }

    suspend fun loadMedia(
        mediaUrl: String,
        contentType: String,
        title: String,
        isVideo: Boolean,
        durationMs: Long? = null
    ): Boolean = withContext(Dispatchers.Main.immediate) {
        val remote = currentRemoteClient() ?: return@withContext false
        attachRemoteCallback(remote)

        // Reset finish-detection tracking BEFORE issuing the new load
        activeContentId = mediaUrl
        activeIsVideo = isVideo
        sawPlayingForActiveVideo = false
        firedFinishedForContentId = null

        val metadata = MediaMetadata(
            if (isVideo) MediaMetadata.MEDIA_TYPE_MOVIE else MediaMetadata.MEDIA_TYPE_PHOTO
        ).apply {
            putString(MediaMetadata.KEY_TITLE, title)
        }

        val infoBuilder = MediaInfo.Builder(mediaUrl)
            .setStreamType(if (isVideo) MediaInfo.STREAM_TYPE_BUFFERED else MediaInfo.STREAM_TYPE_NONE)
            .setContentType(contentType)
            .setMetadata(metadata)
        if (isVideo && durationMs != null && durationMs > 0L) {
            infoBuilder.setStreamDuration(durationMs)
        }

        val request = MediaLoadRequestData.Builder()
            .setMediaInfo(infoBuilder.build())
            .setAutoplay(true)
            .build()

        // Guard against receivers that display an image without promptly replying to load()
        val result = withTimeoutOrNull(8_000L) {
            suspendCancellableCoroutine<Boolean> { cont ->
                remote.load(request).setResultCallback { loadResult ->
                    if (!loadResult.status.isSuccess) {
                        Log.w(
                            TAG,
                            "Cast load status: code=${loadResult.status.statusCode} msg=${loadResult.status.statusMessage}"
                        )
                    }
                    if (cont.isActive) cont.resume(loadResult.status.isSuccess)
                }
            }
        }
        result ?: (!isVideo) // For photos, treat slow ACK after send as likely displayed so slideshow keeps advancing
    }

    suspend fun play(): Boolean = withContext(Dispatchers.Main.immediate) {
        val remote = currentRemoteClient() ?: return@withContext false
        remote.play()
        true
    }

    suspend fun pause(): Boolean = withContext(Dispatchers.Main.immediate) {
        val remote = currentRemoteClient() ?: return@withContext false
        remote.pause()
        true
    }

    suspend fun seekTo(positionMs: Long): Boolean = withContext(Dispatchers.Main.immediate) {
        val remote = currentRemoteClient() ?: return@withContext false
        val opts = MediaSeekOptions.Builder()
            .setPosition(positionMs.coerceAtLeast(0L))
            .build()
        remote.seek(opts)
        true
    }

    suspend fun getPlaybackStatus(): GoogleCastPlaybackStatus? = withContext(Dispatchers.Main.immediate) {
        val remote = currentRemoteClient() ?: return@withContext null
        val status = remote.mediaStatus ?: return@withContext null
        val playerState = status.playerState
        val idleReason = status.idleReason
        val durationMs = remote.streamDuration.takeIf { it > 0L } ?: 0L
        val posMs = remote.approximateStreamPosition.coerceAtLeast(0L)
        if (activeIsVideo && (playerState == MediaStatus.PLAYER_STATE_PLAYING ||
                playerState == MediaStatus.PLAYER_STATE_BUFFERING ||
                playerState == MediaStatus.PLAYER_STATE_LOADING)
        ) {
            sawPlayingForActiveVideo = true
        }
        val isIdle = playerState == MediaStatus.PLAYER_STATE_IDLE
        val finished = activeIsVideo && isIdle && (
            idleReason == MediaStatus.IDLE_REASON_FINISHED ||
                (sawPlayingForActiveVideo &&
                    idleReason != MediaStatus.IDLE_REASON_CANCELED &&
                    idleReason != MediaStatus.IDLE_REASON_INTERRUPTED &&
                    idleReason != MediaStatus.IDLE_REASON_ERROR)
            )
        GoogleCastPlaybackStatus(
            positionMs = posMs,
            durationMs = durationMs,
            isPlaying = playerState == MediaStatus.PLAYER_STATE_PLAYING ||
                playerState == MediaStatus.PLAYER_STATE_BUFFERING ||
                playerState == MediaStatus.PLAYER_STATE_LOADING,
            isBuffering = playerState == MediaStatus.PLAYER_STATE_BUFFERING ||
                playerState == MediaStatus.PLAYER_STATE_LOADING,
            isIdle = isIdle,
            finished = finished
        )
    }

    suspend fun stopAndDisconnect() = withContext(Dispatchers.Main.immediate) {
        pendingSessionWaiter?.complete(null)
        pendingSessionWaiter = null
        activeContentId = null
        activeIsVideo = false
        sawPlayingForActiveVideo = false
        firedFinishedForContentId = null
        detachRemoteCallback()
        runCatching {
            currentRemoteClient()?.stop()
            castContext?.sessionManager?.endCurrentSession(true)
        }
    }

    private fun attachRemoteCallback(client: RemoteMediaClient?) {
        if (client === registeredClient) return
        detachRemoteCallback()
        if (client != null) {
            client.registerCallback(remoteCallback)
            registeredClient = client
        }
    }

    private fun detachRemoteCallback() {
        registeredClient?.let { runCatching { it.unregisterCallback(remoteCallback) } }
        registeredClient = null
    }

    private fun currentRemoteClient(): RemoteMediaClient? {
        return castContext?.sessionManager?.currentCastSession?.remoteMediaClient
    }

    private fun ensureInitialized(): Boolean {
        if (castContext != null && mediaRouter != null && routeSelector != null) return true
        return runCatching {
            val ctx = CastContext.getSharedInstance(appContext)
            val router = MediaRouter.getInstance(appContext)
            val selector = MediaRouteSelector.Builder()
                .addControlCategory(
                    CastMediaControlIntent.categoryForCast(
                        CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID
                    )
                )
                .build()
            ctx.sessionManager.addSessionManagerListener(sessionListener, CastSession::class.java)
            castContext = ctx
            mediaRouter = router
            routeSelector = selector
            true
        }.onFailure { err ->
            Log.w(TAG, "Google Cast SDK unavailable on this device: ${err.message}")
        }.getOrDefault(false)
    }

    private fun upsertRoute(route: MediaRouter.RouteInfo) {
        if (route.isDefault || !route.isEnabled) return
        val selector = routeSelector ?: return
        if (!route.matchesSelector(selector)) return

        val device = CastDevice.getFromBundle(route.extras)
        val id = buildTvId(route)
        routeMap[id] = route

        val model = device?.modelName.orEmpty()
        val desc = route.description.orEmpty()
        val host = device?.inetAddress?.hostAddress ?: ""
        val port = device?.servicePort ?: 8009
        val likely4k = listOf("Ultra", "4K", "Google TV", "OLED", "QLED", "BRAVIA", "TCL", "Hisense", "C8", "Q8")
            .any { token ->
                model.contains(token, ignoreCase = true) ||
                    route.name.contains(token, ignoreCase = true) ||
                    desc.contains(token, ignoreCase = true)
            }

        val tv = DiscoveredTv(
            id = id,
            name = route.name,
            model = model,
            host = host.ifBlank { "google-cast" },
            port = port,
            maxWidth = if (likely4k) 3840 else 1920,
            maxHeight = if (likely4k) 2160 else 1080,
            supportsHevc = likely4k,
            supportsHdr10 = false,
            freeStorageMb = 0L,
            serviceName = route.id,
            protocol = TvProtocol.GOOGLE_CAST,
            manufacturer = desc.ifBlank { model }
        )

        synchronized(this) {
            tvMap[id] = tv
            _discoveredTvs.value = tvMap.values.toList()
        }
        Log.i(TAG, "Discovered Google Cast TV: ${tv.name} ($model) host=$host")
    }

    private fun buildTvId(route: MediaRouter.RouteInfo): String {
        val deviceId = CastDevice.getFromBundle(route.extras)?.deviceId
        return "gcast_${deviceId?.takeIf { it.isNotBlank() } ?: route.id}"
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private companion object {
        const val TAG = "GoogleCastManager"
    }
}
