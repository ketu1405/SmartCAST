package com.smartcast.mobile.media

import android.content.Context
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.smartcast.protocol.MediaItemDto
import com.smartcast.protocol.MediaType
import com.smartcast.protocol.ProtocolConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID

data class LocalMediaEntry(
    val dto: MediaItemDto,
    val uri: Uri
)

/**
 * Extracts normalized dimensions, EXIF date, video bitrate, and duration directly from
 * `content://` URIs without copying media into app storage.
 */
class MediaMetadataExtractor(private val context: Context) {

    suspend fun extract(uri: Uri): LocalMediaEntry? = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val rawMime = resolver.getType(uri)?.lowercase().orEmpty()
        val (displayName, sizeBytes) = queryOpenableColumns(uri)

        val inferredMime = when {
            rawMime.startsWith("image/") || rawMime.startsWith("video/") -> rawMime
            displayName.endsWith(".jpg", true) || displayName.endsWith(".jpeg", true) -> "image/jpeg"
            displayName.endsWith(".png", true) -> "image/png"
            displayName.endsWith(".webp", true) -> "image/webp"
            displayName.endsWith(".heic", true) || displayName.endsWith(".heif", true) -> "image/heic"
            displayName.endsWith(".mp4", true) -> "video/mp4"
            displayName.endsWith(".mkv", true) -> "video/x-matroska"
            displayName.endsWith(".mov", true) -> "video/quicktime"
            displayName.endsWith(".webm", true) -> "video/webm"
            else -> return@withContext null // Filter out non-media files cleanly
        }

        val id = "m_" + UUID.randomUUID().toString().replace("-", "").take(10)
        val isVideo = inferredMime.startsWith("video/")

        val dto = if (isVideo) {
            extractVideoDto(id, uri, displayName, inferredMime, sizeBytes)
        } else {
            extractImageDto(id, uri, displayName, inferredMime, sizeBytes)
        }
        LocalMediaEntry(dto = dto, uri = uri)
    }

    private fun extractVideoDto(
        id: String,
        uri: Uri,
        fileName: String,
        mimeType: String,
        fileSizeBytes: Long
    ): MediaItemDto {
        val retriever = MediaMetadataRetriever()
        var width = 0
        var height = 0
        var rotation = 0
        var durationMs = 0L
        var bitrateBps: Long? = null
        var resolvedMime = mimeType

        try {
            retriever.setDataSource(context, uri)
            width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            bitrateBps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
                ?.takeIf { it > 0L }
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)?.takeIf { it.isNotBlank() }
                ?.let { resolvedMime = it }
        } catch (_: Throwable) {
            // Leave fallback path below
        } finally {
            runCatching { retriever.release() }
        }

        // Fallback to MediaExtractor when MediaMetadataRetriever omits video track dimensions
        if (width <= 0 || height <= 0) {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(context, uri, null)
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val trackMime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (trackMime.startsWith("video/")) {
                        if (format.containsKey(MediaFormat.KEY_WIDTH)) width = format.getInteger(MediaFormat.KEY_WIDTH)
                        if (format.containsKey(MediaFormat.KEY_HEIGHT)) height = format.getInteger(MediaFormat.KEY_HEIGHT)
                        if (resolvedMime == "video/mp4" && trackMime.isNotBlank()) resolvedMime = trackMime
                        break
                    }
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { extractor.release() }
            }
        }

        if (width <= 0) width = 1920
        if (height <= 0) height = 1080

        // Normalize dimensions for 90°/270° rotated phone videos
        if (rotation == 90 || rotation == 270) {
            val tmp = width
            width = height
            height = tmp
        }

        // Fallback bitrate formula when container metadata omits it
        val finalBitrate = bitrateBps ?: if (fileSizeBytes > 0L && durationMs > 0L) {
            (fileSizeBytes * 8L * 1000L) / durationMs.coerceAtLeast(1L)
        } else {
            null
        }

        return MediaItemDto(
            id = id,
            type = MediaType.VIDEO,
            fileName = fileName,
            mimeType = resolvedMime,
            width = width.coerceAtLeast(1),
            height = height.coerceAtLeast(1),
            durationMs = durationMs.takeIf { it > 0L },
            bitrateBps = finalBitrate,
            dateTakenEpochMs = System.currentTimeMillis(),
            streamPath = "${ProtocolConstants.MEDIA_STREAM_PREFIX}/$id",
            slotThumbPath = "${ProtocolConstants.PHOTO_THUMB_PREFIX}/$id",
            fileSizeBytes = fileSizeBytes,
            rotationDegrees = rotation
        )
    }

    private fun extractImageDto(
        id: String,
        uri: Uri,
        fileName: String,
        mimeType: String,
        fileSizeBytes: Long
    ): MediaItemDto {
        var width = 1920
        var height = 1080
        var rotation = 0
        var dateTakenMs = 0L

        runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(stream, null, opts)
                if (opts.outWidth > 0 && opts.outHeight > 0) {
                    width = opts.outWidth
                    height = opts.outHeight
                }
            }
        }

        runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                rotation = when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
                exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let { dateStr ->
                    dateTakenMs = parseExifDate(dateStr)
                }
            }
        }

        if (rotation == 90 || rotation == 270) {
            val tmp = width
            width = height
            height = tmp
        }

        return MediaItemDto(
            id = id,
            type = MediaType.IMAGE,
            fileName = fileName,
            mimeType = mimeType,
            width = width.coerceAtLeast(1),
            height = height.coerceAtLeast(1),
            dateTakenEpochMs = dateTakenMs,
            streamPath = "${ProtocolConstants.MEDIA_STREAM_PREFIX}/$id",
            slotThumbPath = "${ProtocolConstants.PHOTO_THUMB_PREFIX}/$id",
            fileSizeBytes = fileSizeBytes,
            rotationDegrees = rotation
        )
    }

    private fun queryOpenableColumns(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "media_item"
        var size = 0L
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) name = cursor.getString(nameIdx)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        }
        return name to size
    }

    private fun parseExifDate(raw: String): Long {
        return runCatching {
            SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(raw)?.time ?: 0L
        }.getOrDefault(0L)
    }
}
