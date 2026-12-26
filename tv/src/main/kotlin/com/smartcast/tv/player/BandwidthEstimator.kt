package com.smartcast.tv.player

import android.util.Log
import com.smartcast.protocol.ProtocolConstants
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Measures real LAN throughput from the mobile embedded HTTP server and maintains
 * an Exponential Moving Average (`alpha = 0.30`) across steady-state transfers.
 */
class BandwidthEstimator {

    private val httpClient = HttpClient(CIO)

    private val _measuredLanBps = MutableStateFlow(DEFAULT_INITIAL_BPS)
    val measuredLanBps: StateFlow<Long> = _measuredLanBps.asStateFlow()

    val measuredLanMbps: Float
        get() = (_measuredLanBps.value / 1_000_000f)

    @Volatile
    private var hasSeeded = false

    suspend fun runBenchmark(
        mediaBaseUrl: String,
        sessionToken: String,
        probeBytes: Int = ProtocolConstants.BENCHMARK_DEFAULT_BYTES
    ): Long = withContext(Dispatchers.IO) {
        val url = "${mediaBaseUrl.trimEnd('/')}${ProtocolConstants.BENCHMARK_PATH_PREFIX}/$probeBytes"
        runCatching {
            val buffer = ByteArray(64 * 1024)
            var totalBytes = 0L
            var firstByteNanos = 0L
            httpClient.prepareGet(url) {
                header(ProtocolConstants.HEADER_SESSION_TOKEN, sessionToken)
                header("Cache-Control", "no-store")
            }.execute { response ->
                val channel = response.bodyAsChannel()
                while (true) {
                    val read = channel.readAvailable(buffer, 0, buffer.size)
                    if (read <= 0) break
                    if (firstByteNanos == 0L) {
                        firstByteNanos = System.nanoTime()
                    }
                    totalBytes += read
                }
            }
            if (firstByteNanos > 0L && totalBytes >= MIN_SAMPLE_BYTES) {
                val elapsedMs = ((System.nanoTime() - firstByteNanos) / 1_000_000L).coerceAtLeast(1L)
                val bps = (totalBytes * 8L * 1000L) / elapsedMs
                _measuredLanBps.value = bps.coerceIn(MIN_CLAMP_BPS, MAX_CLAMP_BPS)
                hasSeeded = true
                Log.i(TAG, "LAN benchmark complete: ${"%.1f".format(bps / 1_000_000.0)} Mbps ($totalBytes B in ${elapsedMs} ms)")
            }
            _measuredLanBps.value
        }.onFailure { err ->
            Log.w(TAG, "LAN benchmark failed: ${err.message}")
        }.getOrDefault(_measuredLanBps.value)
    }

    fun recordTransferSample(bytes: Long, durationMs: Long) {
        if (bytes < MIN_SAMPLE_BYTES || durationMs < MIN_SAMPLE_DURATION_MS) return
        val sampleBps = ((bytes * 8L * 1000L) / durationMs).coerceIn(MIN_CLAMP_BPS, MAX_CLAMP_BPS)
        val updated = if (!hasSeeded) {
            hasSeeded = true
            sampleBps
        } else {
            (EMA_ALPHA * sampleBps + (1.0 - EMA_ALPHA) * _measuredLanBps.value).toLong()
        }
        _measuredLanBps.value = updated
    }

    fun close() {
        runCatching { httpClient.close() }
    }

    private companion object {
        const val TAG = "BandwidthEstimator"
        const val DEFAULT_INITIAL_BPS = 50_000_000L // 50 Mbps neutral baseline before probe
        const val MIN_SAMPLE_BYTES = 512L * 1024L
        const val MIN_SAMPLE_DURATION_MS = 150L
        const val MIN_CLAMP_BPS = 2_000_000L
        const val MAX_CLAMP_BPS = 1_500_000_000L
        const val EMA_ALPHA = 0.30
    }
}
