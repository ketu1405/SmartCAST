@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.smartcast.tv.player

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import com.smartcast.protocol.BufferPolicy
import com.smartcast.protocol.MediaItemDto
import com.smartcast.protocol.ProtocolConstants
import com.smartcast.protocol.SlideshowConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.min

/**
 * Configures Media3 1.11.x ExoPlayer with generous 15–30s LAN buffers, selects between
 * Instant Stream and Smart Pre-Buffer Mode, and executes cancellable head-start caching.
 */
class AdaptiveBufferManager(
    private val context: Context,
    private val videoCache: RollingLruVideoCache,
    private val bandwidthEstimator: BandwidthEstimator
) {

    fun createExoPlayer(): ExoPlayer {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memoryClassMb = am?.memoryClass ?: 192
        val targetBufferBytes = if (memoryClassMb <= 192) {
            64 * 1024 * 1024 // Fire TV Stick 1–1.5 GB safe
        } else {
            128 * 1024 * 1024
        }

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                MIN_BUFFER_MS,
                MAX_BUFFER_MS,
                BUFFER_FOR_PLAYBACK_MS,
                BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            )
            .setBackBuffer(BACK_BUFFER_MS, true)
            .setPrioritizeTimeOverSizeThresholds(false)
            .setTargetBufferBytes(targetBufferBytes)
            .build()

        // Keep strict hardware decoding so 1080p Fire Sticks never fall back to choppy CPU 4K decoding
        val renderersFactory = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(false)

        return ExoPlayer.Builder(context, renderersFactory)
            .setLoadControl(loadControl)
            .build()
    }

    fun buildDataSourceFactory(sessionToken: String): DataSource.Factory {
        val httpFactory = buildHttpDataSourceFactory(sessionToken)
        val cache = videoCache.getOrCreateCache() ?: return httpFactory
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(httpFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    private fun buildHttpDataSourceFactory(sessionToken: String): DefaultHttpDataSource.Factory {
        val headers = if (sessionToken.isNotBlank()) {
            mapOf(ProtocolConstants.HEADER_SESSION_TOKEN to sessionToken)
        } else {
            emptyMap()
        }
        return DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(headers)
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(60_000)
            .setAllowCrossProtocolRedirects(true)
    }

    /**
     * Switches to Smart Pre-Buffer Mode whenever `videoBitrateBps > measuredLanBps * 0.85`
     * or when `PREBUFFER_ALWAYS` is requested (and disk cache is available).
     */
    fun shouldUsePreBuffer(
        item: MediaItemDto,
        config: SlideshowConfig,
        measuredLanBps: Long
    ): Boolean {
        if (!videoCache.isDiskCacheEnabled || videoCache.cacheCapMb.value <= 0L) return false
        if (config.bufferPolicy == BufferPolicy.PREBUFFER_ALWAYS) return true
        val videoBitrate = item.bitrateBps ?: return false
        return videoBitrate > (measuredLanBps * PREBUFFER_BITRATE_RATIO).toLong()
    }

    fun calculateTargetPreBufferBytes(
        item: MediaItemDto,
        measuredLanBps: Long
    ): Long {
        val capBytes = videoCache.cacheCapMb.value * RollingLruVideoCache.BYTES_PER_MB
        if (capBytes <= 0L) return 0L

        val fileSize = item.fileSizeBytes
        val durationMs = item.durationMs ?: 0L
        val shortClipLimit = min(150L * RollingLruVideoCache.BYTES_PER_MB, (capBytes * 0.40).toLong())
        if (fileSize in 1L..shortClipLimit && durationMs in 1L..60_000L) {
            return fileSize
        }

        val requiredBps = ((item.bitrateBps ?: 25_000_000L).coerceAtLeast(1L) * 1.25)
        val ratio = (1.0 - (measuredLanBps.toDouble() / requiredBps) + 0.15).coerceIn(0.20, 0.90)
        val maxHeadStart = (capBytes * 0.75).toLong()

        return if (fileSize > 0L) {
            min((fileSize * ratio).toLong(), maxHeadStart).coerceAtLeast(MIN_HEAD_START_BYTES)
        } else {
            min(32L * RollingLruVideoCache.BYTES_PER_MB, maxHeadStart)
        }
    }

    /**
     * Cancellably pre-buffers up to [targetBytes] of [url] into Media3 [SimpleCache].
     * Throttles [onProgress] callbacks to at most 4 Hz (every 250 ms).
     */
    suspend fun preBufferVideo(
        url: String,
        cacheKey: String,
        targetBytes: Long,
        sessionToken: String,
        onProgress: (percent: Int, bytesCached: Long) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        val cache = videoCache.getOrCreateCache() ?: return@withContext false
        if (targetBytes <= 0L) return@withContext false

        val alreadyCached = videoCache.getCachedBytes(cacheKey)
        if (alreadyCached >= targetBytes) {
            onProgress(100, alreadyCached)
            return@withContext true
        }

        val dataSource = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(buildHttpDataSourceFactory(sessionToken))
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .createDataSource()

        val dataSpec = DataSpec.Builder()
            .setUri(Uri.parse(url))
            .setKey(cacheKey)
            .setPosition(0L)
            .setLength(targetBytes)
            .build()

        var lastReportMs = 0L
        val startNanos = System.nanoTime()
        var writerRef: CacheWriter? = null

        val listener = CacheWriter.ProgressListener { requestLength, bytesCached, _ ->
            val denom = if (requestLength > 0L) requestLength else targetBytes
            val pct = ((bytesCached * 100L) / denom.coerceAtLeast(1L)).toInt().coerceIn(0, 100)
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastReportMs >= PROGRESS_THROTTLE_MS || pct >= 100) {
                lastReportMs = nowMs
                onProgress(pct, bytesCached)
            }
            // Also refresh cache meter occasionally
            if (pct % 25 == 0) videoCache.refreshUsage()
        }

        val writer = CacheWriter(dataSource, dataSpec, ByteArray(128 * 1024), listener)
        writerRef = writer

        val jobContext = currentCoroutineContext()
        val result = runCatching {
            writer.cache()
            val elapsedMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)
            val finalCached = videoCache.getCachedBytes(cacheKey)
            val downloadedDelta = (finalCached - alreadyCached).coerceAtLeast(0L)
            bandwidthEstimator.recordTransferSample(downloadedDelta, elapsedMs)
            videoCache.refreshUsage()
            onProgress(100, finalCached)
            true
        }.onFailure { err ->
            if (!jobContext.isActive) {
                writerRef?.cancel()
            }
            Log.d(TAG, "Pre-buffer stopped for $cacheKey: ${err.message}")
        }.getOrDefault(false)

        result
    }

    companion object {
        private const val TAG = "AdaptiveBufferManager"
        const val MIN_BUFFER_MS = 15_000
        const val MAX_BUFFER_MS = 30_000
        const val BUFFER_FOR_PLAYBACK_MS = 2_500
        const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 5_000
        const val BACK_BUFFER_MS = 5_000
        const val PREBUFFER_BITRATE_RATIO = 0.85
        private const val PROGRESS_THROTTLE_MS = 250L
        private const val MIN_HEAD_START_BYTES = 4L * 1024L * 1024L
    }
}
