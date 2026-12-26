@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.smartcast.tv.player

import android.content.Context
import android.os.StatFs
import android.util.Log
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.smartcast.tv.SmartCastTvApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import kotlin.math.min

/**
 * Rolling LRU disk cache backed by Media3 [SimpleCache], strictly bounded to
 * `min(1.2 GB, 40% of available storage)` for low-storage Fire TV Stick safety.
 */
class RollingLruVideoCache(private val context: Context) {

    private val cacheDir = File(context.cacheDir, SmartCastTvApp.VIDEO_CACHE_DIR_NAME)
    private var databaseProvider: StandaloneDatabaseProvider? = null
    private var simpleCache: SimpleCache? = null
    private var currentOverrideMb: Int = 0
    private var lastRetainedWatchedKey: String? = null

    private val _cacheUsedMb = MutableStateFlow(0L)
    val cacheUsedMb: StateFlow<Long> = _cacheUsedMb.asStateFlow()

    private val _cacheCapMb = MutableStateFlow(0L)
    val cacheCapMb: StateFlow<Long> = _cacheCapMb.asStateFlow()

    private val _lowStorageWarning = MutableStateFlow(false)
    val lowStorageWarning: StateFlow<Boolean> = _lowStorageWarning.asStateFlow()

    @Volatile
    var isDiskCacheEnabled: Boolean = true
        private set

    init {
        recomputeCap(overrideMb = 0)
    }

    @Synchronized
    fun configureCapOverride(overrideMb: Int) {
        val changed = overrideMb != currentOverrideMb
        currentOverrideMb = overrideMb
        val newCap = recomputeCap(overrideMb)
        if (changed && simpleCache != null) {
            releaseLocked()
            if (newCap > 0L) {
                getOrCreateCacheLocked()
            }
        }
        refreshUsage()
    }

    @Synchronized
    fun getOrCreateCache(): SimpleCache? {
        val cap = recomputeCap(currentOverrideMb)
        if (cap <= 0L) {
            isDiskCacheEnabled = false
            return null
        }
        isDiskCacheEnabled = true
        return getOrCreateCacheLocked()
    }

    @Synchronized
    private fun getOrCreateCacheLocked(): SimpleCache? {
        simpleCache?.let { return it }
        val cap = _cacheCapMb.value * BYTES_PER_MB
        if (cap <= 0L) return null
        return runCatching {
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val db = databaseProvider ?: StandaloneDatabaseProvider(context).also { databaseProvider = it }
            val evictor = LeastRecentlyUsedCacheEvictor(cap)
            SimpleCache(cacheDir, evictor, db).also { simpleCache = it }
        }.onFailure { err ->
            Log.e(TAG, "Unable to initialize SimpleCache; falling back to direct stream", err)
            isDiskCacheEnabled = false
        }.getOrNull()
    }

    @Synchronized
    fun onVideoWatched(cacheKey: String) {
        val cache = simpleCache ?: return
        val capBytes = _cacheCapMb.value * BYTES_PER_MB
        val usedBytes = cache.cacheSpace
        // Keep 1 most-recently-watched clip when cache usage is under 50% for instant rewind.
        if (usedBytes < capBytes / 2L) {
            val previous = lastRetainedWatchedKey
            if (previous != null && previous != cacheKey) {
                runCatching { cache.removeResource(previous) }
            }
            lastRetainedWatchedKey = cacheKey
        } else {
            runCatching { cache.removeResource(cacheKey) }
            if (lastRetainedWatchedKey == cacheKey) lastRetainedWatchedKey = null
        }
        refreshUsageLocked()
    }

    @Synchronized
    fun evictKey(cacheKey: String) {
        runCatching { simpleCache?.removeResource(cacheKey) }
        if (lastRetainedWatchedKey == cacheKey) lastRetainedWatchedKey = null
        refreshUsageLocked()
    }

    @Synchronized
    fun getCachedBytes(cacheKey: String): Long {
        val cache = simpleCache ?: return 0L
        return runCatching {
            cache.getCachedSpans(cacheKey).sumOf { it.length }
        }.getOrDefault(0L)
    }

    @Synchronized
    fun refreshUsage() {
        refreshUsageLocked()
    }

    private fun refreshUsageLocked() {
        val usedBytes = simpleCache?.cacheSpace ?: directorySizeBytes(cacheDir)
        _cacheUsedMb.value = (usedBytes / BYTES_PER_MB).coerceAtLeast(0L)
    }

    @Synchronized
    fun purgeAll() {
        lastRetainedWatchedKey = null
        releaseLocked()
        if (cacheDir.exists()) {
            cacheDir.deleteRecursively()
        }
        _cacheUsedMb.value = 0L
        recomputeCap(currentOverrideMb)
    }

    @Synchronized
    fun release() {
        releaseLocked()
    }

    private fun releaseLocked() {
        runCatching { simpleCache?.release() }
        simpleCache = null
    }

    private fun recomputeCap(overrideMb: Int): Long {
        val availableBytes = runCatching {
            StatFs(context.cacheDir.absolutePath).availableBytes
        }.getOrDefault(0L)

        if (availableBytes < HARD_FLOOR_BYTES) {
            _lowStorageWarning.value = true
            _cacheCapMb.value = 0L
            isDiskCacheEnabled = false
            return 0L
        }

        _lowStorageWarning.value = false
        val dynamicCapBytes = min(MAX_CAP_BYTES, (availableBytes * 0.40).toLong())
        val effectiveBytes = if (overrideMb > 0) {
            min(overrideMb.toLong() * BYTES_PER_MB, dynamicCapBytes)
        } else {
            dynamicCapBytes
        }
        val capMb = (effectiveBytes / BYTES_PER_MB).coerceAtLeast(0L)
        _cacheCapMb.value = capMb
        isDiskCacheEnabled = effectiveBytes > 0L
        return effectiveBytes
    }

    private fun directorySizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    companion object {
        private const val TAG = "RollingLruVideoCache"
        const val BYTES_PER_MB = 1024L * 1024L
        const val MAX_CAP_BYTES = 1_200L * BYTES_PER_MB
        const val HARD_FLOOR_BYTES = 250L * BYTES_PER_MB
    }
}
