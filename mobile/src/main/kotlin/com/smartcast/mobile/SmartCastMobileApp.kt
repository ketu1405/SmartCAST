package com.smartcast.mobile

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.Options
import coil3.toAndroidUri
import com.smartcast.mobile.media.VideoTranscoder
import com.smartcast.mobile.service.CastSessionController
import java.io.File

class SmartCastMobileApp : Application(), SingletonImageLoader.Factory {

    lateinit var sessionController: CastSessionController
        private set

    override fun onCreate() {
        super.onCreate()
        // Sweep any orphan transcoded video files left from a prior process kill
        File(cacheDir, VideoTranscoder.TRANSCODE_DIR_NAME).takeIf { it.exists() }?.deleteRecursively()
        sessionController = CastSessionController(this)
    }

    override fun newImageLoader(context: Context): ImageLoader {
        return ImageLoader.Builder(context)
            .components {
                add(KtorNetworkFetcherFactory())
                add(ContentVideoThumbnailFetcher.Factory(context))
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.20)
                    .build()
            }
            .build()
    }
}

/**
 * Lightweight Coil 3 fetcher rendering local video thumbnails
 * for the active remote preview and queue filmstrip.
 */
private class ContentVideoThumbnailFetcher(
    private val context: Context,
    private val uri: Uri
) : Fetcher {

    override suspend fun fetch(): FetchResult? {
        val bitmap: Bitmap = loadThumbnail() ?: return null
        return ImageFetchResult(
            image = bitmap.asImage(),
            isSampled = true,
            dataSource = DataSource.DISK
        )
    }

    private fun loadThumbnail(): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                return context.contentResolver.loadThumbnail(uri, Size(480, 480), null)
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

    class Factory(private val context: Context) : Fetcher.Factory<coil3.Uri> {
        override fun create(data: coil3.Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val androidUri = data.toAndroidUri()
            if (androidUri.scheme != "content") return null
            val mime = runCatching { context.contentResolver.getType(androidUri) }.getOrNull().orEmpty()
            return if (mime.startsWith("video/")) ContentVideoThumbnailFetcher(context, androidUri) else null
        }
    }
}
