package com.vybe.music.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.vybe.music.data.audio.VybeAudioEffectsManager
import com.vybe.music.data.audio.VybeMediaCache
import com.vybe.music.data.audio.YouTubeAudioExtractor
import com.vybe.music.data.audio.YouTubeChunkedDataSourceFactory
import com.vybe.music.model.AudioQuality
import com.vybe.music.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@UnstableApi
class VybePlaybackService : MediaSessionService() {

    private var player: ExoPlayer? = null
    private var mediaSession: MediaSession? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var lastErrorTrackId: String? = null
    private var errorRetryCount = 0
    private var bufferingWatchdogJob: Job? = null
    private val isRecoveringTrack = java.util.concurrent.atomic.AtomicBoolean(false)
    private val mediaTransitionGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    override fun onCreate() {
        super.onCreate()
        instance = this
        try {
            createNotificationChannel()

            val youtubeHttpDataSourceFactory = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setUserAgent(YouTubeAudioExtractor.YOUTUBE_STREAM_USER_AGENT)
                .setDefaultRequestProperties(
                    mapOf(
                        "Accept" to "*/*",
                        "Accept-Encoding" to "identity"
                    )
                )
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(20000)

            val standardHttpDataSourceFactory = DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setDefaultRequestProperties(
                    mapOf(
                        "Accept" to "*/*"
                    )
                )
                .setConnectTimeoutMs(15000)
                .setReadTimeoutMs(20000)

            val chunkedHttpFactory = YouTubeChunkedDataSourceFactory(
                httpDataSourceFactory = youtubeHttpDataSourceFactory,
                standardHttpDataSourceFactory = standardHttpDataSourceFactory
            )
            val upstreamDataSourceFactory = DefaultDataSource.Factory(this, chunkedHttpFactory)

            // ── Persistent 250MB SimpleCache with customCacheKey = track.id ──
            val mediaCache = VybeMediaCache.getInstance(this)
            val cacheDataSinkFactory = CacheDataSink.Factory()
                .setCache(mediaCache)
                .setFragmentSize(512 * 1024L)

            val cacheDataSourceFactory = CacheDataSource.Factory()
                .setCache(mediaCache)
                .setUpstreamDataSourceFactory(upstreamDataSourceFactory)
                .setCacheWriteDataSinkFactory(cacheDataSinkFactory)
                .setCacheKeyFactory { dataSpec ->
                    dataSpec.key?.takeIf { it.startsWith("vybe_c2_") }
                        ?: VybeMediaCache.buildStreamCacheKey(
                            source = "raw",
                            trackId = dataSpec.uri.host ?: "net",
                            streamUrl = dataSpec.uri.toString(),
                            itag = 0
                        )
                }
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

            val defaultMediaSourceFactory = DefaultMediaSourceFactory(this)
                .setDataSourceFactory(cacheDataSourceFactory)

            val mediaSourceFactory = object : MediaSource.Factory {
                override fun createMediaSource(mediaItem: androidx.media3.common.MediaItem): MediaSource {
                    val audioUrl = mediaItem.mediaMetadata.extras?.getString("video_audio_url")
                    val videoUri = mediaItem.localConfiguration?.uri
                    if (!audioUrl.isNullOrBlank() && videoUri != null && audioUrl != videoUri.toString()) {
                        Log.i("VybePlaybackService", "Creating MergingMediaSource for unified video+audio stream from exact same videoId")
                        val videoItem = mediaItem.buildUpon().setUri(videoUri).build()
                        val audioItem = mediaItem.buildUpon().setUri(audioUrl).build()
                        val videoSource = defaultMediaSourceFactory.createMediaSource(videoItem)
                        val audioSource = defaultMediaSourceFactory.createMediaSource(audioItem)
                        return MergingMediaSource(true, true, videoSource, audioSource)
                    }
                    return defaultMediaSourceFactory.createMediaSource(mediaItem)
                }

                override fun getSupportedTypes(): IntArray = defaultMediaSourceFactory.supportedTypes
                override fun setDrmSessionManagerProvider(drmSessionManagerProvider: androidx.media3.exoplayer.drm.DrmSessionManagerProvider) = apply {
                    defaultMediaSourceFactory.setDrmSessionManagerProvider(drmSessionManagerProvider)
                }
                override fun setLoadErrorHandlingPolicy(loadErrorHandlingPolicy: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy) = apply {
                    defaultMediaSourceFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
                }
            }

            val musicAudioAttributes = AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .setUsage(C.USAGE_MEDIA)
                .build()

            val renderersFactory = DefaultRenderersFactory(this).apply {
                setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            }

            // ── Fast-Start LoadControl (600ms initial buffer, 1200ms rebuffer) ──
            val loadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    /* minBufferMs = */ 15_000,
                    /* maxBufferMs = */ 50_000,
                    /* bufferForPlaybackMs = */ 600,
                    /* bufferForPlaybackAfterRebufferMs = */ 1_200
                )
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()

            val exoPlayer = ExoPlayer.Builder(this, renderersFactory)
                .setMediaSourceFactory(mediaSourceFactory)
                .setLoadControl(loadControl)
                .setSeekParameters(SeekParameters.CLOSEST_SYNC)
                .setAudioAttributes(musicAudioAttributes, /* handleAudioFocus = */ true)
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .build()

            // Disable silence skipping so vocals & beats never sound choppy or metallic
            exoPlayer.skipSilenceEnabled = false
            exoPlayer.volume = 1f

            // Initialize safe in-app studio audio equalizer & system audio effect bridge
            val audioSessionId = exoPlayer.audioSessionId
            if (audioSessionId > 0) {
                VybeAudioEffectsManager.init(this, audioSessionId)
            }

            exoPlayer.addListener(object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    mediaTransitionGeneration.incrementAndGet()
                    bufferingWatchdogJob?.cancel()
                    exoPlayer.playbackParameters = PlaybackParameters(1.0f, 1.0f)
                    lastErrorTrackId = null
                    errorRetryCount = 0
                    isRecoveringTrack.set(false)
                    val host = mediaItem?.localConfiguration?.uri?.host ?: "unknown"
                    Log.i(
                        "VybePlayback",
                        "Track start id=${mediaItem?.mediaId} host=$host state=${exoPlayer.playbackState} playWhenReady=${exoPlayer.playWhenReady} suppression=${exoPlayer.playbackSuppressionReason} isPlaying=${exoPlayer.isPlaying} session=${exoPlayer.audioSessionId}"
                    )
                }

                override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                    val item = exoPlayer.currentMediaItem
                    val host = item?.localConfiguration?.uri?.host ?: "unknown"
                    Log.i(
                        "VybePlayback",
                        "SuppressionChanged suppression=$playbackSuppressionReason state=${exoPlayer.playbackState} playWhenReady=${exoPlayer.playWhenReady} isPlaying=${exoPlayer.isPlaying} host=$host session=${exoPlayer.audioSessionId}"
                    )
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (playWhenReady) {
                        exoPlayer.playbackParameters = PlaybackParameters(1.0f, 1.0f)
                    }
                }

                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    if (audioSessionId > 0) {
                        VybeAudioEffectsManager.applyEffects(this@VybePlaybackService, audioSessionId)
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    val httpCode = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode ?: -1
                    val isRecoverable = error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
                        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                        error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
                        error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                        error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                        httpCode == 403 || httpCode == 410 || httpCode == 404 || httpCode == 503

                    Log.e(
                        TAG,
                        "ExoPlayer playback error [${error.errorCodeName} / code ${error.errorCode} / httpCode $httpCode]: ${error.message}",
                        error
                    )

                    val currentItem = exoPlayer.currentMediaItem
                    val trackId = currentItem?.mediaId ?: return
                    val currentUriStr = currentItem.localConfiguration?.uri?.toString()
                    val failingCacheKey = currentItem.localConfiguration?.customCacheKey
                    val errorGen = mediaTransitionGeneration.get()
                    val resumePos = maxOf(0L, exoPlayer.currentPosition)

                    // ── Single-Owner Automatic Stream Drop / 403 Recovery (Atomic Guard) ──
                    if (isRecoverable) {
                        if (!isRecoveringTrack.compareAndSet(false, true)) {
                            Log.w(TAG, "Stream recovery already in progress for '$trackId', ignoring duplicate trigger")
                            return
                        }

                        if (trackId != lastErrorTrackId) {
                            lastErrorTrackId = trackId
                            errorRetryCount = 0
                        }

                        if (errorRetryCount < 3) {
                            errorRetryCount++
                            val failingClient = YouTubeAudioExtractor.getClientNameForTrack(trackId)
                            Log.i(TAG, "Single-owner recovery attempt $errorRetryCount for '$trackId' [httpCode=$httpCode, failingClient=$failingClient] at ${resumePos}ms...")

                            val itag = YouTubeAudioExtractor.getCachedTrackItag(trackId)
                            val cacheKey = failingCacheKey ?: YouTubeAudioExtractor.getCacheKeyForTrack(trackId, itag, currentUriStr)
                            VybeMediaCache.evictCacheKey(this@VybePlaybackService, cacheKey)
                            VybeMediaCache.evictCacheKey(this@VybePlaybackService, trackId)

                            if (httpCode == 403) {
                                // Exclude/skip failing client on retry
                                YouTubeAudioExtractor.blacklistClientForTrack(trackId, failingClient)
                            }

                            // Invalidate stale stream URL in cache
                            YouTubeAudioExtractor.invalidateStream(trackId)

                            serviceScope.launch {
                                try {
                                    delay(errorRetryCount * 250L)
                                    val dummyTrack = Track(
                                        id = trackId,
                                        title = currentItem.mediaMetadata.title?.toString() ?: "",
                                        artist = currentItem.mediaMetadata.artist?.toString() ?: "",
                                        album = currentItem.mediaMetadata.albumTitle?.toString() ?: "",
                                        durationMs = 0L,
                                        artworkUrl = currentItem.mediaMetadata.artworkUri?.toString() ?: ""
                                    )

                                    val fallbackCandidate = if (httpCode == 403) {
                                        YouTubeAudioExtractor.getNextFallbackStream(trackId, failedHttpCode = 403)
                                    } else null

                                    val freshUrl = fallbackCandidate?.url ?: YouTubeAudioExtractor.extractAudioStream(
                                        dummyTrack,
                                        AudioQuality.MAX,
                                        forceRefresh = true,
                                        excludeClient = if (httpCode == 403) failingClient else null
                                    )

                                    if (!freshUrl.isNullOrBlank() && !YouTubeAudioExtractor.isPreviewUrl(freshUrl)) {
                                        withContext(Dispatchers.Main) {
                                            if (mediaTransitionGeneration.get() != errorGen || exoPlayer.currentMediaItem?.mediaId != trackId) {
                                                Log.w(TAG, "Aborting stale error recovery for '$trackId' (track changed)")
                                                return@withContext
                                            }
                                            val newItag = YouTubeAudioExtractor.getCachedTrackItag(trackId)
                                            val newCacheKey = YouTubeAudioExtractor.getCacheKeyForTrack(trackId, newItag, freshUrl)
                                            val newMediaItem = currentItem.buildUpon()
                                                .setUri(freshUrl)
                                                .setCustomCacheKey(newCacheKey)
                                                .build()
                                            val curIndex = exoPlayer.currentMediaItemIndex
                                            exoPlayer.replaceMediaItem(curIndex, newMediaItem)
                                            exoPlayer.seekTo(curIndex, resumePos)
                                            exoPlayer.prepare()
                                            exoPlayer.playWhenReady = true
                                            exoPlayer.volume = 1f
                                            exoPlayer.play()
                                            Log.i(TAG, "Successfully resumed playback after single-owner recovery for '$trackId' at ${resumePos}ms")
                                        }
                                    } else {
                                        Log.e(TAG, "Single-owner recovery found no playable stream for '$trackId'")
                                    }
                                } catch (e: Exception) {
                                    Log.e(TAG, "Failed stream recovery: ${e.message}", e)
                                } finally {
                                    isRecoveringTrack.set(false)
                                }
                            }
                            return
                        } else {
                            isRecoveringTrack.set(false)
                        }
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    when (playbackState) {
                        Player.STATE_BUFFERING -> {
                            Log.d(TAG, "ExoPlayer: Buffering stream...")
                            bufferingWatchdogJob?.cancel()
                            if (exoPlayer.playWhenReady) {
                                bufferingWatchdogJob = serviceScope.launch(Dispatchers.Main) {
                                    delay(8000L)
                                    if (exoPlayer.playbackState == Player.STATE_BUFFERING && exoPlayer.playWhenReady) {
                                        val currentItem = exoPlayer.currentMediaItem
                                        val trackId = currentItem?.mediaId ?: return@launch
                                        val currentUriStr = currentItem.localConfiguration?.uri?.toString()
                                        val failingCacheKey = currentItem.localConfiguration?.customCacheKey
                                        val watchdogGen = mediaTransitionGeneration.get()
                                        val resumePos = maxOf(0L, exoPlayer.currentPosition)
                                        Log.e(
                                            "VybeAudio",
                                            "Stream stalled in STATE_BUFFERING for >8s on track '${currentItem.mediaMetadata.title}' (id=$trackId, pos=${resumePos}ms). Triggering fallback..."
                                        )

                                        if (!isRecoveringTrack.compareAndSet(false, true)) {
                                            Log.d(TAG, "Watchdog: Recovery already in progress, skipping watchdog fallback")
                                            return@launch
                                        }

                                        try {
                                            val curItag = YouTubeAudioExtractor.getCachedTrackItag(trackId)
                                            VybeMediaCache.evictCacheKey(
                                                this@VybePlaybackService,
                                                failingCacheKey ?: YouTubeAudioExtractor.getCacheKeyForTrack(trackId, curItag, currentUriStr)
                                            )
                                            VybeMediaCache.evictCacheKey(this@VybePlaybackService, trackId)

                                            var fallbackItag = -1
                                            val targetUrl = withContext(Dispatchers.IO) {
                                                val fallback = YouTubeAudioExtractor.getNextFallbackStream(trackId)
                                                if (fallback != null) {
                                                    fallbackItag = fallback.itag
                                                    fallback.url
                                                } else {
                                                    YouTubeAudioExtractor.invalidateStream(trackId)
                                                    val dummy = Track(
                                                        id = trackId,
                                                        title = currentItem.mediaMetadata.title?.toString() ?: "",
                                                        artist = currentItem.mediaMetadata.artist?.toString() ?: "",
                                                        album = currentItem.mediaMetadata.albumTitle?.toString() ?: "",
                                                        durationMs = 0L,
                                                        artworkUrl = currentItem.mediaMetadata.artworkUri?.toString() ?: ""
                                                    )
                                                    val url = YouTubeAudioExtractor.extractAudioStream(dummy, AudioQuality.MAX, forceRefresh = true)
                                                    fallbackItag = YouTubeAudioExtractor.getCachedTrackItag(trackId)
                                                    url
                                                }
                                            }

                                            if (!targetUrl.isNullOrBlank() && !YouTubeAudioExtractor.isPreviewUrl(targetUrl)) {
                                                if (mediaTransitionGeneration.get() != watchdogGen || exoPlayer.currentMediaItem?.mediaId != trackId) {
                                                    Log.w("VybeAudio", "Aborting stale watchdog fallback for '$trackId' (track changed)")
                                                    return@launch
                                                }
                                                val cacheKey = YouTubeAudioExtractor.getCacheKeyForTrack(trackId, fallbackItag, targetUrl)
                                                val newMediaItem = currentItem.buildUpon()
                                                    .setUri(targetUrl)
                                                    .setCustomCacheKey(cacheKey)
                                                    .build()
                                                val curIndex = exoPlayer.currentMediaItemIndex
                                                exoPlayer.replaceMediaItem(curIndex, newMediaItem)
                                                exoPlayer.seekTo(curIndex, resumePos)
                                                exoPlayer.prepare()
                                                exoPlayer.playWhenReady = true
                                                exoPlayer.volume = 1f
                                                exoPlayer.play()
                                                Log.i("VybeAudio", "Successfully resumed playback via fallback stream for '$trackId'")
                                            }
                                        } finally {
                                            isRecoveringTrack.set(false)
                                        }
                                    }
                                }
                            }
                        }
                        Player.STATE_READY -> {
                            bufferingWatchdogJob?.cancel()
                            val curItem = exoPlayer.currentMediaItem
                            val host = curItem?.localConfiguration?.uri?.host ?: "unknown"
                            Log.i(
                                "VybePlayback",
                                "STATE_READY id=${curItem?.mediaId} host=$host playWhenReady=${exoPlayer.playWhenReady} suppression=${exoPlayer.playbackSuppressionReason} isPlaying=${exoPlayer.isPlaying} session=${exoPlayer.audioSessionId}"
                            )
                        }
                        Player.STATE_ENDED -> {
                            bufferingWatchdogJob?.cancel()
                            Log.d(TAG, "ExoPlayer: Playback ended")
                        }
                        Player.STATE_IDLE -> {
                            bufferingWatchdogJob?.cancel()
                            Log.d(TAG, "ExoPlayer: Idle")
                        }
                    }
                }
            })

            player = exoPlayer

            val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
            val sessionActivityPendingIntent = if (launchIntent != null) {
                PendingIntent.getActivity(
                    this,
                    0,
                    launchIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            } else null

            val sessionCallback = object : MediaSession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo
                ): MediaSession.ConnectionResult {
                    val sessionCommands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().build()
                    val playerCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                        .add(Player.COMMAND_SEEK_TO_NEXT)
                        .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                        .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                        .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                        .add(Player.COMMAND_PLAY_PAUSE)
                        .add(Player.COMMAND_STOP)
                        .add(Player.COMMAND_SET_VIDEO_SURFACE)
                        .add(Player.COMMAND_SET_VOLUME)
                        .add(Player.COMMAND_GET_VOLUME)
                        .build()

                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(sessionCommands)
                        .setAvailablePlayerCommands(playerCommands)
                        .build()
                }
            }

            val sessionBuilder = MediaSession.Builder(this, exoPlayer)
                .setId("VybeMediaSession")
                .setCallback(sessionCallback)

            if (sessionActivityPendingIntent != null) {
                sessionBuilder.setSessionActivity(sessionActivityPendingIntent)
            }

            mediaSession = sessionBuilder.build()
            Log.d(TAG, "VybePlaybackService initialized with Media3 ExoPlayer, SimpleCache & AudioEffectsManager")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize VybePlaybackService: ${e.message}", e)
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        try {
            val player = mediaSession?.player
            if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
                stopSelf()
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onDestroy() {
        if (instance == this) {
            instance = null
        }
        try {
            bufferingWatchdogJob?.cancel()
            bufferingWatchdogJob = null
            VybeAudioEffectsManager.release(this)
            serviceScope.cancel()
            mediaSession?.run {
                player.release()
                release()
                mediaSession = null
            }
            player = null
        } catch (e: Exception) {
            e.printStackTrace()
        }
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Vybe Playback",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Vybe Background Music Playback"
                    setShowBadge(false)
                }
                val notificationManager = getSystemService(NotificationManager::class.java)
                notificationManager?.createNotificationChannel(channel)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    companion object {
        private const val TAG = "VybePlaybackService"
        const val CHANNEL_ID = "vybe_playback_channel"

        @Volatile
        private var instance: VybePlaybackService? = null

        fun getAudioSessionId(): Int {
            return instance?.player?.audioSessionId ?: 0
        }

        fun applyAudioEffects(context: Context) {
            val sessionId = getAudioSessionId()
            if (sessionId > 0) {
                VybeAudioEffectsManager.applyEffects(context, sessionId)
            }
        }
    }
}
