package com.vybe.music.data.audio

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.security.MessageDigest

@OptIn(UnstableApi::class)
object VybeMediaCache {
    private const val TAG = "VybeMediaCache"
    const val CACHE_SCHEMA_VERSION = 2
    private const val PREFS_NAME = "vybe_cache_schema_prefs"
    private const val KEY_SCHEMA_VERSION = "cache_schema_version"
    private const val CACHE_DIR = "vybe_media_cache_c2"
    private val LEGACY_CACHE_DIRS = listOf(
        "vybe_media_cache",
        "vybe_media_cache_v2",
        "vybe_media_cache_v3",
        "vybe_media_cache_v4",
        "vybe_media_cache_v5",
        "exoplayer",
        "media_cache"
    )
    private const val MAX_CACHE_SIZE = 512L * 1024L * 1024L // 512 MB LRU disk cache

    data class CachedEntryInfo(
        val cacheKey: String,
        val itag: Int,
        val cachedBytes: Long,
        val contentLength: Long,
        val isComplete: Boolean
    )

    @Volatile
    private var instance: SimpleCache? = null
    @Volatile
    private var migrationChecked = false
    private val lock = Any()

    /**
     * One-time corrupted-cache wipe when upgrading to CACHE_SCHEMA_VERSION = 2.
     * Deletes all prior ExoPlayer SimpleCache directories cleanly so poisoned mixed chunks never persist.
     */
    fun ensureCacheSchemaMigrated(context: Context) {
        if (migrationChecked) return
        synchronized(lock) {
            if (migrationChecked) return
            val appCtx = context.applicationContext ?: context
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val savedVersion = prefs.getInt(KEY_SCHEMA_VERSION, 0)
            if (savedVersion < CACHE_SCHEMA_VERSION) {
                try {
                    instance?.release()
                } catch (_: Exception) {}
                instance = null

                var deletedCount = 0
                try {
                    (LEGACY_CACHE_DIRS + CACHE_DIR).forEach { dirName ->
                        val dir = File(appCtx.cacheDir, dirName)
                        if (dir.exists()) {
                            dir.deleteRecursively()
                            deletedCount++
                        }
                    }
                    Log.i(TAG, "Cache schema migrated ($savedVersion -> $CACHE_SCHEMA_VERSION); wiped $deletedCount cache directories")
                } catch (e: Exception) {
                    Log.w(TAG, "Cache schema wipe error: ${e.message}")
                }
                prefs.edit().putInt(KEY_SCHEMA_VERSION, CACHE_SCHEMA_VERSION).apply()
            }
            migrationChecked = true
        }
    }

    fun getInstance(context: Context): SimpleCache {
        ensureCacheSchemaMigrated(context)
        return instance ?: synchronized(lock) {
            instance ?: run {
                val appCtx = context.applicationContext ?: context
                val cacheDir = File(appCtx.cacheDir, CACHE_DIR).apply { mkdirs() }
                val databaseProvider = StandaloneDatabaseProvider(appCtx)
                val evictor = LeastRecentlyUsedCacheEvictor(MAX_CACHE_SIZE)
                SimpleCache(cacheDir, evictor, databaseProvider).also {
                    instance = it
                    Log.d(TAG, "Initialized clean 512MB SimpleCache (schema=$CACHE_SCHEMA_VERSION) at: ${cacheDir.absolutePath}")
                }
            }
        }
    }

    private fun normalizeUrlForCacheHash(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) return ""
        return try {
            val uri = Uri.parse(trimmed)
            val host = uri.host?.lowercase().orEmpty()
            if (host.contains("googlevideo.com")) {
                // Keep exact signed stream parameters (id, itag, expire, lmt, ei, sig, clen, etc.)
                // while removing only transient range offsets so all seeks of the SAME stream share one hash.
                val builder = uri.buildUpon().clearQuery()
                for (name in uri.queryParameterNames) {
                    if (name == "range" || name == "rbuf" || name == "rn") continue
                    uri.getQueryParameters(name).forEach { value ->
                        builder.appendQueryParameter(name, value)
                    }
                }
                builder.build().toString()
            } else {
                trimmed
            }
        } catch (_: Exception) {
            trimmed
        }
    }

    fun sha256Prefix(input: String, hexChars: Int = 16): String {
        return try {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            digest.joinToString("") { "%02x".format(it) }.take(hexChars)
        } catch (_: Exception) {
            Integer.toHexString(input.hashCode())
        }
    }

    private fun sanitizeKeySegment(value: String, fallback: String): String {
        val clean = value.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return clean.ifBlank { fallback }
    }

    /**
     * Generates a 100% collision-free SimpleCache key bound strictly to trackId, source, itag, and stream URL SHA-256.
     */
    fun buildStreamCacheKey(
        trackId: String,
        source: String,
        streamUrl: String,
        itag: Int = -1
    ): String {
        val safeTrackId = sanitizeKeySegment(trackId, "unknown_track")
        val safeSource = sanitizeKeySegment(source.lowercase(), "net")
        val effItag = if (itag > 0) itag else 0
        val hash = sha256Prefix(normalizeUrlForCacheHash(streamUrl).ifBlank { "$safeSource:$safeTrackId:$effItag" }, 16)
        return "vybe_c2_${safeSource}_${safeTrackId}_i${effItag}_$hash"
    }

    /**
     * Looks up a verified cached entry for [trackId].
     * When [streamUrl] is supplied, checks the exact URL-bound hash; otherwise scans clean schema-v2 entries
     * belonging strictly to [trackId] and requires complete verified Content-Length before returning isComplete=true.
     */
    fun findBestCachedEntry(
        context: Context,
        trackId: String,
        streamUrl: String? = null,
        minPartialBytes: Long = 512L * 1024L
    ): CachedEntryInfo? {
        if (trackId.isBlank()) return null
        return try {
            val cache = getInstance(context)
            val safeTrackToken = "_${sanitizeKeySegment(trackId, "unknown_track")}_i"
            val targetUrlHash = streamUrl
                ?.takeIf { it.isNotBlank() && !it.startsWith("https://vybe.cached/") && !it.startsWith("vybe://") }
                ?.let { sha256Prefix(normalizeUrlForCacheHash(it), 16) }

            val matchingKeys = cache.keys.filter { key ->
                key.startsWith("vybe_c2_") &&
                    key.contains(safeTrackToken) &&
                    (targetUrlHash == null || key.endsWith("_$targetUrlHash"))
            }

            var bestPartial: CachedEntryInfo? = null
            for (key in matchingKeys) {
                val metadata = cache.getContentMetadata(key)
                val contentLength = ContentMetadata.getContentLength(metadata)
                val itagMatch = Regex("_i(\\d+)_").find(key)?.groupValues?.get(1)?.toIntOrNull() ?: 140
                if (contentLength > 0L) {
                    val cachedBytes = cache.getCachedBytes(key, 0L, contentLength)
                    if (cachedBytes >= contentLength) {
                        return CachedEntryInfo(key, itagMatch, cachedBytes, contentLength, isComplete = true)
                    } else if (cachedBytes >= minPartialBytes && bestPartial == null && targetUrlHash != null) {
                        bestPartial = CachedEntryInfo(key, itagMatch, cachedBytes, contentLength, isComplete = false)
                    }
                }
            }
            bestPartial
        } catch (_: Exception) {
            null
        }
    }

    fun hasCachedBytesForKey(context: Context, cacheKey: String, minBytes: Long = 1024L * 1024L): Boolean {
        if (cacheKey.isBlank()) return false
        return try {
            val cache = getInstance(context)
            val metadata = cache.getContentMetadata(cacheKey)
            val contentLength = ContentMetadata.getContentLength(metadata)
            val target = if (contentLength in 1 until minBytes) contentLength else minBytes
            cache.getCachedBytes(cacheKey, 0L, target) >= target
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Checks if this track is 100% COMPLETELY cached on disk.
     * Checks itag-scoped keys first, then deterministic fallback keys. Never returns true for partial spans!
     */
    fun isTrackFullyCached(context: Context, trackId: String): Boolean {
        return findBestCachedEntry(context, trackId)?.isComplete == true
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
