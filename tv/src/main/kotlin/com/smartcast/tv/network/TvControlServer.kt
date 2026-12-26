package com.smartcast.tv.network

import android.util.Log
import com.smartcast.protocol.CastMessage
import com.smartcast.protocol.ProtocolConstants
import com.smartcast.protocol.ProtocolConstants.CastProtocolJson
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlin.time.Duration.Companion.milliseconds

/**
 * Embedded Ktor 3.6.x CIO WebSocket control server hosting `ws://<tv-ip>:<port>/ws/control`.
 * Includes a 60s disconnect grace window so transient Wi-Fi drops never kill active playback.
 */
class TvControlServer(private val scope: CoroutineScope) {

    private var server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null
    private var activeSession: WebSocketSession? = null
    private val sendMutex = Mutex()
    private var graceTimerJob: Job? = null

    private val _incomingMessages = MutableSharedFlow<CastMessage>(extraBufferCapacity = 64)
    val incomingMessages: SharedFlow<CastMessage> = _incomingMessages.asSharedFlow()

    private val _isClientConnected = MutableStateFlow(false)
    val isClientConnected: StateFlow<Boolean> = _isClientConnected.asStateFlow()

    private val _onGraceWindowExpired = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val onGraceWindowExpired: SharedFlow<Unit> = _onGraceWindowExpired.asSharedFlow()

    private val _boundPort = MutableStateFlow(0)
    val boundPort: StateFlow<Int> = _boundPort.asStateFlow()

    suspend fun start(): Int {
        server?.let {
            if (_boundPort.value > 0) return _boundPort.value
        }

        val created = embeddedServer(CIO, host = "0.0.0.0", port = 0) {
            install(WebSockets) {
                pingPeriod = ProtocolConstants.WS_PING_INTERVAL_MS.milliseconds
                timeout = ProtocolConstants.WS_TIMEOUT_MS.milliseconds
            }
            routing {
                webSocket(ProtocolConstants.WS_CONTROL_PATH) {
                    handleSession(this)
                }
            }
        }.start(wait = false)

        server = created
        val port = created.engine.resolvedConnectors().firstOrNull()?.port ?: 0
        _boundPort.value = port
        Log.i(TAG, "TvControlServer listening on port $port")
        return port
    }

    private suspend fun handleSession(session: WebSocketSession) {
        graceTimerJob?.cancel()
        graceTimerJob = null

        val previous = activeSession
        activeSession = session
        _isClientConnected.value = true
        if (previous != null && previous !== session) {
            runCatching {
                previous.close(CloseReason(CloseReason.Codes.NORMAL, "Replaced by new connection"))
            }
        }

        try {
            for (frame in session.incoming) {
                if (frame !is Frame.Text) continue
                val text = frame.readText()
                val decoded = runCatching {
                    CastProtocolJson.decodeFromString<CastMessage>(text)
                }.onFailure { err ->
                    Log.w(TAG, "Ignored malformed CastMessage: ${err.message}")
                }.getOrNull() ?: continue

                if (decoded is CastMessage.Ping) {
                    sendMessage(CastMessage.Pong(timestampMs = decoded.timestampMs))
                } else {
                    _incomingMessages.emit(decoded)
                }
            }
        } finally {
            if (activeSession === session) {
                activeSession = null
                _isClientConnected.value = false
                scheduleGraceWindowExpiry()
            }
        }
    }

    private fun scheduleGraceWindowExpiry() {
        graceTimerJob?.cancel()
        graceTimerJob = scope.launch {
            delay(ProtocolConstants.RECONNECT_GRACE_WINDOW_MS)
            if (!_isClientConnected.value) {
                _onGraceWindowExpired.emit(Unit)
            }
        }
    }

    suspend fun sendMessage(message: CastMessage) {
        val session = activeSession ?: return
        val payload = runCatching {
            CastProtocolJson.encodeToString<CastMessage>(message)
        }.getOrNull() ?: return

        sendMutex.withLock {
            runCatching {
                session.send(Frame.Text(payload))
            }.onFailure { err ->
                Log.w(TAG, "WS send failed: ${err.message}")
            }
        }
    }

    fun stop() {
        graceTimerJob?.cancel()
        graceTimerJob = null
        activeSession = null
        _isClientConnected.value = false
        runCatching {
            server?.stop(gracePeriodMillis = 250L, timeoutMillis = 1_000L)
        }
        server = null
        _boundPort.value = 0
    }

    private companion object {
        const val TAG = "TvControlServer"
    }
}
