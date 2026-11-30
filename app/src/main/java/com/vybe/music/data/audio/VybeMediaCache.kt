package com.vybe.music.data.audio

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File

@OptIn(UnstableApi::class)
object VybeMediaCache {
    private const val TAG = "VybeMediaCache"
    private const val CACHE_DIR = "vybe_media_cache_v4"
    private const val LEGACY_CACHE_DIR_V1 = "vybe_media_cache"
    private const val LEGACY_CACHE_DIR_V2 = "vybe_media_cache_v2"
    private const val LEGACY_CACHE_DIR_V3 = "vybe_media_cache_v3"
    private const val MAX_CACHE_SIZE = 250L * 1024L * 1024L // 250 MB LRU disk cache

    @Volatile
    private var instance: SimpleCache? = null
    private val lock = Any()

    fun getInstance(context: Context): SimpleCache {
        return instance ?: synchronized(lock) {
            instance ?: run {
                // Safely purge legacy corrupt cache directories from prior builds
                try {
                    listOf(LEGACY_CACHE_DIR_V1, LEGACY_CACHE_DIR_V2, LEGACY_CACHE_DIR_V3).forEach { legacyName ->
                        val legacyDir = File(context.cacheDir, legacyName)
                        if (legacyDir.exists()) {
                            legacyDir.deleteRecursively()
                            Log.i(TAG, "Purged legacy media cache: ${legacyDir.absolutePath}")
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to purge legacy cache: ${e.message}")
                }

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
     * Checks if this track is 100% COMPLETELY cached on disk.
     * Checks itag-scoped keys first, then fallback raw trackId. Never returns true for partial spans!
     */
    fun isTrackFullyCached(context: Context, trackId: String): Boolean {
        if (trackId.isBlank()) return false
        return try {
            val cache = getInstance(context)
            val candidateKeys = listOf(
                "${trackId}_itag_141",
                "${trackId}_itag_140",
                "${trackId}_itag_251",
                "${trackId}_itag_18",
                trackId
            )
            for (key in candidateKeys) {
                val metadata = cache.getContentMetadata(key)
                val contentLength = ContentMetadata.getContentLength(metadata)
                if (contentLength > 0L) {
                    val cachedBytes = cache.getCachedBytes(key, 0L, contentLength)
                    if (cachedBytes >= contentLength) return true
                }
            }
            false
        } catch (e: Exception) {
            false
        }
    }

    fun isTrackCached(context: Context, trackId: String): Boolean {
        return isTrackFullyCached(context, trackId)
    }

    /**
     * Evicts all cached spans for the given cacheKey from SimpleCache.
     * Used when an HTTP 403 or corrupt stream occurs to ensure stale cached blocks
     * never poison future playback attempts.
     */
    fun evictCacheKey(context: Context, cacheKey: String) {
        if (cacheKey.isBlank()) return
        try {
            val cache = getInstance(context)
            cache.removeResource(cacheKey)
            Log.i(TAG, "Evicted cacheKey '$cacheKey' from SimpleCache")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to evict cacheKey '$cacheKey': ${e.message}")
        }
    }
}
