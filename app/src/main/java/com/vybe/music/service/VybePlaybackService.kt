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

    override fun onCreate() {
        super.onCreate()
        instance = this
        try {
            createNotificationChannel()

            val httpDataSourceFactory = DefaultHttpDataSource.Factory()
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

            val chunkedHttpFactory = YouTubeChunkedDataSourceFactory(httpDataSourceFactory)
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
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

            val defaultMediaSourceFactory = DefaultMediaSourceFactory(this)
                .setDataSourceFactory(cacheDataSourceFactory)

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
                .setMediaSourceFactory(defaultMediaSourceFactory)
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
                    bufferingWatchdogJob?.cancel()
                    exoPlayer.playbackParameters = PlaybackParameters(1.0f, 1.0f)
                    lastErrorTrackId = null
                    errorRetryCount = 0
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (playWhenReady) {
                        exoPlayer.volume = 1f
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
                    val resumePos = maxOf(0L, exoPlayer.currentPosition)

                    // ── Automatic Stream Drop / 403 Recovery (Never Silently Quit) ──
                    if (isRecoverable) {
                        if (trackId != lastErrorTrackId) {
                            lastErrorTrackId = trackId
                            errorRetryCount = 0
                        }

                        if (errorRetryCount < 2) {
                            errorRetryCount++
                            Log.i(TAG, "Stream drop / 403 recovery attempt $errorRetryCount for '$trackId' at ${resumePos}ms...")

                            // Invalidate stale stream URL in cache
                            YouTubeAudioExtractor.invalidateStream(trackId)

                            serviceScope.launch {
                                delay(errorRetryCount * 300L)
                                try {
                                    val dummyTrack = Track(
                                        id = trackId,
                                        title = currentItem.mediaMetadata.title?.toString() ?: "",
                                        artist = currentItem.mediaMetadata.artist?.toString() ?: "",
                                        album = currentItem.mediaMetadata.albumTitle?.toString() ?: "",
                                        durationMs = 0L,
                                        artworkUrl = currentItem.mediaMetadata.artworkUri?.toString() ?: ""
                                    )
                                    val freshUrl = YouTubeAudioExtractor.extractAudioStream(dummyTrack, AudioQuality.MAX, forceRefresh = true)
                                    if (!freshUrl.isNullOrBlank() && !YouTubeAudioExtractor.isPreviewUrl(freshUrl)) {
                                        withContext(Dispatchers.Main) {
                                            val itag = YouTubeAudioExtractor.getCachedTrackItag(trackId)
                                            val cacheKey = YouTubeAudioExtractor.getCacheKeyForTrack(trackId, itag)
                                            val newMediaItem = currentItem.buildUpon()
                                                .setUri(freshUrl)
                                                .setCustomCacheKey(cacheKey)
                                                .build()
                                            val curIndex = exoPlayer.currentMediaItemIndex
                                            exoPlayer.replaceMediaItem(curIndex, newMediaItem)
                                            exoPlayer.seekTo(curIndex, resumePos)
                                            exoPlayer.prepare()
                                            exoPlayer.playWhenReady = true
                                            exoPlayer.volume = 1f
                                            exoPlayer.play()
                                            Log.i(TAG, "Successfully resumed playback after stream recovery for '$trackId'")
                                        }
                                    }
                                } catch (e: Exception) {
                                    Log.e(TAG, "Failed stream recovery: ${e.message}", e)
                                }
                            }
                            return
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
                                        val resumePos = maxOf(0L, exoPlayer.currentPosition)
                                        Log.e(
                                            "VybeAudio",
                                            "Stream stalled in STATE_BUFFERING for >8s on track '${currentItem.mediaMetadata.title}' (id=$trackId, pos=${resumePos}ms). Triggering fallback..."
                                        )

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
                                            val cacheKey = YouTubeAudioExtractor.getCacheKeyForTrack(trackId, fallbackItag)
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
                                    }
                                }
                            }
                        }
                        Player.STATE_READY -> {
                            bufferingWatchdogJob?.cancel()
                            exoPlayer.volume = 1f
                            Log.d(TAG, "ExoPlayer: Stream ready, playing=${exoPlayer.isPlaying}, items=${exoPlayer.mediaItemCount}")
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
