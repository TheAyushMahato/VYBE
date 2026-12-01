package com.vybe.music.data.audio

import android.util.Base64
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.vybe.music.data.api.MusicApiService
import com.vybe.music.model.AudioQuality
import com.vybe.music.model.AudioTrackFormatInfo
import com.vybe.music.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

data class StreamCandidate(
    val url: String,
    val itag: Int,
    val mimeType: String,
    val bitrate: Int,
    val sampleRate: Int,
    val source: String,
    val label: String,
    val clientName: String = "ANDROID_VR",
    val userAgent: String = YouTubeAudioExtractor.ANDROID_VR_USER_AGENT
)

/**
 * Extracts and resolves the highest possible audio quality stream for tracks.
 * - Extracts YouTube InnerTube unthrottled adaptive audio streams with ANDROID_VR as #1 primary client.
 * - Prioritizes standard, universally playable streams: Opus (itag 251, 48kHz) -> AAC (itag 140, 44.1kHz).
 * - Propagates exact client User-Agent matching the extracting client.
 * - Automatically falls back to secondary clients (TVHTML5 / IOS / WEB_REMIX) or 320kbps studio master on 403.
 */
object YouTubeAudioExtractor {
    private const val TAG = "VYBE_PLAYER"
    private const val DES_KEY = "38346591"

    // Exact Oculus Quest 3 User-Agent for ANDROID_VR client
    const val ANDROID_VR_USER_AGENT = "com.google.android.apps.youtube.vr.oculus/1.61.48 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    const val YOUTUBE_STREAM_USER_AGENT = ANDROID_VR_USER_AGENT

    data class InnerTubeClient(
        val name: String,
        val version: String,
        val clientNumber: String,
        val userAgent: String,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val osName: String? = null,
        val osVersion: String? = null,
        val androidSdkVersion: Int? = null,
        val origin: String? = null
    )

    val CLIENT_ANDROID_VR = InnerTubeClient(
        name = "ANDROID_VR",
        version = "1.61.48",
        clientNumber = "28",
        userAgent = ANDROID_VR_USER_AGENT,
        deviceMake = "Oculus",
        deviceModel = "Quest 3",
        osName = "Android",
        osVersion = "12L",
        androidSdkVersion = 32
    )

    val CLIENT_TVHTML5 = InnerTubeClient(
        name = "TVHTML5_SIMPLY_EMBEDDED_PLAYER",
        version = "2.0",
        clientNumber = "85",
        userAgent = "Mozilla/5.0 (SMART-TV; Linux; Tizen 5.0) AppleWebKit/537.36 (KHTML, like Gecko) SamsungBrowser/2.2 Chrome/69.0.3497.106 TV Safari/537.36",
        deviceMake = "Samsung",
        deviceModel = "SmartTV",
        osName = "Tizen"
    )

    val CLIENT_IOS = InnerTubeClient(
        name = "IOS",
        version = "20.10.4",
        clientNumber = "5",
        userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
        deviceMake = "Apple",
        deviceModel = "iPhone16,2",
        osName = "iOS",
        osVersion = "18.3.2.22D82"
    )

    val CLIENT_ANDROID = InnerTubeClient(
        name = "ANDROID",
        version = "20.10.38",
        clientNumber = "3",
        userAgent = "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
        osName = "Android",
        osVersion = "14",
        androidSdkVersion = 34
    )

    val CLIENT_WEB_REMIX = InnerTubeClient(
        name = "WEB_REMIX",
        version = "1.20231201.01.00",
        clientNumber = "67",
        userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
        osName = "Windows",
        origin = "https://music.youtube.com"
    )

    val INNER_TUBE_CLIENTS = listOf(
        CLIENT_ANDROID_VR,
        CLIENT_IOS,
        CLIENT_ANDROID,
        CLIENT_TVHTML5,
        CLIENT_WEB_REMIX
    )

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val gson = Gson()
    private const val STREAM_CACHE_VERSION = "v7"
    data class CachedStream(val url: String, val expiresAtMillis: Long)
    private val streamUrlCache = ConcurrentHashMap<String, CachedStream>()
    private const val STREAM_CACHE_TTL_MS = 90 * 60 * 1000L // 90 minutes
    private val audioStreamCache = ConcurrentHashMap<String, String>()
    private val trackVideoIdCache = ConcurrentHashMap<String, String>()
    private val candidateDetailsCache = ConcurrentHashMap<String, Candidate>()
    private val formatInfoCache = ConcurrentHashMap<String, AudioTrackFormatInfo>()
    private val trackCandidatesMap = ConcurrentHashMap<String, List<StreamCandidate>>()
    private val currentCandidateIndexMap = ConcurrentHashMap<String, Int>()

    private val trackUserAgentMap = ConcurrentHashMap<String, String>()
    private val trackClientNameMap = ConcurrentHashMap<String, String>()
    private val trackSourceMap = ConcurrentHashMap<String, String>()
    private val cacheKeyToTrackIdMap = ConcurrentHashMap<String, String>()
    private val trackBlacklistedClientsMap = ConcurrentHashMap<String, MutableSet<String>>()
    private val urlUserAgentMap = ConcurrentHashMap<String, String>()
    private val urlClientNameMap = ConcurrentHashMap<String, String>()

    fun getUserAgentForTrack(trackId: String): String {
        return trackUserAgentMap[trackId] ?: ANDROID_VR_USER_AGENT
    }

    fun getClientNameForTrack(trackId: String): String {
        return trackClientNameMap[trackId] ?: "ANDROID_VR"
    }

    fun getUserAgentForUrl(url: String): String {
        return urlUserAgentMap[url] ?: ANDROID_VR_USER_AGENT
    }

    fun getClientNameForUrl(url: String): String {
        return urlClientNameMap[url] ?: "ANDROID_VR"
    }

    fun blacklistClientForTrack(trackId: String, clientName: String) {
        trackBlacklistedClientsMap.computeIfAbsent(trackId) { ConcurrentHashMap.newKeySet() }.add(clientName)
        Log.i(TAG, "Blacklisted client '$clientName' for track '$trackId'")
    }

    fun isClientBlacklisted(trackId: String, clientName: String): Boolean {
        return trackBlacklistedClientsMap[trackId]?.contains(clientName) == true
    }

    val REJECTED_UNOFFICIAL_KEYWORDS = listOf(
        "sped up", "speed up", "slowed", "reverb", "nightcore", "8d", "tiktok", "chipmunk",
        "pitched", "remix", "swag", "mba swag", "dj", "mashup", "unplugged", "acoustic",
        "reprise", "club mix", "party mix", "radio edit", "extended", "lofi", "lo-fi",
        "cover", "karaoke", "instrumental", "lyrics video", "live", "loop", "1 hour"
    )

    private val VARIANT_EDITION_KEYWORDS = listOf(
        "mba swag", "club mix", "party mix", "radio edit", "sped up", "speed up",
        "slowed", "reverb", "nightcore", "mashup", "unplugged", "acoustic",
        "reprise", "instrumental", "karaoke", "remix", "swag", "dj",
        "lofi", "lo-fi", "8d", "cover", "live", "extended"
    )

    private val EXTRA_BLOCKED_VARIANT_KEYWORDS = setOf(
        "karaoke", "cover", "tribute", "remix", "mba swag", "swag", "dj", "mashup"
    )

    fun extractVariantKeywords(text: String): Set<String> {
        val low = text.lowercase()
        if (low.isBlank()) return emptySet()
        return VARIANT_EDITION_KEYWORDS.filterTo(mutableSetOf()) { kw ->
            Regex("""(?:^|[^\p{L}\p{Nd}])${Regex.escape(kw)}(?:$|[^\p{L}\p{Nd}])""").containsMatchIn(low)
        }
    }

    /**
     * Symmetric Variant-Keyword Gate:
     * - Rejects ANY candidate introducing variant keywords (remix, mba swag, slowed, sped up, dj, etc.)
     *   that were NOT explicitly present in requestedTitle.
     * - Conversely, if requestedTitle explicitly asked for a variant, rejects candidates missing it.
     */
    fun passesVariantKeywordGate(
        requestedTitle: String,
        candidateTitle: String,
        candidateExtra: String = ""
    ): Boolean {
        val requestedVariants = extractVariantKeywords(requestedTitle)
        val candidateVariants = extractVariantKeywords(candidateTitle)
        val extraVariants = extractVariantKeywords(candidateExtra).filter { it in EXTRA_BLOCKED_VARIANT_KEYWORDS }

        if (candidateVariants.any { it !in requestedVariants }) return false
        if (extraVariants.any { it !in requestedVariants }) return false
        if (requestedVariants.isNotEmpty() && requestedVariants.none { it in candidateVariants }) {
            return false
        }
        return true
    }

    /**
     * Strict Duration-Match Tolerance Gate:
     * Rejects candidates whose duration differs from requestedDurationMs by more than
     * max(±15 seconds, ±12% of track length) when known (> 30s).
     */
    fun isDurationWithinTolerance(requestedDurationMs: Long, candidateDurationMs: Long): Boolean {
        if (requestedDurationMs <= 30_000L || candidateDurationMs <= 0L) return true
        val diffMs = kotlin.math.abs(candidateDurationMs - requestedDurationMs)
        val maxAllowedMs = maxOf(15_000L, (requestedDurationMs * 0.12).toLong())
        return diffMs <= maxAllowedMs
    }

    val VERIFIED_RECORD_LABELS = listOf(
        "t-series", "tseries", "zee music", "sony music", "indie music label", "yrf", "yash raj",
        "speed records", "tips official", "tips music", "saregama", "universal music",
        "warner music", "vevo", "atlantic records", "columbia records", "def jam",
        "interscope", "republic records", "spinnin'", "monstercat", "ultra music"
    )

    fun isUnofficialUpload(title: String, artist: String): Boolean {
        return extractVariantKeywords(title).isNotEmpty() ||
            extractVariantKeywords(artist).any { it in EXTRA_BLOCKED_VARIANT_KEYWORDS }
    }

    fun invalidateStream(trackId: String) {
        val vKey = "${STREAM_CACHE_VERSION}_$trackId"
        streamUrlCache.remove(vKey)
        streamUrlCache.remove(trackId)
        audioStreamCache.remove(vKey)
        audioStreamCache.remove(trackId)
        trackCandidatesMap.remove(trackId)
        currentCandidateIndexMap.remove(trackId)
        trackVideoIdCache.remove(trackId)
        trackUserAgentMap.remove(trackId)
        trackClientNameMap.remove(trackId)
        trackSourceMap.remove(trackId)
    }

    fun getCachedStreamUrl(trackId: String): String? {
        val now = System.currentTimeMillis()
        val vKey = "${STREAM_CACHE_VERSION}_$trackId"
        val cached = streamUrlCache[vKey]
        if (cached != null) {
            if (now < cached.expiresAtMillis && !isGoogleVideoUrlExpired(cached.url)) {
                return cached.url
            } else {
                streamUrlCache.remove(vKey)
            }
        }
        val fallback = audioStreamCache[vKey]
        if (fallback != null && !isGoogleVideoUrlExpired(fallback)) {
            return fallback
        }
        return null
    }

    fun splitArtists(artist: String): List<String> {
        return artist.split(Regex("(?i)\\s+(?:&|feat\\.?|ft\\.?|x|,|and)\\s+|[,&/•;]"))
            .map { it.trim() }
            .filter { it.isNotBlank() }
    }

    private fun normalizeTokens(text: String): List<String> {
        val clean = text.lowercase()
            .replace(Regex("""\([^)]*\)"""), " ")
            .replace(Regex("""\[[^]]*]"""), " ")
            .replace("'", "")
            .replace("’", "")
            .replace("-", " ")
            .replace(Regex("""[^\p{L}\p{Nd}\s]"""), " ")
        val stopWords = setOf("the", "a", "an", "feat", "ft", "featuring", "official", "audio", "video", "music", "song", "lyrics", "full", "hd", "from", "and", "&")
        return clean.split(Regex("""\s+""")).filter { it.length > 1 && it !in stopWords }
    }

    private fun validateCandidate(
        candidateTitle: String,
        candidateChannel: String,
        requestedTitle: String,
        requestedArtist: String,
        isRelaxed: Boolean = false
    ): Boolean {
        if (!passesVariantKeywordGate(requestedTitle, candidateTitle, candidateChannel)) {
            Log.d(TAG, "Rejected YT candidate failing variant gate: '$candidateTitle' for requested '$requestedTitle'")
            return false
        }
        val titleTokens = normalizeTokens(requestedTitle)
        val artistsList = splitArtists(requestedArtist)
        val lowTitle = candidateTitle.lowercase()
        val lowChannel = candidateChannel.lowercase()

        // 1. Title verification
        if (titleTokens.isNotEmpty()) {
            val matchingTitleTokens = titleTokens.count { lowTitle.contains(it) }
            if (matchingTitleTokens == 0) {
                return false
            }
            if (!isRelaxed && titleTokens.size >= 2 && matchingTitleTokens < (titleTokens.size + 1) / 2) {
                return false
            }
        }

        if (isRelaxed) {
            return true
        }

        // 2. Artist verification: accept match if ANY split artist matches channel or title
        val allArtistTokens = artistsList.flatMap { normalizeTokens(it) }.distinct()
        if (allArtistTokens.isNotEmpty()) {
            val isTopicChannel = lowChannel.contains("topic")
            val isMajorLabel = VERIFIED_RECORD_LABELS.any { lowChannel.contains(it) }
            val matchingArtistTokens = allArtistTokens.count { lowChannel.contains(it) || lowTitle.contains(it) }

            if (isTopicChannel) {
                val isAnyArtistTopic = artistsList.any { artist ->
                    val aTokens = normalizeTokens(artist)
                    aTokens.isNotEmpty() && aTokens.all { lowChannel.contains(it) }
                }
                if (!isAnyArtistTopic && matchingArtistTokens == 0) {
                    Log.d(TAG, "Rejecting wrong topic channel: '$candidateChannel' for artists '$requestedArtist'")
                    return false
                }
            } else if (!isMajorLabel) {
                if (matchingArtistTokens == 0) {
                    Log.d(TAG, "Rejecting candidate lacking any requested artist '$requestedArtist': '$candidateTitle' by '$candidateChannel'")
                    return false
                }
            } else {
                val titleTokensMatch = titleTokens.count { lowTitle.contains(it) }
                if (matchingArtistTokens == 0 && titleTokensMatch < titleTokens.size) {
                    return false
                }
            }
        }

        return true
    }

    private fun computeCandidateScore(
        candidateTitle: String,
        candidateChannel: String,
        durationSeconds: Int,
        requestedTitle: String,
        requestedArtist: String,
        targetDurationSeconds: Int,
        isYtm: Boolean = false
    ): Int {
        var score = if (isYtm) 40 else 0
        val lowTitle = candidateTitle.lowercase()
        val lowChannel = candidateChannel.lowercase()
        val titleTokens = normalizeTokens(requestedTitle)
        val artistTokens = normalizeTokens(requestedArtist)

        val isTopicChannel = lowChannel.contains("topic")
        val isMajorLabel = VERIFIED_RECORD_LABELS.any { lowChannel.contains(it) }

        val channelMatchesArtist = artistTokens.any { lowChannel.contains(it) }
        val titleMatchesArtist = artistTokens.any { lowTitle.contains(it) }

        if (isTopicChannel && channelMatchesArtist) {
            score += 90
        } else if (isMajorLabel && (channelMatchesArtist || titleMatchesArtist)) {
            score += 75
        } else if (channelMatchesArtist) {
            score += 50
        } else if (titleMatchesArtist) {
            score += 35
        }

        if (lowChannel.contains("vevo")) score += 25

        val matchingTitleTokens = titleTokens.count { lowTitle.contains(it) }
        if (titleTokens.isNotEmpty() && matchingTitleTokens == titleTokens.size) {
            score += 50
        } else if (matchingTitleTokens > 0) {
            score += 25 * matchingTitleTokens / maxOf(1, titleTokens.size)
        }

        if (lowTitle.contains("official audio") || lowTitle.contains("original audio")) {
            score += 25
        } else if (lowTitle.contains("official video") || lowTitle.contains("music video")) {
            score += 15
        } else if (lowTitle.contains("audio")) {
            score += 10
        }

        if (targetDurationSeconds > 30 && durationSeconds > 0) {
            val diff = Math.abs(durationSeconds - targetDurationSeconds)
            if (diff <= 3) score += 50
            else if (diff <= 8) score += 35
            else if (diff <= 15) score += 20
            else if (diff > 45) score -= 40
        }

        return score
    }

    fun isGoogleVideoUrlExpired(url: String?): Boolean {
        if (url.isNullOrBlank() || !url.contains("googlevideo.com")) return false
        val match = Regex("[&?]expire=(\\d+)").find(url) ?: return false
        val expireSec = match.groupValues[1].toLongOrNull() ?: return false
        val nowSec = System.currentTimeMillis() / 1000L
        return expireSec <= nowSec + 60L
    }

    fun isPreviewUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val u = url.lowercase()
        return u.contains("audio-ssl.itunes.apple.com") ||
                u.contains("apple.com/itunes-assets") ||
                u.contains("preview") ||
                u.contains("cdns-preview") || // Deezer preview
                u.contains(".plus.aac.p.m4a") ||
                u.contains("/preview/") ||
                u.contains("_preview") ||
                u.startsWith("vybe://unresolved")
    }

    fun getCachedVideoId(trackId: String): String? = trackVideoIdCache[trackId]

    fun cacheTrackVideoId(trackId: String, videoId: String) {
        if (trackId.isNotBlank() && videoId.isNotBlank()) {
            trackVideoIdCache[trackId] = videoId
        }
    }

    fun getCachedAudioStream(trackId: String): String? {
        val entry = streamUrlCache[trackId]
        if (entry != null && System.currentTimeMillis() < entry.expiresAtMillis && !isGoogleVideoUrlExpired(entry.url)) {
            return entry.url
        }
        val fallback = audioStreamCache[trackId]
        if (fallback != null && !isGoogleVideoUrlExpired(fallback)) {
            return fallback
        }
        return null
    }

    fun clearCache() {
        streamUrlCache.clear()
        trackVideoIdCache.clear()
        audioStreamCache.clear()
        formatInfoCache.clear()
        trackCandidatesMap.clear()
        currentCandidateIndexMap.clear()
        trackSourceMap.clear()
        cacheKeyToTrackIdMap.clear()
        Log.i(TAG, "Cleared YouTubeAudioExtractor cache")
    }

    fun getCachedTrackFormat(trackId: String): AudioTrackFormatInfo? = formatInfoCache[trackId]

    fun getCachedTrackItag(trackId: String): Int {
        val candidates = trackCandidatesMap[trackId]
        val currentIdx = currentCandidateIndexMap[trackId] ?: 0
        return candidates?.getOrNull(currentIdx)?.itag ?: 140
    }

    fun getTrackIdForCacheKey(cacheKey: String?): String {
        if (cacheKey.isNullOrBlank()) return ""
        return cacheKeyToTrackIdMap[cacheKey].orEmpty()
    }

    fun getCacheKeyForTrack(
        trackId: String,
        itag: Int = -1,
        streamUrl: String? = null,
        sourceHint: String? = null
    ): String {
        val effItag = if (itag > 0) itag else getCachedTrackItag(trackId)
        val url = streamUrl?.takeIf { it.isNotBlank() && !it.startsWith("https://vybe.cached/") && !it.startsWith("vybe://") }
            ?: getCachedStreamUrl(trackId).orEmpty()
        val source = sourceHint?.takeIf { it.isNotBlank() }
            ?: trackSourceMap[trackId]
            ?: trackClientNameMap[trackId]
            ?: urlClientNameMap[url]
            ?: "net"
        val key = VybeMediaCache.buildStreamCacheKey(
            trackId = trackId,
            source = source,
            streamUrl = url.ifBlank { "id_$trackId" },
            itag = effItag
        )
        if (trackId.isNotBlank()) {
            cacheKeyToTrackIdMap[key] = trackId
        }
        return key
    }

    fun getNextFallbackStream(trackId: String, failedHttpCode: Int = -1): StreamCandidate? {
        val candidates = trackCandidatesMap[trackId] ?: return null
        val currentIdx = currentCandidateIndexMap[trackId] ?: 0
        val currentCandidate = candidates.getOrNull(currentIdx)

        if (failedHttpCode == 403 && currentCandidate != null) {
            blacklistClientForTrack(trackId, currentCandidate.clientName)
        }

        var nextIdx = currentIdx + 1
        if (failedHttpCode == 403 && currentCandidate?.source == "YOUTUBE") {
            // Skip candidates that use the blacklisted client
            while (nextIdx < candidates.size && (candidates[nextIdx].clientName == currentCandidate.clientName || isClientBlacklisted(trackId, candidates[nextIdx].clientName))) {
                nextIdx++
            }
        }

        // Never downgrade to low-bitrate streams (itag 139, 249, < 96 kbps)
        while (nextIdx < candidates.size && (candidates[nextIdx].itag == 139 || candidates[nextIdx].itag == 249 || candidates[nextIdx].bitrate < 96)) {
            nextIdx++
        }

        if (nextIdx < candidates.size) {
            currentCandidateIndexMap[trackId] = nextIdx
            val next = candidates[nextIdx]
            trackUserAgentMap[trackId] = next.userAgent
            trackClientNameMap[trackId] = next.clientName
            trackSourceMap[trackId] = next.source
            urlUserAgentMap[next.url] = next.userAgent
            urlClientNameMap[next.url] = next.clientName
            formatInfoCache[trackId] = AudioTrackFormatInfo(
                codec = next.label.substringBefore(" •"),
                bitrateKbps = next.bitrate,
                sampleRateHz = next.sampleRate,
                channelCount = 2,
                label = next.label
            )
            Log.i(TAG, "Selected fallback candidate #${nextIdx + 1}/${candidates.size} for track $trackId [client=${next.clientName}, source=${next.source}, itag=${next.itag}, mime=${next.mimeType}, bitrate=${next.bitrate}kbps]: ${next.url}")
            return next
        }
        return null
    }

    suspend fun preloadStream(track: Track, quality: AudioQuality = AudioQuality.MAX): String? = withContext(Dispatchers.IO) {
        extractAudioStream(track, quality)
    }

    suspend fun extractAudioStream(
        track: Track,
        quality: AudioQuality = AudioQuality.MAX,
        forceRefresh: Boolean = false,
        excludeClient: String? = null
    ): String? = withContext(Dispatchers.IO) {
        if (!excludeClient.isNullOrBlank()) {
            blacklistClientForTrack(track.id, excludeClient)
        }
        val versionedTrackKey = "${STREAM_CACHE_VERSION}_${track.id}"
        val cacheKey = "${STREAM_CACHE_VERSION}_${track.id}_${track.title.trim().lowercase()}_${track.artist.trim().lowercase()}_${track.durationMs / 1000L}_${quality.name}"
        val now = System.currentTimeMillis()
        if (forceRefresh) {
            streamUrlCache.remove(cacheKey)
            streamUrlCache.remove(versionedTrackKey)
            streamUrlCache.remove(track.id)
            audioStreamCache.remove(cacheKey)
            audioStreamCache.remove(versionedTrackKey)
            audioStreamCache.remove(track.id)
            trackCandidatesMap.remove(track.id)
            currentCandidateIndexMap.remove(track.id)
        } else {
            val cached = streamUrlCache[cacheKey] ?: streamUrlCache[versionedTrackKey]
            if (cached != null && now < cached.expiresAtMillis && !isGoogleVideoUrlExpired(cached.url)) {
                Log.d(TAG, "Returning cached 90-min TTL ($STREAM_CACHE_VERSION) audio stream for: ${track.title} [${quality.name}]")
                return@withContext cached.url
            }
        }

        val candidatesList = mutableListOf<StreamCandidate>()

        // 1. Direct official studio 320kbps audio extraction with DES stream decryption (High-Fi 320kbps Studio Master)
        // Strictly gated by variant-keyword check, strict title+artist check, and duration tolerance check so wrong songs NEVER match.
        val isUploadedVariantOnly = track.album.contains("Uploaded by", ignoreCase = true) ||
            extractVariantKeywords(track.title).isNotEmpty()
        if (!isUploadedVariantOnly && !isClientBlacklisted(track.id, "STUDIO_320")) {
            try {
                val directStream = resolveOfficialStudioStream(track.title, track.artist, track.durationMs)
                if (!directStream.isNullOrBlank()) {
                    candidatesList.add(
                        StreamCandidate(
                            url = directStream,
                            itag = 141,
                            mimeType = "audio/mp4",
                            bitrate = 320,
                            sampleRate = 44100,
                            source = "STUDIO_320",
                            label = "AAC • 320 kbps • 44.1 kHz",
                            clientName = "STUDIO_320",
                            userAgent = ""
                        )
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "Official studio stream extraction failed for '${track.title}': ${e.message}")
            }
        }

        // 2. YouTube Streams (for explicit YouTube videos or tracks not available in studio master)
        try {
            val ytStreams = extractAllYouTubeAdaptiveStreams(track, quality, excludeClient = excludeClient)
            for (yt in ytStreams) {
                // Strictly exclude low-bitrate streams (< 96 kbps) so we NEVER downgrade to 53kbps
                val eff = if (yt.averageBitrate > 0) yt.averageBitrate else yt.bitrate
                val kbps = (eff / 1000).coerceAtLeast(32)
                if (yt.itag == 139 || yt.itag == 249 || kbps < 96) continue

                val codec = if (yt.isOpus) "Opus" else "AAC"
                val rateStr = if (yt.sampleRate % 1000 == 0) "${yt.sampleRate / 1000} kHz" else "%.1f kHz".format(yt.sampleRate / 1000.0)
                candidatesList.add(
                    StreamCandidate(
                        url = yt.url,
                        itag = yt.itag,
                        mimeType = yt.mimeType,
                        bitrate = kbps,
                        sampleRate = yt.sampleRate,
                        source = "YOUTUBE",
                        label = "$codec • $kbps kbps • $rateStr",
                        clientName = yt.clientName,
                        userAgent = yt.userAgent
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "YouTube adaptive audio extraction error for '${track.title}': ${e.message}")
        }

        // 2b. Fallback: If an explicit YouTube track (e.g. from a user playlist whose specific videoId
        // hit LOGIN_REQUIRED + HTTP 403) produced zero YouTube streams, try official studio 320kbps extraction
        // using both raw metadata and split "Artist - Title" parsing before giving up.
        if (candidatesList.isEmpty() && !isClientBlacklisted(track.id, "STUDIO_320")) {
            val (parsedTitle, parsedArtist) = parseSearchTitleAndArtist(track.title, track.artist)
            val studioFallbackUrl = try {
                resolveOfficialStudioStream(track.title, track.artist, track.durationMs)
                    ?: if (parsedTitle != track.title || parsedArtist != track.artist) {
                        resolveOfficialStudioStream(parsedTitle, parsedArtist, track.durationMs)
                    } else null
            } catch (e: Exception) {
                Log.w(TAG, "Last-resort studio stream fallback failed for '${track.title}': ${e.message}")
                null
            }
            if (!studioFallbackUrl.isNullOrBlank()) {
                candidatesList.add(
                    StreamCandidate(
                        url = studioFallbackUrl,
                        itag = 141,
                        mimeType = "audio/mp4",
                        bitrate = 320,
                        sampleRate = 44100,
                        source = "STUDIO_320",
                        label = "AAC • 320 kbps • 44.1 kHz",
                        clientName = "STUDIO_320",
                        userAgent = ""
                    )
                )
            }
        }

        // 3. Fall back to existing track mediaUri ONLY if it is a genuine full-length stream, NEVER a 30s preview and NEVER an expired googlevideo URL
        if (track.mediaUri.isNotBlank() && !isPreviewUrl(track.mediaUri) && !isGoogleVideoUrlExpired(track.mediaUri)) {
            val is320 = track.mediaUri.contains("_320")
            candidatesList.add(
                StreamCandidate(
                    url = track.mediaUri,
                    itag = 140,
                    mimeType = "audio/mp4",
                    bitrate = if (is320) 320 else 256,
                    sampleRate = 44100,
                    source = "ORIGINAL",
                    label = if (is320) "AAC • 320 kbps • 44.1 kHz" else "AAC • 256 kbps • 44.1 kHz",
                    clientName = "ORIGINAL",
                    userAgent = ANDROID_VR_USER_AGENT
                )
            )
        }

        if (candidatesList.isEmpty()) {
            Log.e(TAG, "No audio stream candidates found for '${track.title}'")
            return@withContext null
        }

        // Strictly filter candidates so the main audio player ONLY loads valid audio streams:
        // mimeType.startsWith("audio/") or muxed progressive streams with audio — NEVER a video-only adaptive stream
        val validAudioCandidates = candidatesList.filter { candidate ->
            val mime = candidate.mimeType.lowercase()
            mime.startsWith("audio/") || (mime.startsWith("video/") && (mime.contains("mp4a") || mime.contains("opus")))
        }

        if (validAudioCandidates.isEmpty()) {
            Log.e(TAG, "No valid audio-bearing stream candidates found for '${track.title}'")
            return@withContext null
        }

        trackCandidatesMap[track.id] = validAudioCandidates
        currentCandidateIndexMap[track.id] = 0

        val chosen = validAudioCandidates.first()
        val ttl = System.currentTimeMillis() + STREAM_CACHE_TTL_MS
        streamUrlCache[cacheKey] = CachedStream(chosen.url, ttl)
        streamUrlCache[versionedTrackKey] = CachedStream(chosen.url, ttl)
        audioStreamCache[cacheKey] = chosen.url
        audioStreamCache[versionedTrackKey] = chosen.url
        trackUserAgentMap[track.id] = chosen.userAgent
        trackClientNameMap[track.id] = chosen.clientName
        trackSourceMap[track.id] = chosen.source
        urlUserAgentMap[chosen.url] = chosen.userAgent
        urlClientNameMap[chosen.url] = chosen.clientName
        formatInfoCache[track.id] = AudioTrackFormatInfo(
            codec = chosen.label.substringBefore(" •"),
            bitrateKbps = chosen.bitrate,
            sampleRateHz = chosen.sampleRate,
            channelCount = 2,
            label = chosen.label
        )

        Log.i(TAG, "Resolved stream for '${track.title}' [client=${chosen.clientName}, source=${chosen.source}, itag=${chosen.itag}, mime=${chosen.mimeType}, bitrate=${chosen.bitrate}kbps]: ${chosen.url}")
        return@withContext chosen.url
    }

    suspend fun extractAudioStreamCandidates(
        track: Track,
        quality: AudioQuality = AudioQuality.MAX,
        forceRefresh: Boolean = false
    ): List<StreamCandidate> = withContext(Dispatchers.IO) {
        val versionedTrackKey = "${STREAM_CACHE_VERSION}_${track.id}"
        val cacheKey = "${STREAM_CACHE_VERSION}_${track.id}_${track.title.trim().lowercase()}_${track.artist.trim().lowercase()}_${track.durationMs / 1000L}_${quality.name}"
        if (forceRefresh) {
            streamUrlCache.remove(cacheKey)
            streamUrlCache.remove(versionedTrackKey)
            streamUrlCache.remove(track.id)
            audioStreamCache.remove(cacheKey)
            audioStreamCache.remove(versionedTrackKey)
            audioStreamCache.remove(track.id)
            trackCandidatesMap.remove(track.id)
            currentCandidateIndexMap.remove(track.id)
        }

        extractAudioStream(track, quality, forceRefresh = forceRefresh)

        val rawCandidates = trackCandidatesMap[track.id].orEmpty()
        // Priority order:
        // 1. audio/mp4 (.m4a) highest bitrate first
        // 2. remaining audio/mp4
        // 3. audio/webm Opus highest bitrate first
        // 4. all other streams
        rawCandidates.sortedWith(
            compareByDescending<StreamCandidate> { it.mimeType.contains("mp4", ignoreCase = true) || it.mimeType.contains("m4a", ignoreCase = true) }
                .thenByDescending { it.bitrate }
        )
    }

    private data class Candidate(val videoId: String, val title: String, val channel: String, val durationSeconds: Int, val score: Int)

    private data class AdaptiveAudioStream(
        val itag: Int,
        val mimeType: String,
        val bitrate: Int,
        val averageBitrate: Int,
        val sampleRate: Int,
        val url: String,
        val isOpus: Boolean,
        val isAac: Boolean,
        val clientName: String = "ANDROID_VR",
        val userAgent: String = ANDROID_VR_USER_AGENT
    )

    private fun extractAllYouTubeAdaptiveStreams(
        track: Track,
        quality: AudioQuality,
        excludeClient: String? = null
    ): List<AdaptiveAudioStream> {
        val directId = if (track.id.length == 11 && track.id.matches(Regex("^[a-zA-Z0-9_-]{11}$"))) track.id else null
        val cachedVid = trackVideoIdCache[track.id]
            ?: directId
            ?: trackVideoIdCache["${track.title.trim().lowercase()}|${track.artist.trim().lowercase()}"]

        val videoId = if (directId != null) {
            trackVideoIdCache[track.id] = directId
            directId
        } else if (!cachedVid.isNullOrBlank()) {
            val cachedCandidate = candidateDetailsCache[cachedVid]
            val isCacheValid = if (cachedCandidate != null) {
                validateCandidate(cachedCandidate.title, cachedCandidate.channel, track.title, track.artist)
            } else {
                true
            }
            if (isCacheValid) cachedVid else null
        } else {
            null
        } ?: run {
            val targetDurationSeconds = (track.durationMs / 1000).toInt()
            trackVideoIdCache.remove(track.id)
            trackVideoIdCache.remove("${track.title.trim().lowercase()}|${track.artist.trim().lowercase()}")

            // Pass 1: Strict search
            val ytmCandidate = searchInnerTubeSongs(track.title, track.artist, targetDurationSeconds)
            var candidate = ytmCandidate ?: (
                searchCandidates("${track.title} ${track.artist} audio", track.title, track.artist, targetDurationSeconds, isRelaxed = false)
                    ?: searchCandidates("${track.title} ${track.artist} official audio", track.title, track.artist, targetDurationSeconds, isRelaxed = false)
                    ?: searchCandidates("${track.title} ${track.artist}", track.title, track.artist, targetDurationSeconds, isRelaxed = false)
            )

            // Pass 2: Relaxed fallback (never return null if real candidate exists)
            if (candidate == null) {
                Log.d(TAG, "Pass 1 strict search yielded no candidate for '${track.title}'. Trying Pass 2 relaxed search...")
                candidate = searchCandidates("${track.title} ${track.artist}", track.title, track.artist, targetDurationSeconds, isRelaxed = true)
                    ?: searchCandidates(track.title, track.title, track.artist, targetDurationSeconds, isRelaxed = true)
            }

            if (candidate == null) {
                Log.w(TAG, "No YouTube candidate found for: ${track.title} ${track.artist}")
                return emptyList()
            } else {
                trackVideoIdCache[track.id] = candidate.videoId
                trackVideoIdCache["${track.title.trim().lowercase()}|${track.artist.trim().lowercase()}"] = candidate.videoId
                candidateDetailsCache[candidate.videoId] = candidate
                candidate.videoId
            }
        }

        // Step 1: GET watch page for visitorData
        val watchUrl = "https://www.youtube.com/watch?v=$videoId"
        val watchRequest = Request.Builder()
            .url(watchUrl)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()

        val watchHtml = try {
            httpClient.newCall(watchRequest).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        } catch (_: Exception) { null } ?: ""

        val visitorPattern = Pattern.compile("\"(?:VISITOR_DATA|visitorData)\":\"([^\"]+)\"")
        val vMatcher = visitorPattern.matcher(watchHtml)
        val visitorData = if (vMatcher.find()) vMatcher.group(1) else null

        // Step 2: Try InnerTube clients in priority order: ANDROID_VR -> IOS -> ANDROID -> TVHTML5 -> WEB_REMIX
        for (client in INNER_TUBE_CLIENTS) {
            if (client.name == excludeClient || isClientBlacklisted(track.id, client.name)) {
                Log.d(TAG, "Skipping excluded/blacklisted client '${client.name}' for track '${track.id}'")
                continue
            }

            val streams = fetchStreamsWithClient(videoId, visitorData, client, quality)
            if (streams.isNotEmpty()) {
                Log.i(TAG, "Successfully extracted ${streams.size} streams using client '${client.name}' for '${track.title}'")
                return streams
            }
        }

        // Step 3: If an explicit videoId failed all available InnerTube clients (e.g. LOGIN_REQUIRED / HTTP 403
        // on a fan-uploaded video), search InnerTube by clean title + artist for an unblocked official candidate.
        if (directId != null) {
            val (cleanTitle, cleanArtist) = parseSearchTitleAndArtist(track.title, track.artist)
            val targetDurSec = (track.durationMs / 1000).toInt()
            val altCandidate = searchInnerTubeSongs(cleanTitle, cleanArtist, targetDurSec)
                ?.takeIf { it.videoId != directId }
                ?: searchCandidates("$cleanTitle $cleanArtist official audio", cleanTitle, cleanArtist, targetDurSec, isRelaxed = true)
                    ?.takeIf { it.videoId != directId }
                ?: searchCandidates("$cleanTitle $cleanArtist", cleanTitle, cleanArtist, targetDurSec, isRelaxed = true)
                    ?.takeIf { it.videoId != directId }

            if (altCandidate != null) {
                Log.i(TAG, "Trying alternate unblocked InnerTube videoId '${altCandidate.videoId}' for failed directId '$directId' ('${track.title}')")
                for (client in INNER_TUBE_CLIENTS) {
                    if (client.name == excludeClient || isClientBlacklisted(track.id, client.name)) continue
                    val altStreams = fetchStreamsWithClient(altCandidate.videoId, visitorData, client, quality)
                    if (altStreams.isNotEmpty()) {
                        trackVideoIdCache[track.id] = altCandidate.videoId
                        candidateDetailsCache[altCandidate.videoId] = altCandidate
                        Log.i(TAG, "Recovered alternate stream (${altStreams.size} streams) using '${client.name}' on '${altCandidate.videoId}'")
                        return altStreams
                    }
                }
            }
        }

        return emptyList()
    }

    /**
     * Splits YouTube-style "Artist - Song Title" headlines and ignores channel uploader names
     * so fallback searches hit official studio / InnerTube Music tracks cleanly.
     */
    private fun parseSearchTitleAndArtist(rawTitle: String, rawArtist: String): Pair<String, String> {
        val stripped = rawTitle
            .replace(Regex("""\[[^\]]*\]|\([^)]*(lyrics|audio|video|hd|4k|official)[^)]*\)""", RegexOption.IGNORE_CASE), "")
            .trim()
        val parts = stripped.split(Regex("""\s+[-–—]\s+"""), limit = 2)
        return if (parts.size == 2 && parts[0].trim().isNotBlank() && parts[1].trim().isNotBlank()) {
            parts[1].trim() to parts[0].trim()
        } else {
            val cleanArtist = if (rawArtist.contains("views", ignoreCase = true) || rawArtist.equals("YouTube", ignoreCase = true)) {
                ""
            } else {
                rawArtist.trim()
            }
            (stripped.ifBlank { rawTitle }) to cleanArtist
        }
    }

    private fun fetchStreamsWithClient(
        videoId: String,
        visitorData: String?,
        client: InnerTubeClient,
        quality: AudioQuality
    ): List<AdaptiveAudioStream> {
        val playerUrl = "https://www.youtube.com/youtubei/v1/player"
        val payload = JsonObject().apply {
            val contextObj = JsonObject().apply {
                val clientObj = JsonObject().apply {
                    addProperty("clientName", client.name)
                    addProperty("clientVersion", client.version)
                    if (client.deviceMake != null) addProperty("deviceMake", client.deviceMake)
                    if (client.deviceModel != null) addProperty("deviceModel", client.deviceModel)
                    if (client.osName != null) addProperty("osName", client.osName)
                    if (client.osVersion != null) addProperty("osVersion", client.osVersion)
                    if (client.androidSdkVersion != null) addProperty("androidSdkVersion", client.androidSdkVersion)
                    addProperty("hl", "en")
                    addProperty("gl", "US")
                }
                add("client", clientObj)
                if (client.name == "TVHTML5_SIMPLY_EMBEDDED_PLAYER") {
                    add("thirdParty", JsonObject().apply {
                        addProperty("embedUrl", "https://www.youtube.com/")
                    })
                }
            }
            add("context", contextObj)
            addProperty("videoId", videoId)
        }

        val requestBuilder = Request.Builder()
            .url(playerUrl)
            .header("Content-Type", "application/json")
            .header("User-Agent", client.userAgent)
            .header("X-Youtube-Client-Name", client.clientNumber)
            .header("X-Youtube-Client-Version", client.version)

        if (!client.origin.isNullOrBlank()) {
            requestBuilder.header("Origin", client.origin)
        }

        if (!visitorData.isNullOrBlank()) {
            requestBuilder.header("X-Goog-Visitor-Id", visitorData)
        }

        val reqBody = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        requestBuilder.post(reqBody)

        val playerResponse = try {
            httpClient.newCall(requestBuilder.build()).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Player API call failed for client '${client.name}': ${e.message}")
            null
        } ?: return emptyList()

        val pRoot = try {
            gson.fromJson(playerResponse, JsonObject::class.java)
        } catch (e: Exception) {
            return emptyList()
        }

        val streamingData = pRoot.getAsJsonObject("streamingData") ?: run {
            val playability = pRoot.getAsJsonObject("playabilityStatus")
            val status = playability?.get("status")?.asString ?: "UNKNOWN"
            val reason = playability?.get("reason")?.asString ?: ""
            Log.w(TAG, "InnerTube client '${client.name}' returned no streamingData for $videoId: status=$status reason=$reason")
            return emptyList()
        }
        val adaptiveFormats = streamingData.getAsJsonArray("adaptiveFormats") ?: return emptyList()

        val audioCandidates = mutableListOf<AdaptiveAudioStream>()

        for (elem in adaptiveFormats) {
            if (!elem.isJsonObject) continue
            val f = elem.asJsonObject
            val mimeType = f.get("mimeType")?.asString ?: ""
            // Filter strictly for audio-only adaptive streams (never muxed video+audio)
            if (!mimeType.startsWith("audio/")) continue

            val itag = f.get("itag")?.asInt ?: -1
            val bitrate = f.get("bitrate")?.asInt ?: 0
            val averageBitrate = f.get("averageBitrate")?.asInt ?: bitrate
            val sampleRate = f.get("audioSampleRate")?.asString?.toIntOrNull() ?: 44100
            val url = f.get("url")?.asString ?: continue
            if (url.isBlank()) continue

            val isOpus = mimeType.contains("opus", ignoreCase = true) || itag == 251 || itag == 774 || itag == 249 || itag == 250
            val isAac = mimeType.contains("mp4a", ignoreCase = true) || itag == 140 || itag == 141 || itag == 139

            audioCandidates.add(
                AdaptiveAudioStream(
                    itag = itag,
                    mimeType = mimeType,
                    bitrate = bitrate,
                    averageBitrate = averageBitrate,
                    sampleRate = sampleRate,
                    url = url,
                    isOpus = isOpus,
                    isAac = isAac,
                    clientName = client.name,
                    userAgent = client.userAgent
                )
            )
        }

        // If no audio-only adaptive stream found, fall back to progressive formats that contain audio tracks
        if (audioCandidates.isEmpty()) {
            val formats = streamingData.getAsJsonArray("formats")
            if (formats != null) {
                for (elem in formats) {
                    if (!elem.isJsonObject) continue
                    val f = elem.asJsonObject
                    val mimeType = f.get("mimeType")?.asString ?: ""
                    val url = f.get("url")?.asString ?: continue
                    if (url.isBlank()) continue

                    val hasAudio = f.has("audioSampleRate") || f.has("audioQuality") || mimeType.contains("mp4a", ignoreCase = true)
                    if (hasAudio) {
                        val itag = f.get("itag")?.asInt ?: -1
                        val bitrate = f.get("bitrate")?.asInt ?: 128000
                        val sampleRate = f.get("audioSampleRate")?.asString?.toIntOrNull() ?: 44100
                        audioCandidates.add(
                            AdaptiveAudioStream(
                                itag = itag,
                                mimeType = mimeType,
                                bitrate = bitrate,
                                averageBitrate = bitrate,
                                sampleRate = sampleRate,
                                url = url,
                                isOpus = false,
                                isAac = true,
                                clientName = client.name,
                                userAgent = client.userAgent
                            )
                        )
                    }
                }
            }
        }

        if (audioCandidates.isEmpty()) return emptyList()

        // Sort audio streams prioritizing high-bitrate studio clarity (141 / 774 >=220kbps -> 251 Opus 48kHz -> 140 AAC -> 250 -> 18 fallback)
        return when (quality) {
            AudioQuality.MAX, AudioQuality.HIGH -> {
                audioCandidates.sortedWith(
                    compareByDescending<AdaptiveAudioStream> { stream ->
                        val effBitrate = if (stream.averageBitrate > 0) stream.averageBitrate else stream.bitrate
                        when {
                            stream.itag == 141 || stream.itag == 774 || effBitrate >= 220_000 -> 140_000_000 + effBitrate
                            stream.itag == 251 || (stream.isOpus && effBitrate >= 115_000) -> 125_000_000 + effBitrate
                            stream.itag == 140 -> 110_000_000 + effBitrate
                            stream.itag == 250 -> 40_000_000 + effBitrate
                            stream.itag == 18 -> 10_000_000 + effBitrate // Progressive 360p fallback only when audio-only absent
                            else -> 50_000_000 + effBitrate
                        }
                    }
                )
            }
            AudioQuality.DATA_SAVER -> {
                audioCandidates.sortedWith(
                    compareBy<AdaptiveAudioStream> { stream ->
                        if (stream.averageBitrate > 0) stream.averageBitrate else stream.bitrate
                    }
                )
            }
        }
    }

    private fun searchInnerTubeSongs(trackTitle: String, trackArtist: String, targetDurationSeconds: Int = 0): Candidate? {
        val query = "$trackTitle $trackArtist".trim()
        val searchApiUrl = "https://music.youtube.com/youtubei/v1/search"
        val payload = JsonObject().apply {
            val contextObj = JsonObject().apply {
                val clientObj = JsonObject().apply {
                    addProperty("clientName", "WEB_REMIX")
                    addProperty("clientVersion", "1.20231201.01.00")
                    addProperty("hl", "en")
                    addProperty("gl", "US")
                }
                add("client", clientObj)
            }
            add("context", contextObj)
            addProperty("query", query)
            addProperty("params", "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D")
        }

        val reqBody = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url(searchApiUrl)
            .header("Content-Type", "application/json")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
            .header("Origin", "https://music.youtube.com")
            .post(reqBody)
            .build()

        val responseBody = try {
            httpClient.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        } catch (e: Exception) {
            Log.w(TAG, "InnerTube songs search failed: ${e.message}")
            null
        } ?: return null

        val root = try {
            gson.fromJson(responseBody, JsonObject::class.java)
        } catch (e: Exception) { null } ?: return null

        val items = mutableListOf<JsonObject>()
        findMusicResponsiveListItemRenderers(root, items)

        val candidates = mutableListOf<Candidate>()
        val lowReqTitle = trackTitle.lowercase().trim()
        val lowReqArtist = trackArtist.lowercase().trim()

        for (r in items) {
            var vid = try {
                r.getAsJsonObject("playlistItemData")?.get("videoId")?.asString ?: ""
            } catch (e: Exception) { "" }
            if (vid.isBlank()) {
                vid = try {
                    r.getAsJsonObject("overlay")
                        ?.getAsJsonObject("musicItemThumbnailOverlayRenderer")
                        ?.getAsJsonObject("content")
                        ?.getAsJsonObject("musicPlayButtonRenderer")
                        ?.getAsJsonObject("playNavigationEndpoint")
                        ?.getAsJsonObject("watchEndpoint")
                        ?.get("videoId")?.asString ?: ""
                } catch (e: Exception) { "" }
            }
            if (vid.isBlank() || vid.length != 11) continue

            val cols = r.getAsJsonArray("flexColumns") ?: continue
            val title = try {
                cols.get(0).asJsonObject
                    .getAsJsonObject("musicResponsiveListItemFlexColumnRenderer")
                    ?.getAsJsonObject("text")
                    ?.getAsJsonArray("runs")?.get(0)?.asJsonObject?.get("text")?.asString ?: ""
            } catch (e: Exception) { "" }

            val channel = try {
                val runs = cols.get(1).asJsonObject
                    .getAsJsonObject("musicResponsiveListItemFlexColumnRenderer")
                    ?.getAsJsonObject("text")
                    ?.getAsJsonArray("runs")
                val sb = StringBuilder()
                if (runs != null) {
                    for (i in 0 until runs.size()) {
                        sb.append(runs.get(i).asJsonObject.get("text")?.asString ?: "")
                    }
                }
                sb.toString()
            } catch (e: Exception) { "" }

            if (!validateCandidate(title, channel, trackTitle, trackArtist)) {
                Log.d(TAG, "Rejected YTM candidate failing title/artist validation: '$title' by '$channel'")
                continue
            }

            var durationText = ""
            val fixedCols = r.getAsJsonArray("fixedColumns")
            if (fixedCols != null && fixedCols.size() > 0) {
                durationText = try {
                    fixedCols.get(0).asJsonObject
                        .getAsJsonObject("musicResponsiveListItemFixedColumnRenderer")
                        ?.getAsJsonObject("text")
                        ?.getAsJsonArray("runs")?.get(0)?.asJsonObject?.get("text")?.asString ?: ""
                } catch (e: Exception) { "" }
            }
            val durationSeconds = parseDurationSeconds(durationText)

            val score = computeCandidateScore(title, channel, durationSeconds, trackTitle, trackArtist, targetDurationSeconds, isYtm = true)
            candidates.add(Candidate(vid, title, channel, durationSeconds, score))
        }

        if (targetDurationSeconds > 30) {
            val targetMs = targetDurationSeconds * 1000L
            val closeMatch = candidates.filter {
                it.durationSeconds > 0 && isDurationWithinTolerance(targetMs, it.durationSeconds * 1000L)
            }
            if (closeMatch.isNotEmpty()) {
                val best = closeMatch.maxByOrNull { it.score }
                if (best != null) {
                    Log.i(TAG, "YTM duration-matched candidate: ${best.videoId} '${best.title}' (${best.durationSeconds}s vs target ${targetDurationSeconds}s)")
                    return best
                }
            }
            // Reject wrong-version duration mismatches; only keep unknown-duration items if any exist
            val unknownDurOnly = candidates.filter { it.durationSeconds <= 0 }
            if (unknownDurOnly.isEmpty()) {
                Log.w(TAG, "Rejected all YTM candidates failing duration gate (target=${targetDurationSeconds}s)")
                return null
            }
            return unknownDurOnly.maxByOrNull { it.score }
        }

        val best = candidates.maxByOrNull { it.score }
        if (best != null) {
            Log.i(TAG, "YTM best scored candidate: ${best.videoId} '${best.title}' [score=${best.score}]")
        }
        return best
    }

    private fun searchCandidates(
        query: String,
        requestedTitle: String = "",
        requestedArtist: String = "",
        targetDurationSeconds: Int = 0,
        isRelaxed: Boolean = false
    ): Candidate? {
        val encodedQuery = URLEncoder.encode(query, "UTF-8")
        val searchUrl = "https://www.youtube.com/results?search_query=$encodedQuery"

        val request = Request.Builder()
            .url(searchUrl)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()

        val html = try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                response.body?.string()
            }
        } catch (e: Exception) {
            return null
        } ?: return null

        val jsonPattern = Pattern.compile("ytInitialData\\s*=\\s*(\\{.+?\\});")
        val matcher = jsonPattern.matcher(html)
        val jsonString = if (matcher.find()) {
            matcher.group(1)
        } else {
            val altPattern = Pattern.compile("var ytInitialData = (\\{.*?\\});</script>")
            val altMatcher = altPattern.matcher(html)
            if (altMatcher.find()) altMatcher.group(1) else null
        } ?: return null

        val root = try {
            gson.fromJson(jsonString, JsonObject::class.java)
        } catch (e: Exception) {
            return null
        }

        val renderers = mutableListOf<JsonObject>()
        findVideoRenderers(root, renderers)

        val candidates = mutableListOf<Candidate>()

        for (r in renderers) {
            val vid = r.get("videoId")?.asString ?: continue
            val title = try {
                r.getAsJsonObject("title")?.getAsJsonArray("runs")?.get(0)?.asJsonObject?.get("text")?.asString ?: ""
            } catch (e: Exception) { "" }

            val channel = try {
                r.getAsJsonObject("ownerText")?.getAsJsonArray("runs")?.get(0)?.asJsonObject?.get("text")?.asString ?: ""
            } catch (e: Exception) { "" }

            if (!validateCandidate(title, channel, requestedTitle, requestedArtist, isRelaxed)) {
                Log.d(TAG, "Rejected web candidate failing title/artist validation: '$title' by '$channel'")
                continue
            }

            // Parse video duration from lengthText (e.g. "3:45", "0:29", "12:30")
            val durationText = try {
                r.getAsJsonObject("lengthText")?.get("simpleText")?.asString
                    ?: r.getAsJsonObject("lengthText")?.getAsJsonArray("runs")?.get(0)?.asJsonObject?.get("text")?.asString
                    ?: ""
            } catch (e: Exception) { "" }

            val durationSeconds = parseDurationSeconds(durationText)

            // Strictly filter out YouTube Shorts / teasers / preview clips under 60 seconds
            if (durationSeconds in 1..60) {
                Log.d(TAG, "Filtering out short/preview candidate (${durationText}): '$title'")
                continue
            }

            // Check if navigationEndpoint points to a Short
            val navUrl = try {
                r.getAsJsonObject("navigationEndpoint")?.getAsJsonObject("commandMetadata")?.getAsJsonObject("webCommandMetadata")?.get("url")?.asString ?: ""
            } catch (e: Exception) { "" }
            if (navUrl.contains("/shorts/")) continue

            val score = computeCandidateScore(title, channel, durationSeconds, requestedTitle, requestedArtist, targetDurationSeconds, isYtm = false)
            candidates.add(Candidate(vid, title, channel, durationSeconds, score))
        }

        if (targetDurationSeconds > 30) {
            val targetMs = targetDurationSeconds * 1000L
            val closeMatch = candidates.filter {
                it.durationSeconds > 0 && isDurationWithinTolerance(targetMs, it.durationSeconds * 1000L)
            }
            if (closeMatch.isNotEmpty()) {
                return closeMatch.maxByOrNull { it.score }
            }
            val unknownDurOnly = candidates.filter { it.durationSeconds <= 0 }
            return unknownDurOnly.maxByOrNull { it.score }
        }

        return candidates.maxByOrNull { it.score }
    }

    private fun parseDurationSeconds(text: String): Int {
        if (text.isBlank()) return 0
        val parts = text.trim().split(":")
        return try {
            when (parts.size) {
                3 -> parts[0].toInt() * 3600 + parts[1].toInt() * 60 + parts[2].toInt()
                2 -> parts[0].toInt() * 60 + parts[1].toInt()
                1 -> parts[0].toInt()
                else -> 0
            }
        } catch (e: Exception) { 0 }
    }

    private fun findVideoRenderers(obj: com.google.gson.JsonElement, out: MutableList<JsonObject>) {
        when {
            obj.isJsonObject -> {
                val jObj = obj.asJsonObject
                if (jObj.has("videoRenderer") && jObj.get("videoRenderer").isJsonObject) {
                    out.add(jObj.getAsJsonObject("videoRenderer"))
                }
                for (entry in jObj.entrySet()) {
                    findVideoRenderers(entry.value, out)
                }
            }
            obj.isJsonArray -> {
                for (item in obj.asJsonArray) {
                    findVideoRenderers(item, out)
                }
            }
        }
    }

    private fun findMusicResponsiveListItemRenderers(obj: com.google.gson.JsonElement, out: MutableList<JsonObject>) {
        when {
            obj.isJsonObject -> {
                val jObj = obj.asJsonObject
                if (jObj.has("musicResponsiveListItemRenderer") && jObj.get("musicResponsiveListItemRenderer").isJsonObject) {
                    out.add(jObj.getAsJsonObject("musicResponsiveListItemRenderer"))
                }
                for (entry in jObj.entrySet()) {
                    findMusicResponsiveListItemRenderers(entry.value, out)
                }
            }
            obj.isJsonArray -> {
                for (item in obj.asJsonArray) {
                    findMusicResponsiveListItemRenderers(item, out)
                }
            }
        }
    }

    private fun unescapeHtmlEntities(text: String): String {
        return text
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .trim()
    }

    private suspend fun resolveOfficialStudioStream(
        title: String,
        artist: String,
        expectedDurationMs: Long = 0L
    ): String? {
        val cleanTitle = unescapeHtmlEntities(title).lowercase().trim()
        val reqTitleTokens = normalizeTokens(cleanTitle)
        val requestedArtists = splitArtists(unescapeHtmlEntities(artist))
            .filter { a ->
                val low = a.lowercase().trim()
                low.isNotBlank() && low != "unknown" && low != "unknown artist" && low != "youtube" && low != "various artists"
            }
        val cleanArtist = requestedArtists.firstOrNull()?.lowercase()?.trim().orEmpty()

        fun artistMatchesStrict(itemArtistRaw: String, itemAlbumRaw: String): Boolean {
            if (requestedArtists.isEmpty()) return true
            val candArtistNorm = unescapeHtmlEntities(itemArtistRaw).lowercase()
            val candAlbumNorm = unescapeHtmlEntities(itemAlbumRaw).lowercase()
            val haystack = "$candArtistNorm $candAlbumNorm"
            return requestedArtists.any { reqA ->
                val aTokens = normalizeTokens(reqA)
                val lowReq = reqA.lowercase().trim()
                (lowReq.length >= 3 && candArtistNorm.contains(lowReq)) ||
                    (aTokens.isNotEmpty() && aTokens.all { tok -> haystack.contains(tok) })
            }
        }

        fun pickVerifiedMatch(results: List<com.vybe.music.data.api.JioSaavnDirectSongDto>): com.vybe.music.data.api.JioSaavnDirectSongDto? {
            val validCandidates = results.filter { item ->
                val itemTitle = unescapeHtmlEntities(item.song ?: "")
                val itemArtist = unescapeHtmlEntities(item.primaryArtists ?: item.singers ?: "")
                val itemAlbum = unescapeHtmlEntities(item.album ?: "")
                val itemDurMs = (item.duration?.toLongOrNull() ?: 0L) * 1000L

                if (itemTitle.isBlank()) return@filter false

                if (!passesVariantKeywordGate(title, itemTitle, "$itemArtist $itemAlbum")) {
                    Log.d(TAG, "STUDIO_320 rejected variant mismatch: '$itemTitle' for requested '$title'")
                    return@filter false
                }

                if (expectedDurationMs > 30_000L && itemDurMs > 0L && !isDurationWithinTolerance(expectedDurationMs, itemDurMs)) {
                    Log.d(TAG, "STUDIO_320 rejected duration mismatch: '$itemTitle' (${itemDurMs / 1000}s vs ${expectedDurationMs / 1000}s)")
                    return@filter false
                }

                val lowItemArtist = itemArtist.lowercase()
                val lowItemTitle = itemTitle.lowercase()
                val isNotTribute = !lowItemArtist.contains("tribute") && !itemAlbum.lowercase().contains("tribute")
                if (!isNotTribute) return@filter false

                // Strict title match: all normalized tokens must match (no accidental 1-word substring hits)
                val candTitleTokens = normalizeTokens(itemTitle)
                val titleMatches = if (reqTitleTokens.isNotEmpty() && candTitleTokens.isNotEmpty()) {
                    reqTitleTokens.all { tok -> candTitleTokens.contains(tok) } &&
                        (candTitleTokens.size <= reqTitleTokens.size + 3 || lowItemTitle.startsWith(cleanTitle))
                } else {
                    lowItemTitle == cleanTitle
                }
                if (!titleMatches) return@filter false

                // Strict artist match: NEVER accept a cover/unrelated artist based purely on duration similarity
                if (!artistMatchesStrict(itemArtist, itemAlbum)) {
                    Log.d(TAG, "STUDIO_320 rejected artist mismatch: '$itemTitle' by '$itemArtist' (expected '$artist')")
                    return@filter false
                }
                true
            }

            return validCandidates.maxByOrNull { item ->
                val lowTitle = unescapeHtmlEntities(item.song ?: "").lowercase()
                val durDiffSec = if (expectedDurationMs > 30_000L) {
                    val d = (item.duration?.toLongOrNull() ?: 0L) * 1000L
                    if (d > 0L) (kotlin.math.abs(d - expectedDurationMs) / 1000L).toInt() else 10
                } else 0
                var s = 100 - durDiffSec
                if (lowTitle == cleanTitle) s += 50
                if (cleanArtist.isNotBlank() && unescapeHtmlEntities(item.primaryArtists ?: "").lowercase().contains(cleanArtist)) s += 40
                s
            }
        }

        val combinedQuery = "$title $artist".trim()
        val combinedResults = withTimeoutOrNull(5000L) {
            MusicApiService.instance.searchDirectSaavn(query = combinedQuery, limit = 10)
        }?.results.orEmpty()

        var bestMatch = if (combinedResults.isNotEmpty()) pickVerifiedMatch(combinedResults) else null

        // Some studio indexes rank a remix higher when queried with only one of several primary artists;
        // fallback to title-only query (strictly filtered by variant, duration, title tokens, and artist gates).
        if (bestMatch == null && title.trim().isNotBlank() && !combinedQuery.equals(title.trim(), ignoreCase = true)) {
            val titleOnlyResults = withTimeoutOrNull(5000L) {
                MusicApiService.instance.searchDirectSaavn(query = title.trim(), limit = 10)
            }?.results.orEmpty()
            if (titleOnlyResults.isNotEmpty()) {
                bestMatch = pickVerifiedMatch(titleOnlyResults)
            }
        }

        if (bestMatch == null) return null

        Log.i(TAG, "STUDIO_320 accepted verified match: '${bestMatch.song}' by '${bestMatch.primaryArtists}' (${bestMatch.duration}s for requested ${expectedDurationMs / 1000}s)")
        val encrypted = bestMatch.encryptedMediaUrl ?: return null
        return decryptDesUrl(encrypted)
    }

    fun decryptDesUrl(encryptedBase64: String): String? {
        return try {
            val keyBytes = DES_KEY.toByteArray(Charsets.UTF_8)
            val keySpec = SecretKeySpec(keyBytes, "DES")
            val cipher = Cipher.getInstance("DES/ECB/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, keySpec)

            val decodedBytes = Base64.decode(encryptedBase64, Base64.DEFAULT)
            val decryptedBytes = cipher.doFinal(decodedBytes)
            val rawUrl = String(decryptedBytes, Charsets.UTF_8).trim()

            // Upgrade to 320kbps MP4 full-length studio track
            rawUrl.replace("_96.mp4", "_320.mp4")
                .replace("_160.mp4", "_320.mp4")
        } catch (e: Exception) {
            Log.e(TAG, "Error decrypting DES audio URL: ${e.message}", e)
            null
        }
    }
}
