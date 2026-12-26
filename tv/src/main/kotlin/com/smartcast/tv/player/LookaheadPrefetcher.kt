package com.smartcast.tv.player

import android.content.Context
import coil3.SingletonImageLoader
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.smartcast.protocol.ProtocolConstants
import com.smartcast.protocol.SlideshowConfig
import com.smartcast.protocol.collage.CompiledSlide
import com.smartcast.protocol.collage.SlideLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Background lookahead pre-fetcher:
 * - Pre-decodes the next 3–5 photo slides into Coil's bounded memory cache at slot dimensions.
 * - Pre-caches the next upcoming video slide's head-start into [RollingLruVideoCache].
 * - Suspends video pre-fetching immediately if the active video starts rebuffering.
 */
class LookaheadPrefetcher(
    private val context: Context,
    private val scope: CoroutineScope,
    private val bufferManager: AdaptiveBufferManager,
    private val bandwidthEstimator: BandwidthEstimator
) {
    private var photoPrefetchJob: Job? = null
    private var videoPrefetchJob: Job? = null

    fun updateLookahead(
        slides: List<CompiledSlide>,
        currentIndex: Int,
        mediaBaseUrl: String,
        sessionToken: String,
        screenWidth: Int,
        screenHeight: Int,
        config: SlideshowConfig
    ) {
        cancelAll()
        if (slides.isEmpty() || mediaBaseUrl.isBlank()) return

        val upcomingSlides = slides.drop(currentIndex + 1).take(LOOKAHEAD_PHOTO_SLIDES)
        if (upcomingSlides.isEmpty()) return

        // 1. Pre-decode next 3–5 photo slides into Coil memory cache
        val imageLoader = SingletonImageLoader.get(context)
        val headers = if (sessionToken.isNotBlank()) {
            NetworkHeaders.Builder()
                .set(ProtocolConstants.HEADER_SESSION_TOKEN, sessionToken)
                .build()
        } else {
            NetworkHeaders.EMPTY
        }

        photoPrefetchJob = scope.launch(Dispatchers.IO) {
            for (slide in upcomingSlides) {
                if (slide.layout == SlideLayout.SINGLE_VIDEO) continue
                val (slotW, slotH) = computeSlotPixels(slide.layout, screenWidth, screenHeight)
                for (tile in slide.tiles) {
                    val url = "${mediaBaseUrl.trimEnd('/')}${tile.item.slotThumbPath}?w=$slotW&h=$slotH&q=85"
                    val request = ImageRequest.Builder(context)
                        .data(url)
                        .httpHeaders(headers)
                        .memoryCachePolicy(CachePolicy.ENABLED)
                        .size(slotW, slotH)
                        .build()
                    imageLoader.enqueue(request)
                }
            }
        }

        // 2. Pre-cache the next single upcoming video in background
        val nextVideoSlide = slides.drop(currentIndex + 1)
            .firstOrNull { it.layout == SlideLayout.SINGLE_VIDEO }
            ?: return

        val videoItem = nextVideoSlide.tiles.firstOrNull()?.item ?: return
        val shouldPre = bufferManager.shouldUsePreBuffer(
            item = videoItem,
            config = config,
            measuredLanBps = bandwidthEstimator.measuredLanBps.value
        )
        if (!shouldPre) return

        val targetBytes = bufferManager.calculateTargetPreBufferBytes(
            item = videoItem,
            measuredLanBps = bandwidthEstimator.measuredLanBps.value
        )
        if (targetBytes <= 0L) return

        val videoUrl = "${mediaBaseUrl.trimEnd('/')}${videoItem.streamPath}"
        videoPrefetchJob = scope.launch(Dispatchers.IO) {
            bufferManager.preBufferVideo(
                url = videoUrl,
                cacheKey = videoItem.id,
                targetBytes = targetBytes,
                sessionToken = sessionToken,
                onProgress = { _, _ -> }
            )
        }
    }

    fun suspendVideoPrefetch() {
        videoPrefetchJob?.cancel()
        videoPrefetchJob = null
    }

    fun cancelAll() {
        photoPrefetchJob?.cancel()
        photoPrefetchJob = null
        videoPrefetchJob?.cancel()
        videoPrefetchJob = null
    }

    companion object {
        const val LOOKAHEAD_PHOTO_SLIDES = 4

        /**
         * Computes target decode pixels including 1.15× Ken Burns headroom, capped safely
         * to keep Fire TV Stick memory bounded.
         */
        fun computeSlotPixels(
            layout: SlideLayout,
            screenWidth: Int,
            screenHeight: Int
        ): Pair<Int, Int> {
            val baseW = screenWidth.coerceIn(1280, 1920)
            val baseH = screenHeight.coerceIn(720, 1080)
            val divisor = when (layout) {
                SlideLayout.COLLAGE_3_UP -> 3f
                SlideLayout.COLLAGE_2_UP -> 2f
                else -> 1f
            }
            val slotW = ((baseW / divisor) * 1.15f).toInt().coerceAtLeast(320)
            val slotH = (baseH * 1.15f).toInt().coerceAtLeast(320)
            return slotW to slotH
        }
    }
}
