@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.smartcast.mobile.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.smartcast.protocol.CastMessage
import com.smartcast.protocol.MediaItemDto
import com.smartcast.protocol.MediaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min

/**
 * Capability-aware hardware video transcoder powered by Media3 Transformer.
 *
 * - **4K-capable TV / Fire TV Stick 4K (`>= 3840x2160`)**: NEVER transcodes compatible
 *   4K HEVC/AVC/AV1 videos — streams untouched native **4K Direct**.
 * - **1080p-capped TV / Fire TV Stick (e.g. `AFTSSS`, `1920x1088`)**: Automatically
 *   optimizes oversized videos to smooth **1080p H.264 @ 12 Mbps SDR** (with OpenGL
 *   HDR->SDR tone-mapping on API 29+ when the TV doesn't support HDR10).
 */
class VideoTranscoder(private val context: Context) {

    private val outputDir = File(context.cacheDir, TRANSCODE_DIR_NAME)

    fun isTv4kCapable(caps: CastMessage.DeviceCapabilities?): Boolean {
        return caps != null && caps.maxVideoWidth >= 3840 && caps.maxVideoHeight >= 2160
    }

    fun needsTranscode(
        item: MediaItemDto,
        caps: CastMessage.DeviceCapabilities?
    ): Boolean {
        if (item.type != MediaType.VIDEO || caps == null) return false

        val isHevc = item.mimeType.equals(MimeTypes.VIDEO_H265, ignoreCase = true) ||
            item.mimeType.contains("hevc", ignoreCase = true)
        val isAv1 = item.mimeType.equals(MimeTypes.VIDEO_AV1, ignoreCase = true) ||
            item.mimeType.contains("av01", ignoreCase = true)
        val unsupportedCodec =
            (isHevc && caps.supportedCodecs.none { it.equals("video/hevc", ignoreCase = true) }) ||
                (isAv1 && caps.supportedCodecs.none { it.equals("video/av01", ignoreCase = true) })

        if (unsupportedCodec) return true

        return if (isTv4kCapable(caps)) {
            // 4K TV / Fire TV Stick 4K: orientation-agnostic fit so 4K landscape & 4K portrait play Direct!
            val srcMax = max(item.width, item.height)
            val srcMin = min(item.width, item.height)
            val capMax = max(caps.maxVideoWidth, caps.maxVideoHeight)
            val capMin = min(caps.maxVideoWidth, caps.maxVideoHeight)
            srcMax > capMax || srcMin > capMin
        } else {
            // 1080p-only TV / Fire TV Stick: strict fit inside reported hardware bounds (no 4K CPU fallback)
            item.width > caps.maxVideoWidth || item.height > caps.maxVideoHeight
        }
    }

    /**
     * Scales `(srcW, srcH)` uniformly so `outW <= maxW` AND `outH <= min(maxH, 1080)`
     * when optimizing for a 1080p device, aligned down to 16 px.
     */
    fun computeTargetDimensions(
        srcW: Int,
        srcH: Int,
        caps: CastMessage.DeviceCapabilities,
        maxHeightOverride: Int? = null
    ): Pair<Int, Int> {
        val safeSrcW = srcW.coerceAtLeast(64)
        val safeSrcH = srcH.coerceAtLeast(64)
        val maxW = if (maxHeightOverride != null) {
            min(caps.maxVideoWidth, (maxHeightOverride * 16) / 9).coerceAtLeast(64)
        } else {
            caps.maxVideoWidth.coerceAtLeast(64)
        }
        val maxH = when {
            maxHeightOverride != null -> maxHeightOverride.coerceAtLeast(64)
            isTv4kCapable(caps) -> caps.maxVideoHeight.coerceAtLeast(64)
            else -> min(caps.maxVideoHeight, 1080).coerceAtLeast(64)
        }
        val scale = min(1.0, min(maxW.toDouble() / safeSrcW, maxH.toDouble() / safeSrcH))
        val alignedW = (((safeSrcW * scale).toInt()) / 16 * 16).coerceIn(64, maxW)
        val alignedH = (((safeSrcH * scale).toInt()) / 16 * 16).coerceIn(64, maxH)
        return alignedW to alignedH
    }

    /**
     * Transcodes [uri] to an H.264/AVC MP4 capped at [targetBitrateOverride] (default 12 Mbps)
     * SDR with rotation baked into output pixels so both 1080p Fire TV Sticks and DLNA TVs
     * (Samsung, LG, Sony, Jio) play upright without stuttering.
     */
    suspend fun transcodeToFit(
        uri: Uri,
        itemId: String,
        srcW: Int,
        srcH: Int,
        caps: CastMessage.DeviceCapabilities,
        maxHeightOverride: Int? = null,
        targetBitrateOverride: Int? = null,
        extraRotationDegrees: Int = 0,
        onProgress: (Int) -> Unit
    ): File? = withContext(Dispatchers.Main.immediate) {
        if (!outputDir.exists()) outputDir.mkdirs()
        val normRot = ((extraRotationDegrees % 360) + 360) % 360
        val suffix = maxHeightOverride?.let { "_${it}p" }.orEmpty()
        val rotSuffix = if (normRot != 0) "_rot$normRot" else ""
        val outFile = File(outputDir, "$itemId$suffix$rotSuffix.mp4")
        if (outFile.exists() && outFile.length() > 0L) {
            onProgress(100)
            return@withContext outFile
        }
        val tempFile = File(outputDir, "$itemId$suffix$rotSuffix.tmp.mp4")
        if (tempFile.exists()) tempFile.delete()

        val swapAxes = normRot == 90 || normRot == 270
        val effSrcW = if (swapAxes) srcH else srcW
        val effSrcH = if (swapAxes) srcW else srcH

        val targetBitrate = targetBitrateOverride ?: TARGET_1080P_BITRATE_BPS
        val (targetW, targetH) = computeTargetDimensions(effSrcW, effSrcH, caps, maxHeightOverride)
        Log.i(
            TAG,
            "Optimizing $itemId: ${srcW}x$srcH -> ${targetW}x$targetH rot=$normRot° (H.264 @ ${targetBitrate / 1_000_000} Mbps) for ${caps.deviceName}"
        )

        val presentation = Presentation.createForWidthAndHeight(
            targetW,
            targetH,
            Presentation.LAYOUT_SCALE_TO_FIT
        )
        val videoEffects = buildList {
            if (normRot != 0) {
                // Media3 ScaleAndRotateTransformation uses counter-clockwise degrees; invert for CW
                val ccwDegrees = ((360 - normRot) % 360).toFloat()
                add(ScaleAndRotateTransformation.Builder().setRotationDegrees(ccwDegrees).build())
            }
            add(presentation)
        }
        val editedItem = EditedMediaItem.Builder(MediaItem.fromUri(uri))
            .setEffects(Effects(emptyList(), videoEffects))
            .build()

        val sequence = EditedMediaItemSequence.withAudioAndVideoFrom(listOf(editedItem))
        val compositionBuilder = Composition.Builder(sequence)
        // Always tone-map HDR inputs to SDR when outputting 8-bit H.264/AVC (no-op for SDR inputs)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            compositionBuilder.setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
        }
        val composition = compositionBuilder.build()

        val encoderFactory = DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(
                VideoEncoderSettings.Builder()
                    .setBitrate(targetBitrate)
                    .build()
            )
            .setEnableFallback(true)
            .build()

        suspendCancellableCoroutine<File?> { cont ->
            val progressHolder = ProgressHolder()
            val transformer = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(encoderFactory)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (tempFile.exists() && tempFile.length() > 0L) {
                            tempFile.renameTo(outFile)
                            onProgress(100)
                            Log.i(TAG, "Optimize complete for $itemId (${outFile.length() / (1024 * 1024)} MB)")
                            if (cont.isActive) cont.resume(outFile)
                        } else {
                            if (cont.isActive) cont.resume(null)
                        }
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        Log.e(TAG, "Optimize failed for $itemId: ${exportException.errorCodeName}", exportException)
                        if (tempFile.exists()) tempFile.delete()
                        if (cont.isActive) cont.resume(null)
                    }
                })
                .build()

            transformer.start(composition, tempFile.absolutePath)

            val pollJob = launch {
                while (cont.isActive) {
                    val state = transformer.getProgress(progressHolder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress(progressHolder.progress.coerceIn(0, 99))
                    }
                    delay(250L)
                }
            }

            cont.invokeOnCancellation {
                pollJob.cancel()
                runCatching { transformer.cancel() }
                if (tempFile.exists()) tempFile.delete()
            }
        }
    }

    /** Reads actual output metadata after transcoding so TV receives exact size/bitrate. */
    fun probeTranscodedBitrateAndSize(file: File, fallbackDurationMs: Long?): Pair<Long, Long> {
        val sizeBytes = file.length().coerceAtLeast(0L)
        var bitrateBps = 0L
        var durationMs = fallbackDurationMs ?: 0L
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
                ?.takeIf { it > 0L }?.let { bitrateBps = it }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                ?.takeIf { it > 0L }?.let { durationMs = it }
        } catch (_: Throwable) {
        } finally {
            runCatching { retriever.release() }
        }
        if (bitrateBps <= 0L && sizeBytes > 0L && durationMs > 0L) {
            bitrateBps = (sizeBytes * 8L * 1000L) / durationMs.coerceAtLeast(1L)
        }
        return sizeBytes to bitrateBps.coerceAtLeast(1_000_000L)
    }

    fun purgeAll() {
        runCatching {
            if (outputDir.exists()) outputDir.deleteRecursively()
        }
    }

    companion object {
        private const val TAG = "VideoTranscoder"
        const val TRANSCODE_DIR_NAME = "cinecast_transcode"
        const val TARGET_1080P_BITRATE_BPS = 12_000_000 // Crisp & smooth 12 Mbps H.264
    }
}
