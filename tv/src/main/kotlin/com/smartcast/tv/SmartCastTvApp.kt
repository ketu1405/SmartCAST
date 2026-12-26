package com.smartcast.tv

import android.app.Application
import android.content.Context
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.allowHardware
import coil3.request.crossfade
import java.io.File

class SmartCastTvApp : Application(), SingletonImageLoader.Factory {

    override fun onCreate() {
        super.onCreate()
        // Sweep any orphan temp video cache left behind by a previous process kill.
        purgeOrphanVideoCache()
    }

    override fun newImageLoader(context: Context): ImageLoader {
        return ImageLoader.Builder(context)
            .components {
                add(KtorNetworkFetcherFactory())
            }
            .memoryCache {
                MemoryCache.Builder()
                    // Bounded to 25% heap to stay safe on 1–1.5 GB Fire TV Sticks.
                    .maxSizePercent(context, 0.25)
                    .build()
            }
            .allowHardware(true)
            .crossfade(false)
            .build()
    }

    private fun purgeOrphanVideoCache() {
        val dir = File(cacheDir, VIDEO_CACHE_DIR_NAME)
        if (dir.exists()) {
            dir.deleteRecursively()
        }
    }

    companion object {
        const val VIDEO_CACHE_DIR_NAME = "cinecast_video_cache"
    }
}
