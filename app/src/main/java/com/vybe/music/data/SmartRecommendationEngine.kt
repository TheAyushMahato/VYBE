package com.vybe.music.data

import com.google.gson.Gson
import com.vybe.music.data.audio.YouTubeAudioExtractor
import com.vybe.music.data.repository.MusicRepository
import com.vybe.music.model.Track
import com.vybe.music.utils.TrackUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class HomeSmartRecommendation(
    val activeGenre: String = "",
    val topGenres: List<String> = emptyList(),
    val tracks: List<Track> = emptyList(),
    val cachedAtMs: Long = 0L
)

/**
 * Generates personalized Home recommendations, genre-matched song mixes, and smart autoplay queues
 * using TrackGenreResolver + TasteProfileManager strictly on Dispatchers.IO.
 */
object SmartRecommendationEngine {
    private val gson = Gson()
    private const val HOME_CACHE_TTL_MS = 30L * 60L * 1000L // 30 minutes

    suspend fun loadHomeRecommendations(
        storage: LocalMusicStorage,
        musicRepository: MusicRepository,
        selectedGenreOverride: String? = null,
        forceRefresh: Boolean = false
    ): HomeSmartRecommendation = withContext(Dispatchers.IO) {
        val topGenres = TasteProfileManager.getTopGenres(storage, limit = 3)
        val topArtists = TasteProfileManager.getTopArtists(storage, limit = 4)
        val activeGenre = selectedGenreOverride?.takeIf { it.isNotBlank() }
            ?: topGenres.firstOrNull()
            ?: ""

        if (activeGenre.isBlank() && topArtists.isEmpty()) {
            return@withContext HomeSmartRecommendation()
        }

        // Check fast disk cache when not forced & no override
        if (!forceRefresh && selectedGenreOverride == null) {
            val cachedRaw = storage.getCachedHomeSmartRecsJson()
            if (!cachedRaw.isNullOrBlank()) {
                try {
                    val cached = gson.fromJson(cachedRaw, HomeSmartRecommendation::class.java)
                    val isFresh = cached != null &&
                        (System.currentTimeMillis() - cached.cachedAtMs) < HOME_CACHE_TTL_MS &&
                        cached.activeGenre == activeGenre &&
                        cached.tracks.isNotEmpty()
                    if (isFresh) {
                        return@withContext cached.copy(topGenres = topGenres)
                    }
                } catch (_: Exception) {}
            }
        }

        val recentKeys = TasteProfileManager.getRecentlyPlayedKeys(storage)
        val candidates = mutableListOf<Track>()

        // 1. Fetch tracks for active genre
        if (activeGenre.isNotBlank()) {
            val genreQuery = "best $activeGenre songs official audio"
            musicRepository.searchTracks(genreQuery).getOrNull()?.let { candidates.addAll(it) }
        }

        // 2. Fetch tracks for top affinity artists matching user taste
        for (artist in topArtists.take(2)) {
            musicRepository.getArtistTracks(artist).getOrNull()?.let { artistTracks ->
                candidates.addAll(artistTracks.take(6))
            }
        }

        val deduped = TrackUtils.deduplicateTracks(candidates)
            .filter { !YouTubeAudioExtractor.isUnofficialUpload(it.title, it.artist) }
            .filter { track ->
                val normKey = TrackUtils.normalizeTrackKey(track.title, track.artist)
                track.id !in recentKeys && normKey !in recentKeys
            }
            .take(16)

        val finalTracks = if (deduped.size >= 4) {
            deduped
        } else {
            TrackUtils.deduplicateTracks(candidates)
                .filter { !YouTubeAudioExtractor.isUnofficialUpload(it.title, it.artist) }
                .take(16)
        }

        val result = HomeSmartRecommendation(
            activeGenre = activeGenre,
            topGenres = topGenres,
            tracks = finalTracks,
            cachedAtMs = System.currentTimeMillis()
        )

        if (selectedGenreOverride == null && finalTracks.isNotEmpty()) {
            try {
                storage.saveCachedHomeSmartRecsJson(gson.toJson(result))
            } catch (_: Exception) {}
        }

        result
    }

    suspend fun buildSmartSongMix(
        storage: LocalMusicStorage,
        musicRepository: MusicRepository,
        seedTrack: Track
    ): List<Track> = withContext(Dispatchers.IO) {
        val seedGenre = TrackGenreResolver.resolveGenre(storage, seedTrack)
        val primaryArtist = TrackUtils.extractPrimaryArtist(seedTrack.artist)
        val taste = TasteProfileManager.getProfile(storage)
        val recentKeys = TasteProfileManager.getRecentlyPlayedKeys(storage, windowMs = 6L * 60L * 60L * 1000L)

        val candidates = mutableListOf<Track>()
        if (primaryArtist.isNotBlank()) {
            musicRepository.getArtistTracks(primaryArtist).getOrNull()?.let { candidates.addAll(it.take(8)) }
        }
        if (seedGenre.isNotBlank() && seedGenre != "Music") {
            musicRepository.searchTracks("best $seedGenre hits ${primaryArtist}".trim()).getOrNull()?.let { candidates.addAll(it.take(12)) }
        } else {
            musicRepository.searchTracks("$primaryArtist ${seedTrack.title}").getOrNull()?.let { candidates.addAll(it.take(12)) }
        }

        val seedKey = TrackUtils.normalizeTrackKey(seedTrack.title, seedTrack.artist)
        val scored = TrackUtils.deduplicateTracks(candidates)
            .filter { track ->
                track.id != seedTrack.id &&
                    TrackUtils.normalizeTrackKey(track.title, track.artist) != seedKey &&
                    !YouTubeAudioExtractor.isUnofficialUpload(track.title, track.artist)
            }
            .sortedByDescending { track ->
                val artist = TrackUtils.extractPrimaryArtist(track.artist)
                var score = 0f
                if (artist.equals(primaryArtist, ignoreCase = true)) score += 6f
                score += (taste.artistScores[artist] ?: 0f) * 0.4f
                val cachedG = TrackGenreResolver.getCachedGenre(storage, track)
                if (cachedG != null && cachedG.equals(seedGenre, ignoreCase = true)) score += 5f
                if (track.id in recentKeys) score -= 4f
                score
            }
            .take(19)

        listOf(seedTrack) + scored
    }

    suspend fun fetchAutoplayTracks(
        storage: LocalMusicStorage,
        musicRepository: MusicRepository,
        currentTrack: Track?,
        existingIds: Set<String>,
        existingKeys: Set<String>
    ): List<Track> = withContext(Dispatchers.IO) {
        val candidates = mutableListOf<Track>()
        val primaryArtist = currentTrack?.let { TrackUtils.extractPrimaryArtist(it.artist) }
            ?: TasteProfileManager.getTopArtists(storage, 1).firstOrNull()
            ?: ""
        val genre = currentTrack?.let { TrackGenreResolver.resolveGenre(storage, it) }
            ?: TasteProfileManager.getTopGenres(storage, 1).firstOrNull()
            ?: ""

        if (primaryArtist.isNotBlank()) {
            musicRepository.getArtistTracks(primaryArtist).getOrNull()?.let { candidates.addAll(it.take(6)) }
        }
        if (genre.isNotBlank() && genre != "Music") {
            musicRepository.searchTracks("$genre $primaryArtist songs".trim()).getOrNull()?.let { candidates.addAll(it.take(8)) }
        } else if (primaryArtist.isNotBlank()) {
            musicRepository.searchTracks("$primaryArtist top songs").getOrNull()?.let { candidates.addAll(it.take(8)) }
        }

        val recentKeys = TasteProfileManager.getRecentlyPlayedKeys(storage, windowMs = 12L * 60L * 60L * 1000L)
        TrackUtils.deduplicateTracks(candidates)
            .filter { !YouTubeAudioExtractor.isUnofficialUpload(it.title, it.artist) }
            .filter { track ->
                val key = TrackUtils.normalizeTrackKey(track.title, track.artist)
                track.id !in existingIds && key !in existingKeys && track.id !in recentKeys && key !in recentKeys
            }
            .take(8)
    }
}
