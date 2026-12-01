package com.vybe.music.data.audio

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import com.vybe.music.model.AudioQuality
import com.vybe.music.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Smart background pre-loader that waits 2.5 seconds after active playback settles
 * (so the playing track has 100% network priority), resolves the next queue track URL into memory cache,
 * and pre-caches its first 1.5 MB (~35-45 seconds of audio) directly into [VybeMediaCache]
 * using ExoPlayer [CacheWriter] and strict YouTube vs CDN data source routing.
 */
@OptIn(UnstableApi::class)
object QueuePreloader {
    private const val TAG = "QueuePreloader"
    private const val PRELOAD_DELAY_MS = 2_500L
    private const val PRELOAD_BYTES = 1_536L * 1024L // 1.5 MB

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var activeTrackId: String? = null

    @Volatile
    private var activeWriter: CacheWriter? = null

    fun cancelPreload(reason: String = "") {
        val prevId = activeTrackId
        activeTrackId = null
        try {
            activeWriter?.cancel()
        } catch (_: Throwable) {}
        activeWriter = null
        activeJob?.cancel()
        activeJob = null
        if (!prevId.isNullOrBlank() && reason.isNotBlank()) {
            Log.d(TAG, "Cancelled preload for '$prevId' ($reason)")
        }
    }

    fun schedulePreload(
        context: Context,
        nextTrack: Track,
        quality: AudioQuality
    ) {
        if (nextTrack.isLocal ||
            nextTrack.mediaUri.startsWith("file:") ||
            nextTrack.mediaUri.startsWith("content:")
        ) {
            return
        }

        val appCtx = context.applicationContext ?: context
        if (activeTrackId == nextTrack.id && activeJob?.isActive == true) {
            return
        }

        val memUrl = YouTubeAudioExtractor.getCachedStreamUrl(nextTrack.id)
        val cachedEntry = VybeMediaCache.findBestCachedEntry(
            context = appCtx,
            trackId = nextTrack.id,
            streamUrl = memUrl,
            minPartialBytes = PRELOAD_BYTES
        )
        if (cachedEntry != null && memUrl != null) {
            Log.d(TAG, "Next track '${nextTrack.title}' already warm (${cachedEntry.cachedBytes / 1024} KB cached + fresh URL)")
            return
        }

        cancelPreload("superseded by ${nextTrack.title}")
        activeTrackId = nextTrack.id

        activeJob = scope.launch {
            var writer: CacheWriter? = null
            try {
                // Give active track 2.5s uncontested network priority
                delay(PRELOAD_DELAY_MS)
                ensureActive()

                val resolvedUrl = YouTubeAudioExtractor.preloadStream(nextTrack, quality)
                if (resolvedUrl.isNullOrBlank() || YouTubeAudioExtractor.isPreviewUrl(resolvedUrl)) {
                    return@launch
                }
                ensureActive()

                val itag = YouTubeAudioExtractor.getCachedTrackItag(nextTrack.id)
                val cacheKey = YouTubeAudioExtractor.getCacheKeyForTrack(nextTrack.id, itag, resolvedUrl)

                if (VybeMediaCache.hasCachedBytesForKey(appCtx, cacheKey, PRELOAD_BYTES)) {
                    Log.d(TAG, "CacheWriter skipped '${nextTrack.title}' ($cacheKey already has >= 1.5 MB)")
                    return@launch
                }

                val youtubeHttpFactory = DefaultHttpDataSource.Factory()
                    .setAllowCrossProtocolRedirects(true)
                    .setUserAgent(YouTubeAudioExtractor.YOUTUBE_STREAM_USER_AGENT)
                    .setDefaultRequestProperties(
                        mapOf(
                            "Accept" to "*/*",
                            "Accept-Encoding" to "identity"
                        )
                    )
                    .setConnectTimeoutMs(12_000)
                    .setReadTimeoutMs(15_000)

                val standardHttpFactory = DefaultHttpDataSource.Factory()
                    .setAllowCrossProtocolRedirects(true)
                    .setDefaultRequestProperties(mapOf("Accept" to "*/*"))
                    .setConnectTimeoutMs(12_000)
                    .setReadTimeoutMs(15_000)

                val chunkedFactory = YouTubeChunkedDataSourceFactory(
                    httpDataSourceFactory = youtubeHttpFactory,
                    standardHttpDataSourceFactory = standardHttpFactory
                )
                val upstreamFactory = DefaultDataSource.Factory(appCtx, chunkedFactory)
                val cache = VybeMediaCache.getInstance(appCtx)
                val cacheDataSinkFactory = CacheDataSink.Factory()
                    .setCache(cache)
                    .setFragmentSize(512 * 1024L)

                val cacheDataSource = CacheDataSource.Factory()
                    .setCache(cache)
                    .setUpstreamDataSourceFactory(upstreamFactory)
                    .setCacheWriteDataSinkFactory(cacheDataSinkFactory)
                    .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                    .createDataSource()

                val dataSpec = DataSpec.Builder()
                    .setUri(Uri.parse(resolvedUrl))
                    .setKey(cacheKey)
                    .setPosition(0L)
                    .setLength(PRELOAD_BYTES)
                    .build()

                writer = CacheWriter(
                    cacheDataSource,
                    dataSpec,
                    ByteArray(32 * 1024)
                ) { _, bytesCached, _ ->
                    if (!kotlinx.coroutines.CoroutineScope(coroutineContext).let { activeTrackId == nextTrack.id }) {
                        writer?.cancel()
                    }
                    if (bytesCached >= PRELOAD_BYTES) {
                        // CacheWriter stops naturally at dataSpec.length; keep lightweight
                    }
                }
                activeWriter = writer

                Log.i(TAG, "Preloading 1.5 MB for next track '${nextTrack.title}' [key=$cacheKey]")
                writer.cache()
                Log.i(TAG, "Preloaded '${nextTrack.title}' into VybeMediaCache [key=$cacheKey]")
            } catch (_: CancellationException) {
                try { writer?.cancel() } catch (_: Throwable) {}
            } catch (e: Exception) {
                val msg = e.message.orEmpty()
                if (!msg.contains("cancel", ignoreCase = true)) {
                    Log.w(TAG, "Preload failed softly for '${nextTrack.title}': $msg")
                }
            } finally {
                if (activeWriter === writer) {
                    activeWriter = null
                }
                if (activeTrackId == nextTrack.id) {
                    activeTrackId = null
                }
            }
        }
    }
}
