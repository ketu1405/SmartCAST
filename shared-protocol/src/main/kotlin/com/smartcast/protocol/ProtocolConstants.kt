@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.smartcast.protocol

import kotlinx.serialization.json.Json

/**
 * Shared protocol constants for SmartCAST discovery, HTTP media streaming,
 * and bidirectional WebSocket control between `:mobile` and `:tv`.
 */
object ProtocolConstants {
    const val NSD_SERVICE_TYPE = "_cinecast._tcp."
    const val NSD_SERVICE_TYPE_NO_DOT = "_cinecast._tcp"
    const val PROTOCOL_VERSION = 1

    const val WS_CONTROL_PATH = "/ws/control"
    const val MEDIA_STREAM_PREFIX = "/media"
    const val PHOTO_THUMB_PREFIX = "/photo"
    const val BENCHMARK_PATH_PREFIX = "/benchmark"
    const val AUDIO_STREAM_PREFIX = "/audio"

    const val HEADER_SESSION_TOKEN = "X-CineCast-Token"
    const val QUERY_TOKEN = "token"

    const val BENCHMARK_DEFAULT_BYTES = 4 * 1024 * 1024
    const val WS_PING_INTERVAL_MS = 5_000L
    const val WS_TIMEOUT_MS = 15_000L
    const val RECONNECT_GRACE_WINDOW_MS = 60_000L

    /** Shared strict-yet-forward-compatible JSON serializer for both apps. */
    val CastProtocolJson: Json = Json {
        classDiscriminator = "type"
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }
}
