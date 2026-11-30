package com.vybe.music.data

import com.google.gson.Gson
import com.vybe.music.model.FollowedArtist
import com.vybe.music.model.Track
import com.vybe.music.utils.TrackUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class RecentPlayEntry(
    val trackId: String,
    val normalizedKey: String,
    val timestampMs: Long
)

data class SmartTasteProfile(
    val genreScores: Map<String, Float> = emptyMap(),
    val artistScores: Map<String, Float> = emptyMap(),
    val recentPlayed: List<RecentPlayEntry> = emptyList(),
    val lastDecayMs: Long = System.currentTimeMillis(),
    val seeded: Boolean = false
)

/**
 * On-device weighted taste profile engine.
 * Learns from listening duration, likes, playlist additions, artist follows, and quick skips
 * with gentle time decay, running strictly off the Main thread.
 */
object TasteProfileManager {
    private val gson = Gson()
    private val lock = Any()

    private const val DECAY_INTERVAL_MS = 3L * 24L * 60L * 60L * 1000L // 3 days
    private const val DECAY_FACTOR = 0.90f
    private const val MAX_RECENT_PLAYS = 100

    @Volatile
    private var cachedProfile: SmartTasteProfile? = null

    fun getProfile(storage: LocalMusicStorage): SmartTasteProfile {
        cachedProfile?.let { return it }
        synchronized(lock) {
            cachedProfile?.let { return it }
            val raw = storage.getSmartTasteProfileJson()
            val parsed = try {
                if (!raw.isNullOrBlank()) gson.fromJson(raw, SmartTasteProfile::class.java) else null
            } catch (_: Exception) {
                null
            } ?: SmartTasteProfile()

            val decayed = applyTimeDecayIfNeeded(parsed)
            cachedProfile = decayed
            if (decayed !== parsed) {
                persist(storage, decayed)
            }
            return decayed
        }
    }

    private fun applyTimeDecayIfNeeded(profile: SmartTasteProfile): SmartTasteProfile {
        val now = System.currentTimeMillis()
        if (now - profile.lastDecayMs < DECAY_INTERVAL_MS) return profile
        val decayedGenres = profile.genreScores.mapValues { (_, v) -> (v * DECAY_FACTOR).coerceAtLeast(0f) }
            .filterValues { it >= 0.2f }
        val decayedArtists = profile.artistScores.mapValues { (_, v) -> (v * DECAY_FACTOR).coerceAtLeast(0f) }
            .filterValues { it >= 0.2f }
        return profile.copy(
            genreScores = decayedGenres,
            artistScores = decayedArtists,
            lastDecayMs = now
        )
    }

    private fun persist(storage: LocalMusicStorage, profile: SmartTasteProfile) {
        cachedProfile = profile
        try {
            storage.saveSmartTasteProfileJson(gson.toJson(profile))
        } catch (_: Exception) {}
    }

    suspend fun seedIfNeeded(
        storage: LocalMusicStorage,
        likedTracks: List<Track>,
        followedArtists: List<FollowedArtist>,
        selectedGenres: Set<String>
    ) = withContext(Dispatchers.IO) {
        val current = getProfile(storage)
        if (current.seeded && (current.genreScores.isNotEmpty() || current.artistScores.isNotEmpty())) {
            return@withContext
        }

        val genres = current.genreScores.toMutableMap()
        val artists = current.artistScores.toMutableMap()

        selectedGenres.forEach { g ->
            val norm = TrackGenreResolver.normalizeGenreName(g)
            genres[norm] = (genres[norm] ?: 0f) + 4.0f
        }
        followedArtists.forEach { fa ->
            val key = fa.name.trim()
            if (key.isNotBlank()) {
                artists[key] = (artists[key] ?: 0f) + 6.0f
            }
        }
        likedTracks.take(20).forEach { track ->
            val primaryArtist = TrackUtils.extractPrimaryArtist(track.artist)
            if (primaryArtist.isNotBlank()) {
                artists[primaryArtist] = (artists[primaryArtist] ?: 0f) + 3.0f
            }
            val cachedG = TrackGenreResolver.getCachedGenre(storage, track)
            if (!cachedG.isNullOrBlank() && cachedG != "Music") {
                genres[cachedG] = (genres[cachedG] ?: 0f) + 3.0f
            }
        }

        synchronized(lock) {
            val updated = getProfile(storage).copy(
                genreScores = genres,
                artistScores = artists,
                seeded = true
            )
            persist(storage, updated)
        }
    }

    suspend fun recordSignal(
        storage: LocalMusicStorage,
        track: Track,
        genreDelta: Float,
        artistDelta: Float,
        recordAsRecentlyPlayed: Boolean = false
    ) = withContext(Dispatchers.IO) {
        val resolvedGenre = TrackGenreResolver.getCachedGenre(storage, track)
            ?: TrackGenreResolver.resolveGenre(storage, track)
        val primaryArtist = TrackUtils.extractPrimaryArtist(track.artist)

        synchronized(lock) {
            val current = getProfile(storage)
            val genres = current.genreScores.toMutableMap()
            val artists = current.artistScores.toMutableMap()

            if (resolvedGenre.isNotBlank() && resolvedGenre != "Music") {
                val updatedScore = ((genres[resolvedGenre] ?: 0f) + genreDelta).coerceIn(0f, 200f)
                if (updatedScore <= 0f) genres.remove(resolvedGenre) else genres[resolvedGenre] = updatedScore
            }

            if (primaryArtist.isNotBlank()) {
                val updatedArtistScore = ((artists[primaryArtist] ?: 0f) + artistDelta).coerceIn(0f, 200f)
                if (updatedArtistScore <= 0f) artists.remove(primaryArtist) else artists[primaryArtist] = updatedArtistScore
            }

            val recent = if (recordAsRecentlyPlayed) {
                val normKey = TrackUtils.normalizeTrackKey(track.title, track.artist)
                val entry = RecentPlayEntry(track.id, normKey, System.currentTimeMillis())
                (listOf(entry) + current.recentPlayed.filterNot { it.trackId == track.id || it.normalizedKey == normKey })
                    .take(MAX_RECENT_PLAYS)
            } else {
                current.recentPlayed
            }

            persist(
                storage,
                current.copy(
                    genreScores = genres,
                    artistScores = artists,
                    recentPlayed = recent,
                    seeded = true
                )
            )
        }
    }

    suspend fun recordArtistFollow(storage: LocalMusicStorage, artistName: String, delta: Float = 6.0f) =
        withContext(Dispatchers.IO) {
            val clean = artistName.trim()
            if (clean.isBlank()) return@withContext
            synchronized(lock) {
                val current = getProfile(storage)
                val artists = current.artistScores.toMutableMap()
                val next = ((artists[clean] ?: 0f) + delta).coerceIn(0f, 200f)
                if (next <= 0f) artists.remove(clean) else artists[clean] = next
                persist(storage, current.copy(artistScores = artists, seeded = true))
            }
        }

    fun getTopGenres(storage: LocalMusicStorage, limit: Int = 3): List<String> {
        return getProfile(storage).genreScores.entries
            .filter { it.value > 0f && it.key != "Music" }
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key }
    }

    fun getTopArtists(storage: LocalMusicStorage, limit: Int = 5): List<String> {
        return getProfile(storage).artistScores.entries
            .filter { it.value > 0f }
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key }
    }

    fun getRecentlyPlayedKeys(storage: LocalMusicStorage, windowMs: Long = 36L * 60L * 60L * 1000L): Set<String> {
        val cutoff = System.currentTimeMillis() - windowMs
        return getProfile(storage).recentPlayed
            .filter { it.timestampMs >= cutoff }
            .flatMap { listOf(it.trackId, it.normalizedKey) }
            .toSet()
    }
}
