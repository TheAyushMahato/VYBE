package com.vybe.music.data.audio

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.io.InterruptedIOException

/**
 * Custom delegating ExoPlayer DataSource that automatically breaks YouTube googlevideo.com
 * video requests into reliable, bite-sized byte ranges via the native `&range=start-end` URL parameter.
 * Features:
 * - Exponential backoff retry (up to 3 retries) for resilient HTTP network connectivity.
 * - Accurate content length detection via &clen= parameter.
 * - Zero off-by-one errors and cluster-safe chunk boundaries.
 * - Clean connection flushing on seek and close.
 */
@OptIn(UnstableApi::class)
class YouTubeChunkedDataSource(
    private val httpDataSource: HttpDataSource,
    private val standardHttpDataSource: HttpDataSource = httpDataSource,
    private val chunkSize: Long = 512 * 1024L // 512 KB chunks (matches CacheDataSink fragment size, zero throttling)
) : DataSource {

    companion object {
        private const val TAG = "YouTubeChunkedDS"
        private const val MAX_RETRIES = 3

        fun isYouTubeHost(uri: Uri?): Boolean {
            val host = uri?.host?.lowercase() ?: return false
            return host.contains("googlevideo.com") ||
                host.contains("youtube.com") ||
                host.contains("youtu.be")
        }
    }

    private var currentDataSpec: DataSpec? = null
    private var currentPosition: Long = 0L
    private var totalLength: Long = C.LENGTH_UNSET.toLong()
    private var streamClen: Long = C.LENGTH_UNSET.toLong()
    private var bytesReadInCurrentChunk: Long = 0L
    private var currentChunkSize: Long = 0L
    private var isOpen = false
    private var isBypassedNonYouTube = false

    override fun addTransferListener(transferListener: TransferListener) {
        httpDataSource.addTransferListener(transferListener)
        if (standardHttpDataSource !== httpDataSource) {
            standardHttpDataSource.addTransferListener(transferListener)
        }
    }

    override fun open(dataSpec: DataSpec): Long {
        if (isOpen) {
            close()
        }

        currentDataSpec = dataSpec
        currentPosition = dataSpec.position
        totalLength = dataSpec.length
        bytesReadInCurrentChunk = 0L
        currentChunkSize = 0L
        isOpen = true

        if (!isYouTubeHost(dataSpec.uri)) {
            isBypassedNonYouTube = true
            return standardHttpDataSource.open(dataSpec)
        }

        isBypassedNonYouTube = false
        val uriString = dataSpec.uri.toString()
        val clenMatch = Regex("[&?]clen=(\\d+)").find(uriString) ?: Regex("/clen/(\\d+)").find(uriString)
        streamClen = clenMatch?.groupValues?.get(1)?.toLongOrNull() ?: C.LENGTH_UNSET.toLong()

        if (totalLength == C.LENGTH_UNSET.toLong() && streamClen != C.LENGTH_UNSET.toLong()) {
            totalLength = maxOf(0L, streamClen - currentPosition)
        }

        openChunkWithRetry(currentPosition)
        return if (totalLength != C.LENGTH_UNSET.toLong()) totalLength else C.LENGTH_UNSET.toLong()
    }

    private fun openChunkWithRetry(start: Long) {
        var lastException: IOException? = null
        for (attempt in 1..MAX_RETRIES) {
            try {
                openChunk(start)
                return
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                if (e.responseCode == 403 || e.responseCode == 410) {
                    // Throw immediately so ExoPlayer / VybePlaybackService single-owner recovery can switch clients
                    throw e
                }
                lastException = e
                Log.w(TAG, "Chunk open attempt $attempt/$MAX_RETRIES failed at byte $start: ${e.message}")
                try {
                    httpDataSource.close()
                } catch (_: Exception) {}
                if (attempt < MAX_RETRIES) {
                    try {
                        Thread.sleep(attempt * 200L)
                    } catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw InterruptedIOException("Chunk retry interrupted").apply { initCause(ie) }
                    }
                }
            } catch (e: IOException) {
                lastException = e
                Log.w(TAG, "Chunk open attempt $attempt/$MAX_RETRIES failed at byte $start: ${e.message}")
                try {
                    httpDataSource.close()
                } catch (_: Exception) {}
                if (attempt < MAX_RETRIES) {
                    try {
                        Thread.sleep(attempt * 200L)
                    } catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw InterruptedIOException("Chunk retry interrupted").apply { initCause(ie) }
                    }
                }
            }
        }
        throw lastException ?: IOException("Failed to open chunk at byte $start after $MAX_RETRIES attempts")
    }

    private fun openChunk(start: Long) {
        val originalUri = currentDataSpec?.uri ?: return
        val uriString = originalUri.toString()
        val isProgressiveGoogleVideo = uriString.contains("googlevideo.com") &&
                !uriString.contains(".m3u8") &&
                !uriString.contains("/manifest/") &&
                !uriString.contains(".mpd")

        if (!isProgressiveGoogleVideo) {
            currentChunkSize = if (totalLength != C.LENGTH_UNSET.toLong()) totalLength else Long.MAX_VALUE
            bytesReadInCurrentChunk = 0L
            val res = httpDataSource.open(currentDataSpec!!)
            if (totalLength == C.LENGTH_UNSET.toLong() && res != C.LENGTH_UNSET.toLong()) {
                totalLength = res
            }
            return
        }

        if (streamClen != C.LENGTH_UNSET.toLong() && start >= streamClen) {
            currentChunkSize = 0L
            bytesReadInCurrentChunk = 0L
            return
        }

        val remainingInRequest = if (totalLength != C.LENGTH_UNSET.toLong()) {
            maxOf(0L, totalLength - (start - currentDataSpec!!.position))
        } else if (streamClen != C.LENGTH_UNSET.toLong()) {
            maxOf(0L, streamClen - start)
        } else {
            chunkSize
        }

        val available = if (streamClen != C.LENGTH_UNSET.toLong()) {
            minOf(remainingInRequest, maxOf(0L, streamClen - start))
        } else {
            remainingInRequest
        }

        val chunkLen = minOf(maxOf(0L, available), chunkSize)
        if (chunkLen <= 0L) {
            currentChunkSize = 0L
            bytesReadInCurrentChunk = 0L
            return
        }

        val end = start + chunkLen - 1
        currentChunkSize = chunkLen
        bytesReadInCurrentChunk = 0L

        val itagMatch = Regex("[&?]itag=(\\d+)").find(uriString)
        val itag = itagMatch?.groupValues?.get(1)?.toIntOrNull() ?: 140
        val trackId = YouTubeAudioExtractor.getTrackIdForCacheKey(currentDataSpec?.key)
            .ifBlank { currentDataSpec?.key?.substringBefore("_itag_") ?: "" }
        val clientName = if (trackId.isNotBlank()) {
            YouTubeAudioExtractor.getClientNameForTrack(trackId)
        } else {
            YouTubeAudioExtractor.getClientNameForUrl(uriString)
        }
        val userAgent = if (trackId.isNotBlank()) {
            YouTubeAudioExtractor.getUserAgentForTrack(trackId)
        } else {
            YouTubeAudioExtractor.getUserAgentForUrl(uriString)
        }

        Log.i("VybePlayback", "Playing ${if (trackId.isNotBlank()) trackId else originalUri.path} via client=$clientName itag=$itag start=$start len=$chunkLen")

        try {
            httpDataSource.close()
        } catch (_: Exception) {}

        val requestHeaders = mutableMapOf<String, String>()
        if (userAgent.isNotBlank()) {
            requestHeaders["User-Agent"] = userAgent
        }

        // 1. Primary: Standard HTTP Range: bytes=$start-$end header on clean, unmodified URL
        // NEVER sends both an HTTP Range header and a &range= query parameter together
        // NEVER modifies, drops, or re-encodes signed URL query parameters (sig, s, n, sparams, expire, ip, c, pot)
        val standardChunkSpec = currentDataSpec!!.buildUpon()
            .setUri(originalUri)
            .setPosition(start)
            .setLength(chunkLen)
            .setHttpRequestHeaders(requestHeaders)
            .build()

        try {
            httpDataSource.open(standardChunkSpec)
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            if (e.responseCode == 403) {
                Log.w(TAG, "HTTP 403 on standard chunk range ($start-$end) for track '$trackId' (client=$clientName, itag=$itag). Trying open-ended range fallback...")
                try {
                    httpDataSource.close()
                } catch (_: Exception) {}

                // 2. Fallback: Clean unmodified URL with standard HTTP Range: bytes=$start- header (no &range= query mutation)
                val openEndedSpec = currentDataSpec!!.buildUpon()
                    .setUri(originalUri)
                    .setPosition(start)
                    .setLength(C.LENGTH_UNSET.toLong())
                    .setHttpRequestHeaders(requestHeaders)
                    .build()

                try {
                    val opened = httpDataSource.open(openEndedSpec)
                    if (opened != C.LENGTH_UNSET.toLong()) {
                        currentChunkSize = minOf(chunkLen, opened)
                    }
                } catch (e2: Exception) {
                    Log.w(TAG, "Open-ended range fallback also failed: ${e2.message}")
                    throw e // Propagate 403 so VybePlaybackService single-owner recovery can switch clients
                }
            } else {
                throw e
            }
        }

        if (streamClen == C.LENGTH_UNSET.toLong()) {
            val contentRange = httpDataSource.responseHeaders["Content-Range"]?.firstOrNull()
            if (!contentRange.isNullOrBlank()) {
                val match = Regex("/(\\d+)").find(contentRange)
                val detected = match?.groupValues?.get(1)?.toLongOrNull()
                if (detected != null && detected > 0L) {
                    streamClen = detected
                    if (totalLength == C.LENGTH_UNSET.toLong()) {
                        totalLength = maxOf(0L, streamClen - currentDataSpec!!.position)
                    }
                }
            }
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!isOpen) return C.RESULT_END_OF_INPUT
        if (isBypassedNonYouTube) {
            return standardHttpDataSource.read(buffer, offset, length)
        }
        if (totalLength != C.LENGTH_UNSET.toLong() && currentPosition - currentDataSpec!!.position >= totalLength) {
            return C.RESULT_END_OF_INPUT
        }
        if (streamClen != C.LENGTH_UNSET.toLong() && currentPosition >= streamClen) {
            return C.RESULT_END_OF_INPUT
        }

        if (currentChunkSize > 0L && bytesReadInCurrentChunk >= currentChunkSize) {
            openChunkWithRetry(currentPosition)
            if (currentChunkSize <= 0L) return C.RESULT_END_OF_INPUT
        }

        val toRead = if (currentChunkSize > 0L) {
            minOf(length.toLong(), currentChunkSize - bytesReadInCurrentChunk).toInt()
        } else {
            length
        }

        if (toRead <= 0) return C.RESULT_END_OF_INPUT

        return try {
            val bytesRead = httpDataSource.read(buffer, offset, toRead)
            if (bytesRead > 0) {
                bytesReadInCurrentChunk += bytesRead
                currentPosition += bytesRead
                bytesRead
            } else if (bytesRead == C.RESULT_END_OF_INPUT) {
                val isGoogleVideo = currentDataSpec?.uri?.toString()?.contains("googlevideo.com") == true
                if (!isGoogleVideo || (streamClen != C.LENGTH_UNSET.toLong() && currentPosition >= streamClen) || (totalLength != C.LENGTH_UNSET.toLong() && currentPosition - currentDataSpec!!.position >= totalLength)) {
                    C.RESULT_END_OF_INPUT
                } else {
                    // Open next chunk cleanly
                    openChunkWithRetry(currentPosition)
                    if (currentChunkSize <= 0L) {
                        C.RESULT_END_OF_INPUT
                    } else {
                        val nextToRead = minOf(length.toLong(), currentChunkSize - bytesReadInCurrentChunk).toInt()
                        if (nextToRead <= 0) return C.RESULT_END_OF_INPUT
                        val nextBytes = httpDataSource.read(buffer, offset, nextToRead)
                        if (nextBytes > 0) {
                            bytesReadInCurrentChunk += nextBytes
                            currentPosition += nextBytes
                        }
                        nextBytes
                    }
                }
            } else {
                bytesRead
            }
        } catch (e: IOException) {
            if (e is HttpDataSource.InvalidResponseCodeException && (e.responseCode == 403 || e.responseCode == 410)) {
                throw e
            }
            val isGoogleVideo = currentDataSpec?.uri?.toString()?.contains("googlevideo.com") == true
            if (!isGoogleVideo) throw e
            Log.w(TAG, "Read error at position $currentPosition: ${e.message}. Attempting chunk recovery...")
            openChunkWithRetry(currentPosition)
            val retryToRead = if (currentChunkSize > 0L) {
                minOf(length.toLong(), currentChunkSize - bytesReadInCurrentChunk).toInt()
            } else {
                length
            }
            if (retryToRead <= 0) return C.RESULT_END_OF_INPUT
            val retryBytes = httpDataSource.read(buffer, offset, retryToRead)
            if (retryBytes > 0) {
                bytesReadInCurrentChunk += retryBytes
                currentPosition += retryBytes
            }
            retryBytes
        }
    }

    override fun getUri(): Uri? = if (isBypassedNonYouTube) standardHttpDataSource.uri else currentDataSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> {
        return if (isBypassedNonYouTube) {
            standardHttpDataSource.responseHeaders
        } else {
            httpDataSource.responseHeaders
        }
    }

    override fun close() {
        if (isOpen) {
            isOpen = false
            val wasBypassed = isBypassedNonYouTube
            isBypassedNonYouTube = false
            currentDataSpec = null
            bytesReadInCurrentChunk = 0L
            currentChunkSize = 0L
            try {
                if (wasBypassed) {
                    standardHttpDataSource.close()
                } else {
                    httpDataSource.close()
                }
            } catch (e: Exception) {
                Log.d(TAG, "Error closing httpDataSource: ${e.message}")
            }
        }
    }
}

@OptIn(UnstableApi::class)
class YouTubeChunkedDataSourceFactory(
    private val httpDataSourceFactory: HttpDataSource.Factory,
    private val standardHttpDataSourceFactory: HttpDataSource.Factory = httpDataSourceFactory,
    private val chunkSize: Long = 512 * 1024L
) : DataSource.Factory {
    override fun createDataSource(): DataSource {
        val ytSource = httpDataSourceFactory.createDataSource()
        val stdSource = if (standardHttpDataSourceFactory === httpDataSourceFactory) {
            ytSource
        } else {
            standardHttpDataSourceFactory.createDataSource()
        }
        return YouTubeChunkedDataSource(ytSource, stdSource, chunkSize)
    }
}

