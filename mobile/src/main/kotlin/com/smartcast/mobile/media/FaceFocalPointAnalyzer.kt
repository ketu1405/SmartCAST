package com.smartcast.mobile.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.smartcast.protocol.MediaItemDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt

data class FocalPoint(val x: Float, val y: Float)

/**
 * Offline bundled ML Kit Face Detection running strictly on `:mobile` against a tiny
 * `<= 480 px` EXIF-normalized proxy bitmap. Zero network, zero GMS download, zero ML on `:tv`.
 */
class FaceFocalPointAnalyzer(private val context: Context) {

    private val detector by lazy {
        val options = FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.08f)
            .build()
        FaceDetection.getClient(options)
    }

    private val cache = ConcurrentHashMap<String, FocalPoint>()

    suspend fun detectFocalPoint(uri: Uri): FocalPoint {
        val key = uri.toString()
        cache[key]?.let { return it }

        val proxy = withContext(Dispatchers.IO) { decodeProxyBitmap(uri) }
            ?: return DEFAULT_FOCAL

        val computed = try {
            withTimeoutOrNull(450L) {
                val inputImage = InputImage.fromBitmap(proxy, 0)
                val faces = processFaces(inputImage)
                computeWeightedCentroid(faces, proxy.width, proxy.height)
            } ?: DEFAULT_FOCAL
        } finally {
            if (!proxy.isRecycled) proxy.recycle()
        }

        cache[key] = computed
        return computed
    }

    private fun decodeProxyBitmap(uri: Uri): Bitmap? {
        return runCatching {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = max(info.size.width, info.size.height).coerceAtLeast(1)
                if (longest > MAX_PROXY_EDGE) {
                    val scale = MAX_PROXY_EDGE.toFloat() / longest
                    val tw = (info.size.width * scale).roundToInt().coerceAtLeast(1)
                    val th = (info.size.height * scale).roundToInt().coerceAtLeast(1)
                    decoder.setTargetSize(tw, th)
                }
            }
        }.getOrNull()
    }

    private suspend fun processFaces(image: InputImage): List<Face> =
        suspendCancellableCoroutine { cont ->
            detector.process(image)
                .addOnSuccessListener { faces ->
                    if (cont.isActive) cont.resume(faces)
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(emptyList())
                }
        }

    private fun computeWeightedCentroid(faces: List<Face>, w: Int, h: Int): FocalPoint {
        if (faces.isEmpty() || w <= 0 || h <= 0) return DEFAULT_FOCAL
        var totalArea = 0.0
        var sumX = 0.0
        var sumY = 0.0
        for (face in faces) {
            val box = face.boundingBox
            val area = (box.width().coerceAtLeast(1) * box.height().coerceAtLeast(1)).toDouble()
            totalArea += area
            sumX += box.exactCenterX() * area
            sumY += box.exactCenterY() * area
        }
        if (totalArea <= 0.0) return DEFAULT_FOCAL
        val nx = ((sumX / totalArea) / w).toFloat().coerceIn(0f, 1f)
        val ny = ((sumY / totalArea) / h).toFloat().coerceIn(0f, 1f)
        return FocalPoint(nx, ny)
    }

    fun close() {
        runCatching { detector.close() }
    }

    companion object {
        private const val MAX_PROXY_EDGE = 480
        val DEFAULT_FOCAL = FocalPoint(MediaItemDto.DEFAULT_FOCAL_X, MediaItemDto.DEFAULT_FOCAL_Y)
    }
}
