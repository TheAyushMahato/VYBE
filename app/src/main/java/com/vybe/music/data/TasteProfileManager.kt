package com.vybe.music.data

import com.google.gson.Gson
import com.vybe.music.data.repository.ArtistRepository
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

    fun clearInMemoryCache() {
        synchronized(lock) {
            cachedProfile = null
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

    /**
     * Unified real-user top-artist scorer combining ALL 4 personal signals:
     * 1. Statistics / Listening History / Scrobbles (playCount + recency weight)
     * 2. Liked Songs
     * 3. Followed Artists
     * 4. Custom Playlist tracks
     * Only falls back to onboarding `selectedArtists` if all 4 real signals are empty.
     */
    fun computeUnifiedTopArtists(
        storage: LocalMusicStorage,
        stats: PlaybackStats = storage.getPlaybackStats(),
        likedTracks: List<Track> = storage.getLikedTracks(),
        followedArtists: List<FollowedArtist> = storage.getFollowedArtists(),
        playlistTracks: List<Track> = storage.getCustomPlaylists().flatMap { it.tracks },
        selectedArtists: Set<String> = storage.getSelectedArtists(),
        limit: Int = 6
    ): List<String> {
        val scores = LinkedHashMap<String, Float>()
        val canonicalNames = LinkedHashMap<String, String>()

        fun addScore(rawArtist: String, delta: Float) {
            val clean = TrackUtils.extractPrimaryArtist(rawArtist).trim()
            if (clean.isBlank() ||
                clean.equals("Unknown", ignoreCase = true) ||
                clean.equals("Unknown Artist", ignoreCase = true) ||
                clean.equals("Various Artists", ignoreCase = true) ||
                clean.equals("YouTube", ignoreCase = true) ||
                clean.equals("Featured", ignoreCase = true)
            ) return
            val key = clean.lowercase()
            canonicalNames.putIfAbsent(key, clean)
            scores[key] = (scores[key] ?: 0f) + delta
        }

        // 1. Statistics / Scrobbles / Listening History (recentTracks ordered most-recent-first)
        val seenHistoryKeys = HashSet<String>()
        stats.recentTracks.forEachIndexed { idx, track ->
            val normKey = PlaybackStats.normalizedKey(track)
            if (seenHistoryKeys.add(normKey)) {
                val plays = stats.getPlayCount(track).coerceAtLeast(1)
                val recencyBoost = when {
                    idx < 5 -> 2.5f
                    idx < 15 -> 1.5f
                    idx < 40 -> 0.75f
                    else -> 0.25f
                }
                addScore(track.artist, plays * 3.0f + recencyBoost)
            }
        }

        // 2. Liked Songs
        likedTracks.forEach { track ->
            addScore(track.artist, 4.0f)
        }

        // 3. Followed Artists
        followedArtists.forEach { fa ->
            addScore(fa.name, 8.0f)
        }

        // 4. Custom Playlist tracks
        playlistTracks.forEach { track ->
            addScore(track.artist, 2.0f)
        }

        // Include non-trivial live session affinities from TasteProfileManager
        val profile = getProfile(storage)
        profile.artistScores.forEach { (artist, score) ->
            if (score > 0.5f) {
                addScore(artist, score * 0.5f)
            }
        }

        // Only use onboarding selectedArtists gently as tiebreaker/cold-start
        val hasRealActivity = scores.isNotEmpty()
        selectedArtists.forEach { artist ->
            addScore(artist, if (hasRealActivity) 1.5f else 4.0f)
        }

        return scores.entries
            .filter { it.value > 0f }
            .sortedByDescending { it.value }
            .take(limit)
            .mapNotNull { canonicalNames[it.key] }
    }

    suspend fun seedIfNeeded(
        storage: LocalMusicStorage,
        likedTracks: List<Track>,
        followedArtists: List<FollowedArtist>,
        selectedGenres: Set<String>,
        stats: PlaybackStats = storage.getPlaybackStats(),
        playlistTracks: List<Track> = storage.getCustomPlaylists().flatMap { it.tracks },
        selectedArtists: Set<String> = storage.getSelectedArtists(),
        forceReseed: Boolean = false
    ) = withContext(Dispatchers.IO) {
        val current = getProfile(storage)
        val hasLibrarySignals = likedTracks.isNotEmpty() ||
            followedArtists.isNotEmpty() ||
            stats.recentTracks.isNotEmpty() ||
            playlistTracks.isNotEmpty()

        val computedTop = computeUnifiedTopArtists(
            storage = storage,
            stats = stats,
            likedTracks = likedTracks,
            followedArtists = followedArtists,
            playlistTracks = playlistTracks,
            selectedArtists = selectedArtists,
            limit = 3
        )
        val topStoredArtist = current.artistScores.entries.maxByOrNull { it.value }?.key
        val needsReseed = forceReseed ||
            !current.seeded ||
            (hasLibrarySignals && current.artistScores.isEmpty()) ||
            (computedTop.isNotEmpty() && topStoredArtist != null &&
                !computedTop.first().equals(topStoredArtist, ignoreCase = true) &&
                hasLibrarySignals)

        if (!needsReseed) {
            return@withContext
        }

        val genres = if (forceReseed) mutableMapOf() else current.genreScores.toMutableMap()
        val artists = if (forceReseed) mutableMapOf() else current.artistScores.toMutableMap()

        selectedGenres.forEach { g ->
            val norm = TrackGenreResolver.normalizeGenreName(g)
            if (norm.isNotBlank() && norm != "Music") {
                genres[norm] = maxOf(genres[norm] ?: 0f, 4.0f)
            }
        }

        val freshArtistScores = LinkedHashMap<String, Float>()
        val canonicalArtists = LinkedHashMap<String, String>()
        fun addFreshArtist(raw: String, delta: Float) {
            val clean = TrackUtils.extractPrimaryArtist(raw).trim()
            if (clean.isBlank() || clean.equals("Unknown", true) || clean.equals("YouTube", true)) return
            val k = clean.lowercase()
            canonicalArtists.putIfAbsent(k, clean)
            freshArtistScores[k] = (freshArtistScores[k] ?: 0f) + delta
        }
        fun boostTrackGenre(track: Track, weight: Float) {
            val cachedG = TrackGenreResolver.getCachedGenre(storage, track)
            if (!cachedG.isNullOrBlank() && cachedG != "Music") {
                genres[cachedG] = (genres[cachedG] ?: 0f) + weight
            } else {
                val inferred = inferRegionalGenreFromText("${track.artist} ${track.title} ${track.album}")
                if (inferred != null) {
                    genres[inferred] = (genres[inferred] ?: 0f) + (weight * 0.7f)
                }
            }
        }

        stats.recentTracks.take(60).forEachIndexed { idx, track ->
            val plays = stats.getPlayCount(track).coerceAtLeast(1)
            val recency = if (idx < 10) 2.0f else 0.5f
            addFreshArtist(track.artist, plays * 3.0f + recency)
            boostTrackGenre(track, plays * 1.5f)
        }
        likedTracks.take(40).forEach { track ->
            addFreshArtist(track.artist, 4.0f)
            boostTrackGenre(track, 3.0f)
        }
        followedArtists.forEach { fa ->
            addFreshArtist(fa.name, 8.0f)
        }
        playlistTracks.take(50).forEach { track ->
            addFreshArtist(track.artist, 2.0f)
            boostTrackGenre(track, 1.5f)
        }
        if (freshArtistScores.isEmpty()) {
            selectedArtists.forEach { addFreshArtist(it, 4.0f) }
        }

        freshArtistScores.forEach { (k, v) ->
            val name = canonicalArtists[k] ?: return@forEach
            val existingKey = artists.keys.firstOrNull { it.equals(name, ignoreCase = true) }
            if (existingKey != null && existingKey != name) {
                val oldVal = artists.remove(existingKey) ?: 0f
                artists[name] = maxOf(oldVal, v)
            } else {
                artists[name] = maxOf(artists[name] ?: 0f, v)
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

    private fun inferRegionalGenreFromText(rawText: String): String? {
        val text = rawText.lowercase()
        return when {
            listOf("aujla", "diljit", "dosanjh", "sidhu", "moose", "shubh", "ap dhillon", "punjabi", "talwiinder", "cheema", "arjan").any { text.contains(it) } -> "Punjabi"
            listOf("arijit", "pritam", "atif", "shreya", "jubin", "kk", "mohit chauhan", "darshan", "bollywood", "hindi").any { text.contains(it) } -> "Bollywood"
            listOf("anirudh", "rahman", "thaman", "sid sriram", "tamil", "telugu").any { text.contains(it) } -> "South Indian"
            listOf("weeknd", "frank ocean", "sza", "brent", "khalid").any { text.contains(it) } -> "R&B"
            listOf("arctic monkeys", "neighbourhood", "tame impala", "lana del rey", "cigarettes after sex").any { text.contains(it) } -> "Indie"
            else -> null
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

    enum class UserLanguagePreference {
        ENGLISH_ONLY,
        HINDI_INDIAN_ONLY,
        MIXED
    }

    private val INDIAN_ARTIST_EXACT_OR_PHRASE = listOf(
        "arijit", "pritam", "atif aslam", "shreya ghoshal", "darshan raval", "anuv jain",
        "ap dhillon", "diljit", "dosanjh", "karan aujla", "sidhu moose", "moose wala",
        "talwiinder", "shubh", "badshah", "honey singh", "jubin nautiyal", "mohit chauhan",
        "sonu nigam", "alka yagnik", "udit narayan", "kumar sanu", "a.r. rahman", "ar rahman",
        "anirudh", "vishal-shekhar", "vishal mishra", "mithoon", "neha kakkar", "sunidhi chauhan",
        "b praak", "guru randhawa", "raftaar", "seedhe maut", "prateek kuhad", "amit trivedi",
        "armaan malik", "kailash kher", "rahat fateh", "nusrat fateh", "jagjit singh",
        "sachin-jigar", "tanishk bagchi", "sachet", "parampara", "stebin ben", "harddy sandhu",
        "jassie gill", "ammy virk", "sid sriram", "devi sri", "thaman", "hanumankind",
        "bollywood", "punjabi", "hindi", "bhangra", "sufi", "desi hip", "tollywood", "kollywood",
        "kesariya", "chaleya", "tum hi ho", "nishaan", "mohabbat", "zindagi", "baarishein",
        "pehle bhi main", "tauba tauba", "brown munde", "kun faya", "raataan lambiyan",
        "mann bharryaa", "kal ho naa ho", "genda phool", "tajdar-e-haram", "sunn raha hai",
        "born to shine"
    )

    private val INDIAN_WORD_BOUNDARY_REGEX = Regex(
        """\b(kk|dil|ishq|pyaar|pyar|tera|tere|mera|mere|sanam|naina|raat|yaar|khuda|rabba|jaana|sapna|husn|tum|hum|zara|saaiyaan|heeriye|nanchaku)\b""",
        RegexOption.IGNORE_CASE
    )

    private val ENGLISH_ARTIST_OR_GENRE_TOKENS = listOf(
        "the weeknd", "weeknd", "frank ocean", "sza", "drake", "taylor swift", "billie eilish",
        "sabrina carpenter", "dua lipa", "ed sheeran", "justin bieber", "ariana grande",
        "kendrick lamar", "travis scott", "post malone", "lana del rey", "arctic monkeys",
        "neighbourhood", "cigarettes after sex", "chase atlantic", "tame impala", "coldplay",
        "bruno mars", "alan walker", "britney spears", "katy perry", "rihanna", "eminem",
        "kanye", "adele", "harry styles", "olivia rodrigo", "charlie puth", "shawn mendes",
        "brent faiyaz", "khalid", "linkin park", "imagine dragons", "maroon 5", "doja cat",
        "r&b", "synthwave", "nu-disco", "dance-pop", "alt-pop", "hip-hop", "hip hop",
        "indie rock", "alt-rock", "dream pop", "baroque pop", "psychedelic", "edm",
        "electronic", "west coast", "neo soul", "pop /", "/ pop", "singer-songwriter"
    )

    private val ENGLISH_COMMON_WORD_REGEX = Regex(
        """\b(the|you|your|love|night|midnight|heart|dream|dreams|wedding|starboy|birds|feather|summer|summertime|sadness|toxic|levitating|espresso|yellow|cruel|girls|ghost|baby|life|dark|light|away|with|without|forever|broken|dancing|tears)\b""",
        RegexOption.IGNORE_CASE
    )

    fun isAllowedSpotlightScript(
        artistName: String,
        explicitlyPlayedOrFollowed: Set<String> = emptySet()
    ): Boolean {
        val trimmed = artistName.trim()
        if (trimmed.length < 2) return false
        val low = trimmed.lowercase()
        if (low == "unknown" || low == "unknown artist" || low == "various artists" ||
            low == "youtube" || low == "featured" || low == "music"
        ) {
            return false
        }
        if (explicitlyPlayedOrFollowed.contains(low)) {
            return true
        }
        var hasLetter = false
        for (ch in trimmed) {
            if (!Character.isLetter(ch)) continue
            hasLetter = true
            val code = ch.code
            val allowed = code in 0x0041..0x024F || // Basic Latin & Latin Extended
                code in 0x1E00..0x1EFF || // Latin Extended Additional
                code in 0x0900..0x097F || // Devanagari
                code in 0x0A00..0x0A7F || // Gurmukhi
                code in 0x0B80..0x0CFF    // Tamil / Telugu / Kannada
            if (!allowed) return false
        }
        return hasLetter
    }

    private fun containsIndianScript(text: String): Boolean {
        for (ch in text) {
            val code = ch.code
            if (code in 0x0900..0x0D7F) return true
        }
        return false
    }

    fun classifyArtistLanguage(artistName: String, genreHint: String? = null): String {
        val trimmed = artistName.trim()
        if (trimmed.isBlank()) return "NEUTRAL"
        if (!isAllowedSpotlightScript(trimmed)) return "FOREIGN"
        val combined = "$trimmed ${genreHint.orEmpty()}".lowercase()
        if (containsIndianScript(combined)) return "INDIAN"
        if (INDIAN_ARTIST_EXACT_OR_PHRASE.any { combined.contains(it) } ||
            INDIAN_WORD_BOUNDARY_REGEX.containsMatchIn(combined)
        ) {
            return "INDIAN"
        }
        val catalogGenre = ArtistRepository.findVerifiedSummary(trimmed)?.genre?.lowercase().orEmpty()
        val full = "$combined $catalogGenre"
        if (INDIAN_ARTIST_EXACT_OR_PHRASE.any { full.contains(it) }) return "INDIAN"
        if (ENGLISH_ARTIST_OR_GENRE_TOKENS.any { full.contains(it) }) return "ENGLISH"
        return "NEUTRAL"
    }

    fun classifyTrackLanguage(storage: LocalMusicStorage?, track: Track): String {
        val primaryArtist = TrackUtils.extractPrimaryArtist(track.artist)
        val cachedGenre = if (storage != null) TrackGenreResolver.getCachedGenre(storage, track).orEmpty() else ""
        val catalogGenre = ArtistRepository.findVerifiedSummary(primaryArtist)?.genre.orEmpty()
        val combinedText = "${track.artist} ${track.title} ${track.album} $cachedGenre $catalogGenre"

        if (containsIndianScript(combinedText)) return "INDIAN"
        val low = combinedText.lowercase()
        if (INDIAN_ARTIST_EXACT_OR_PHRASE.any { low.contains(it) } ||
            INDIAN_WORD_BOUNDARY_REGEX.containsMatchIn(low)
        ) {
            return "INDIAN"
        }
        if (ENGLISH_ARTIST_OR_GENRE_TOKENS.any { low.contains(it) }) {
            return "ENGLISH"
        }
        if (primaryArtist.isNotBlank() && isAllowedSpotlightScript(primaryArtist) &&
            ENGLISH_COMMON_WORD_REGEX.containsMatchIn(track.title)
        ) {
            return "ENGLISH"
        }
        return "NEUTRAL"
    }

    fun detectUserLanguagePreference(
        storage: LocalMusicStorage,
        stats: PlaybackStats = storage.getPlaybackStats(),
        likedTracks: List<Track> = storage.getLikedTracks(),
        playlistTracks: List<Track> = storage.getCustomPlaylists().flatMap { it.tracks },
        followedArtists: List<FollowedArtist> = storage.getFollowedArtists()
    ): UserLanguagePreference {
        var englishScore = 0f
        var indianScore = 0f

        fun addTagScore(tag: String, weight: Float) {
            when (tag) {
                "ENGLISH" -> englishScore += weight
                "INDIAN" -> indianScore += weight
            }
        }

        stats.recentTracks.take(80).forEach { track ->
            val plays = stats.getPlayCount(track).coerceAtLeast(1)
            addTagScore(classifyTrackLanguage(storage, track), plays * 2.0f)
        }
        likedTracks.take(60).forEach { track ->
            addTagScore(classifyTrackLanguage(storage, track), 2.5f)
        }
        playlistTracks.take(80).forEach { track ->
            addTagScore(classifyTrackLanguage(storage, track), 1.5f)
        }
        followedArtists.forEach { fa ->
            addTagScore(classifyArtistLanguage(fa.name), 4.0f)
        }

        val total = englishScore + indianScore
        if (total > 0f) {
            val englishRatio = englishScore / total
            val indianRatio = indianScore / total
            return when {
                englishRatio >= 0.75f -> UserLanguagePreference.ENGLISH_ONLY
                indianRatio >= 0.75f -> UserLanguagePreference.HINDI_INDIAN_ONLY
                else -> UserLanguagePreference.MIXED
            }
        }

        val langs = storage.getSelectedLanguages().map { it.lowercase() }
        val hasEng = langs.any { it.contains("english") }
        val hasInd = langs.any {
            it.contains("hindi") || it.contains("punjabi") || it.contains("tamil") ||
                it.contains("telugu") || it.contains("bollywood") || it.contains("indian")
        }
        return when {
            hasEng && !hasInd -> UserLanguagePreference.ENGLISH_ONLY
            hasInd && !hasEng -> UserLanguagePreference.HINDI_INDIAN_ONLY
            else -> UserLanguagePreference.MIXED
        }
    }
}
