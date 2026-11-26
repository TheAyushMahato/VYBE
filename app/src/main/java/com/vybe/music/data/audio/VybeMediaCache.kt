package com.vybe.music.data.audio

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

@OptIn(UnstableApi::class)
object VybeMediaCache {
    private const val TAG = "VybeMediaCache"
    private const val CACHE_DIR = "vybe_media_cache"
    private const val MAX_CACHE_SIZE = 250L * 1024L * 1024L // 250 MB LRU disk cache

    @Volatile
    private var instance: SimpleCache? = null
    private val lock = Any()

    fun getInstance(context: Context): SimpleCache {
        return instance ?: synchronized(lock) {
            instance ?: run {
                val cacheDir = File(context.cacheDir, CACHE_DIR).apply { mkdirs() }
                val databaseProvider = StandaloneDatabaseProvider(context.applicationContext)
                val evictor = LeastRecentlyUsedCacheEvictor(MAX_CACHE_SIZE)
                SimpleCache(cacheDir, evictor, databaseProvider).also {
                    instance = it
                    Log.d(TAG, "Initialized 250MB persistent Media3 SimpleCache at: ${cacheDir.absolutePath}")
                }
            }
        }
    }

    /**
     * Checks if this track has cached chunks on disk.
     */
    fun isTrackCached(context: Context, trackId: String): Boolean {
        if (trackId.isBlank()) return false
        return try {
            val cache = getInstance(context)
            val spans = cache.getCachedSpans(trackId)
            spans.isNotEmpty() && cache.getCachedBytes(trackId, 0, -1) > 100_000L
        } catch (e: Exception) {
            false
        }
    }
}
