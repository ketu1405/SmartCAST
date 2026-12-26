package com.smartcast.mobile.service

import android.util.Log
import com.smartcast.protocol.CastMessage
import com.smartcast.protocol.ProtocolConstants
import com.smartcast.protocol.ProtocolConstants.CastProtocolJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.Frame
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlin.time.Duration.Companion.milliseconds

/**
 * Bidirectional auto-reconnecting Ktor 3.6.x CIO WebSocket client connecting to the TV
 * receiver's `/ws/control` endpoint with exponential backoff (`1s -> 2s -> 4s -> 8s`).
 */
class ControlWebSocketClient(private val scope: CoroutineScope) {

    private val client = HttpClient(CIO) {
        install(WebSockets) {
            pingIntervalMillis = ProtocolConstants.WS_PING_INTERVAL_MS
        }
    }

    private var connectionJob: Job? = null
    private var activeSession: DefaultClientWebSocketSession? = null
    private val sendMutex = Mutex()
    private var intentionalDisconnect = false

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _incomingMessages = MutableSharedFlow<CastMessage>(extraBufferCapacity = 64)
    val incomingMessages: SharedFlow<CastMessage> = _incomingMessages.asSharedFlow()

    fun connect(
        host: String,
        port: Int,
        helloProvider: () -> CastMessage.HelloHandshake,
        onConnected: suspend () -> Unit
    ) {
        disconnect()
        intentionalDisconnect = false
        val wsUrl = "ws://$host:$port${ProtocolConstants.WS_CONTROL_PATH}"

        connectionJob = scope.launch {
            var backoffMs = 1_000L
            while (isActive && !intentionalDisconnect) {
                var onConnectedJob: Job? = null
                try {
                    Log.i(TAG, "Connecting to $wsUrl")
                    val session = client.webSocketSession(wsUrl)
                    activeSession = session
                    _isConnected.value = true
                    backoffMs = 1_000L

                    // Immediately perform capability handshake and run onConnected()
                    // concurrently so incoming DeviceCapabilities frames are read right away.
                    send(helloProvider())
                    onConnectedJob = launch { onConnected() }

                    for (frame in session.incoming) {
                        if (frame !is Frame.Text) continue
                        val text = frame.readText()
                        val msg = runCatching {
                            CastProtocolJson.decodeFromString<CastMessage>(text)
                        }.getOrNull() ?: continue
                        _incomingMessages.emit(msg)
                    }
                } catch (t: Throwable) {
                    if (!intentionalDisconnect) {
                        Log.w(TAG, "WS disconnected (${t.message}), retrying in ${backoffMs}ms")
                    }
                } finally {
                    onConnectedJob?.cancel()
                    activeSession = null
                    _isConnected.value = false
                }

                if (!intentionalDisconnect && isActive) {
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2L).coerceAtMost(8_000L)
                }
            }
        }
    }

    suspend fun send(message: CastMessage) {
        val session = activeSession ?: return
        val encoded = runCatching {
            CastProtocolJson.encodeToString<CastMessage>(message)
        }.getOrNull() ?: return

        sendMutex.withLock {
            runCatching {
                session.send(Frame.Text(encoded))
            }.onFailure { err ->
                Log.w(TAG, "Failed sending WS frame: ${err.message}")
            }
        }
    }

    fun disconnect() {
        intentionalDisconnect = true
        connectionJob?.cancel()
        connectionJob = null
        val s = activeSession
        activeSession = null
        _isConnected.value = false
        if (s != null) {
            scope.launch {
                runCatching { s.close() }
            }
        }
    }

    fun close() {
        disconnect()
        runCatching { client.close() }
    }

    private companion object {
        const val TAG = "ControlWSClient"
    }
}
