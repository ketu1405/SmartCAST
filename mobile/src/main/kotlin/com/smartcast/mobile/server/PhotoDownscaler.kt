package com.smartcast.mobile.server

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Downscales high-MP phone photos on-the-fly via [ImageDecoder] (API 28+, automatic
 * EXIF orientation) to the TV's target slot resolution to prevent Fire TV Stick OOMs.
 */
class PhotoDownscaler(private val context: Context) {

    suspend fun encodeDownscaledJpeg(
        uri: Uri,
        isVideo: Boolean,
        requestedWidth: Int,
        requestedHeight: Int,
        quality: Int
    ): ByteArray? = withContext(Dispatchers.IO) {
        val targetW = requestedWidth.coerceIn(240, 2560)
        val targetH = requestedHeight.coerceIn(240, 2560)
        val q = quality.coerceIn(60, 92)

        val bitmap: Bitmap = if (isVideo) {
            extractVideoFrame(uri, targetW, targetH)
        } else {
            decodeScaledImage(uri, targetW, targetH)
        } ?: return@withContext null

        try {
            ByteArrayOutputStream(128 * 1024).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, q, out)
                out.toByteArray()
            }
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    private fun decodeScaledImage(uri: Uri, maxW: Int, maxH: Int): Bitmap? {
        return runCatching {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val srcW = info.size.width.coerceAtLeast(1)
                val srcH = info.size.height.coerceAtLeast(1)
                val scale = min(1f, min(maxW.toFloat() / srcW, maxH.toFloat() / srcH))
                if (scale < 1f) {
                    val outW = (srcW * scale).roundToInt().coerceAtLeast(1)
                    val outH = (srcH * scale).roundToInt().coerceAtLeast(1)
                    decoder.setTargetSize(outW, outH)
                }
            }
        }.getOrNull()
    }

    private fun extractVideoFrame(uri: Uri, maxW: Int, maxH: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                return context.contentResolver.loadThumbnail(uri, Size(maxW, maxH), null)
            }
        }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.getFrameAtTime(500_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }
}
