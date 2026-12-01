package com.vybe.music.data

import com.google.gson.Gson
import com.vybe.music.data.audio.YouTubeAudioExtractor
import com.vybe.music.data.repository.ArtistRepository
import com.vybe.music.data.repository.MusicRepository
import com.vybe.music.model.ArtistSummary
import com.vybe.music.model.FollowedArtist
import com.vybe.music.model.Track
import com.vybe.music.utils.TrackUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.Calendar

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
    private val REJECTED_COMPILATION_KEYWORDS = listOf(
        "#shorts", "shorts", "top 10", "top 20", "top 50", "top 100", "viral shorts",
        "playlist", "jukebox", "nonstop", "non-stop", "megamix", "compilation",
        "collection", "full album", "best pop music", "best songs 20", "hits 202"
    )

    private fun isValidRecommendedTrack(track: Track): Boolean {
        if (YouTubeAudioExtractor.isUnofficialUpload(track.title, track.artist)) return false
        val lowTitle = track.title.lowercase()
        val lowArtist = track.artist.lowercase()
        if (REJECTED_COMPILATION_KEYWORDS.any { lowTitle.contains(it) || lowArtist.contains(it) }) {
            return false
        }
        // Reject clips under 60s or long compilations over 9 minutes when duration is available
        if (track.durationMs > 0L && (track.durationMs < 60_000L || track.durationMs > 540_000L)) {
            return false
        }
        return true
    }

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
                    val filteredCachedTracks = cached?.tracks?.filter { isValidRecommendedTrack(it) }.orEmpty()
                    val isFresh = cached != null &&
                        (System.currentTimeMillis() - cached.cachedAtMs) < HOME_CACHE_TTL_MS &&
                        cached.activeGenre == activeGenre &&
                        filteredCachedTracks.size >= 4
                    if (isFresh) {
                        return@withContext cached.copy(topGenres = topGenres, tracks = filteredCachedTracks)
                    }
                } catch (_: Exception) {}
            }
        }

        val recentKeys = TasteProfileManager.getRecentlyPlayedKeys(storage)
        val candidates = mutableListOf<Track>()

        // 1. Fetch tracks for top affinity artists matching user taste first (highest signal single tracks)
        for (artist in topArtists.take(3)) {
            musicRepository.getArtistTracks(artist).getOrNull()?.let { artistTracks ->
                candidates.addAll(artistTracks.take(6))
            }
        }

        // 2. Fetch genre tracks using targeted single-track search query
        if (activeGenre.isNotBlank()) {
            val genreQuery = "$activeGenre hits"
            musicRepository.searchTracks(genreQuery).getOrNull()?.let { candidates.addAll(it) }
        }

        val deduped = TrackUtils.deduplicateTracks(candidates)
            .filter { isValidRecommendedTrack(it) }
            .filter { track ->
                val normKey = TrackUtils.normalizeTrackKey(track.title, track.artist)
                track.id !in recentKeys && normKey !in recentKeys
            }
            .take(16)

        val finalTracks = if (deduped.size >= 4) {
            deduped
        } else {
            TrackUtils.deduplicateTracks(candidates)
                .filter { isValidRecommendedTrack(it) }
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

    /**
     * Strict Known-Tracks Exclusion Filter across Liked Songs, ALL custom playlists,
     * downloaded tracks, full listening history / Jump back in, and TasteProfileManager recent history.
     * Matches both track.id AND normalized "$cleanTitle|$primaryArtist".
     */
    fun buildKnownTrackExclusions(
        storage: LocalMusicStorage,
        likedTracks: List<Track>,
        customPlaylistTracks: List<Track>,
        downloadedTracks: List<Track>,
        historyTracks: List<Track>
    ): Set<String> {
        val exclusions = HashSet<String>(
            (likedTracks.size + customPlaylistTracks.size + downloadedTracks.size + historyTracks.size) * 2 + 64
        )
        fun addTrack(t: Track) {
            if (t.id.isNotBlank()) exclusions.add(t.id)
            val norm = TrackUtils.normalizeTrackKey(t.title, t.artist)
            if (norm.isNotBlank() && norm != "|") exclusions.add(norm)
        }
        likedTracks.forEach(::addTrack)
        customPlaylistTracks.forEach(::addTrack)
        downloadedTracks.forEach(::addTrack)
        historyTracks.forEach(::addTrack)
        TasteProfileManager.getRecentlyPlayedKeys(storage, windowMs = 365L * 24L * 3600L * 1000L).forEach {
            if (it.isNotBlank()) exclusions.add(it)
        }
        return exclusions
    }

    fun isExcludedTrack(track: Track, exclusions: Set<String>): Boolean {
        if (track.id in exclusions) return true
        val normKey = TrackUtils.normalizeTrackKey(track.title, track.artist)
        return normKey in exclusions
    }

    /**
     * Builds "Quick picks" strictly matching the user's real affinity artists and taste.
     * NEVER injects unrelated India/devotional/regional charts when user taste data exists.
     */
    suspend fun generatePersonalizedQuickPicks(
        storage: LocalMusicStorage,
        musicRepository: MusicRepository,
        affinityArtists: List<String>,
        likedTracks: List<Track>,
        historyTracks: List<Track>,
        hasUserTasteData: Boolean
    ): List<Track> = withContext(Dispatchers.IO) {
        val seedArtists = affinityArtists.filter { it.isNotBlank() }.distinct()
        val topGenres = TasteProfileManager.getTopGenres(storage, limit = 2)
        val candidates = mutableListOf<Track>()

        // 1. Primary affinity artist(s) first — mirrors "Because you listen to <Artist>"
        val leadArtists = seedArtists.take(4)
        if (leadArtists.isNotEmpty()) {
            val fetchedLists = coroutineScope {
                leadArtists.mapIndexed { idx, artist ->
                    async {
                        val direct = musicRepository.getArtistTracks(artist).getOrNull().orEmpty()
                            .filter { isValidRecommendedTrack(it) }
                        if (direct.size >= 4) {
                            direct.take(if (idx == 0) 8 else 4)
                        } else {
                            val detailSongs = ArtistRepository.getArtistDetail(artist, musicRepository).topSongs
                                .filter { isValidRecommendedTrack(it) }
                            (direct + detailSongs).take(if (idx == 0) 8 else 4)
                        }
                    }
                }.awaitAll()
            }
            fetchedLists.forEach { candidates.addAll(it) }
        }

        // 2. Supplement with similar/related artists matching lead artist & user taste (not random charts)
        val primaryArtist = seedArtists.firstOrNull()
        if (!primaryArtist.isNullOrBlank() && candidates.size < 14) {
            val relatedNames = ArtistRepository.getGenuineRelatedArtistNames(primaryArtist)
                .filter { rel -> seedArtists.none { it.equals(rel, ignoreCase = true) } }
                .take(3)
            if (relatedNames.isNotEmpty()) {
                val relTracks = coroutineScope {
                    relatedNames.map { rel ->
                        async {
                            musicRepository.getArtistTracks(rel).getOrNull().orEmpty()
                                .filter { isValidRecommendedTrack(it) }
                                .take(4)
                        }
                    }.awaitAll()
                }
                relTracks.forEach { candidates.addAll(it) }
            }
        }

        // 3. Top taste genre hits (English/global or regional strictly aligned with user taste)
        if (candidates.size < 12 && topGenres.isNotEmpty()) {
            for (g in topGenres.take(2)) {
                musicRepository.searchTracks("best $g official hits").getOrNull()?.let { res ->
                    candidates.addAll(res.filter { isValidRecommendedTrack(it) }.take(6))
                }
            }
        }

        // 4. Only if network yielded very few tracks AND user has real liked/history songs, fill cleanly from user's own taste tracks
        if (hasUserTasteData && candidates.size < 8) {
            val tastePool = (likedTracks + historyTracks).filter { isValidRecommendedTrack(it) }
            val filteredTaste = if (!primaryArtist.isNullOrBlank()) {
                val matching = tastePool.filter { t ->
                    seedArtists.any { a -> t.artist.contains(a, ignoreCase = true) }
                }
                matching + tastePool
            } else {
                tastePool
            }
            candidates.addAll(filteredTaste.take(12))
        }

        TrackUtils.deduplicateTracks(candidates).take(16)
    }

    /**
     * Generates 100% unheard discoveries for "Fresh finds".
     * Strictly excludes ALL Liked Songs, Custom Playlist tracks, Downloads, Listening History / Jump back in,
     * and items already displayed in Quick picks / Smart Genre Recs.
     * NEVER falls back to Liked Songs or Listening History.
     */
    suspend fun generateFreshFinds(
        storage: LocalMusicStorage,
        musicRepository: MusicRepository,
        affinityArtists: List<String>,
        followedArtists: List<FollowedArtist>,
        knownExclusions: Set<String>,
        displayedQuickPicks: List<Track>,
        displayedSmartRecs: List<Track>
    ): List<Track> = withContext(Dispatchers.IO) {
        val allExclusions = knownExclusions.toMutableSet()
        (displayedQuickPicks + displayedSmartRecs).forEach { t ->
            if (t.id.isNotBlank()) allExclusions.add(t.id)
            val norm = TrackUtils.normalizeTrackKey(t.title, t.artist)
            if (norm.isNotBlank() && norm != "|") allExclusions.add(norm)
        }

        val seedArtists = (followedArtists.map { it.name } + affinityArtists)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        val topGenres = TasteProfileManager.getTopGenres(storage, limit = 3)
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val candidatePool = mutableListOf<Track>()

        // 1. Discover tracks from genuine similar / related artists to user's affinity & followed artists
        val relatedNames = coroutineScope {
            seedArtists.take(3).map { artist ->
                async { ArtistRepository.getGenuineRelatedArtistNames(artist).take(3) }
            }.awaitAll().flatten().distinct()
        }.take(6)

        if (relatedNames.isNotEmpty()) {
            coroutineScope {
                relatedNames.map { rel ->
                    async {
                        musicRepository.getArtistTracks(rel).getOrNull().orEmpty()
                            .filter { isValidRecommendedTrack(it) }
                            .take(6)
                    }
                }.awaitAll()
            }.forEach { candidatePool.addAll(it) }
        }

        // 2. Deep cuts / newer releases by affinity artists (unheard after exclusion filter)
        if (seedArtists.isNotEmpty()) {
            coroutineScope {
                seedArtists.take(3).map { artist ->
                    async {
                        val aTracks = musicRepository.getArtistTracks(artist).getOrNull().orEmpty()
                        val searchNew = musicRepository.searchTracks("$artist new release official").getOrNull().orEmpty()
                        (aTracks + searchNew).filter { isValidRecommendedTrack(it) }.take(8)
                    }
                }.awaitAll()
            }.forEach { candidatePool.addAll(it) }
        }

        // 3. New & trending releases strictly within user's top resolved genres
        val genreQueries = if (topGenres.isNotEmpty()) {
            topGenres.flatMap { genre ->
                listOf("new $genre songs $year official", "$genre hidden gems official")
            }.take(4)
        } else if (seedArtists.isNotEmpty()) {
            listOf("${seedArtists.first()} similar songs official", "new alternative pop r&b $year official")
        } else {
            listOf("new pop releases $year official", "best new global songs $year official")
        }

        coroutineScope {
            genreQueries.map { q ->
                async {
                    musicRepository.searchTracks(q).getOrNull().orEmpty()
                        .filter { isValidRecommendedTrack(it) }
                        .take(10)
                }
            }.awaitAll()
        }.forEach { candidatePool.addAll(it) }

        var fresh = TrackUtils.deduplicateTracks(candidatePool)
            .filter { !isExcludedTrack(it, allExclusions) }

        // 4. If filtered pool is still low (< 8), run additional fresh discovery queries on Dispatchers.IO (never fall back to Liked/History!)
        if (fresh.size < 8) {
            val extraQueries = buildList {
                topGenres.firstOrNull()?.let { g ->
                    add("underrated $g tracks official")
                    add("latest $g releases official")
                }
                seedArtists.firstOrNull()?.let { a ->
                    add("artists like $a songs")
                }
                if (isEmpty()) {
                    add("fresh new music $year official")
                }
            }
            val extraPool = mutableListOf<Track>()
            for (q in extraQueries.take(3)) {
                musicRepository.searchTracks(q).getOrNull()?.let { list ->
                    extraPool.addAll(list.filter { isValidRecommendedTrack(it) })
                }
            }
            fresh = TrackUtils.deduplicateTracks(fresh + extraPool)
                .filter { !isExcludedTrack(it, allExclusions) }
        }

        fresh.take(16)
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

    private const val VYBE_FLOW_POSTER_TTL_MS = 5L * 60L * 60L * 1000L // 5 hours
    private const val SPOTLIGHT_ROTATION_TTL_MS = 6L * 60L * 60L * 1000L // 6 hours

    fun isValidHeroArtwork(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase().trim()
        if (lower.contains("default_artist") || lower.contains("/artist//") ||
            lower.contains("d41d8cd98f00b204e9800998ecf8427e")
        ) {
            return false
        }
        if (lower.contains("bts") || lower.contains("bangtan")) return false
        return true
    }

    fun upgradeToHdHeroArtwork(url: String): String {
        var hd = url.trim()
        if (hd.contains("500x500")) {
            hd = hd.replace("500x500", "1000x1000")
        }
        if (hd.contains("100x100bb")) {
            hd = hd.replace("100x100bb", "1000x1000bb")
        }
        return hd
    }

    private fun isSameCalendarDay(t1: Long, t2: Long): Boolean {
        if (t1 <= 0L || t2 <= 0L) return false
        val c1 = Calendar.getInstance().apply { timeInMillis = t1 }
        val c2 = Calendar.getInstance().apply { timeInMillis = t2 }
        return c1.get(Calendar.YEAR) == c2.get(Calendar.YEAR) &&
            c1.get(Calendar.DAY_OF_YEAR) == c2.get(Calendar.DAY_OF_YEAR)
    }

    /**
     * Resolves a single steady Vybe Flow poster URL matched to the user's dominant language
     * (ENGLISH_ONLY, HINDI_INDIAN_ONLY, or MIXED) and locked per account UID for 5 hours.
     */
    fun resolveVybeFlowPoster(
        storage: LocalMusicStorage,
        stats: PlaybackStats = storage.getPlaybackStats(),
        likedTracks: List<Track> = storage.getLikedTracks(),
        playlistTracks: List<Track> = storage.getCustomPlaylists().flatMap { it.tracks },
        followedArtists: List<FollowedArtist> = storage.getFollowedArtists(),
        quickPicks: List<Track> = emptyList(),
        top5DailyTracks: List<Track> = emptyList(),
        trendingTracks: List<Track> = emptyList(),
        forceRotate: Boolean = false
    ): String {
        val langMode = TasteProfileManager.detectUserLanguagePreference(
            storage = storage,
            stats = stats,
            likedTracks = likedTracks,
            playlistTracks = playlistTracks,
            followedArtists = followedArtists
        )
        val now = System.currentTimeMillis()
        val locked = storage.getLockedVybeFlowPoster()
        if (!forceRotate && locked != null &&
            isValidHeroArtwork(locked.url) &&
            locked.languageMode == langMode.name &&
            (now - locked.timestampMs) in 0L until VYBE_FLOW_POSTER_TTL_MS
        ) {
            return upgradeToHdHeroArtwork(locked.url)
        }

        fun filterArtworkTracks(list: List<Track>): List<Track> {
            return TrackUtils.deduplicateTracks(list).filter { track ->
                isValidHeroArtwork(track.artworkUrl) &&
                    !track.artist.contains("bts", ignoreCase = true) &&
                    !track.title.contains("bts", ignoreCase = true)
            }
        }

        val personalPool = filterArtworkTracks(likedTracks + stats.recentTracks + playlistTracks + quickPicks)
        val discoveryPool = filterArtworkTracks(top5DailyTracks + trendingTracks)

        fun filterByLang(pool: List<Track>, strict: Boolean): List<Track> {
            return when (langMode) {
                TasteProfileManager.UserLanguagePreference.ENGLISH_ONLY -> {
                    if (strict) {
                        pool.filter { TasteProfileManager.classifyTrackLanguage(storage, it) == "ENGLISH" }
                    } else {
                        pool.filter {
                            val tag = TasteProfileManager.classifyTrackLanguage(storage, it)
                            tag != "INDIAN" && tag != "FOREIGN"
                        }
                    }
                }
                TasteProfileManager.UserLanguagePreference.HINDI_INDIAN_ONLY -> {
                    if (strict) {
                        pool.filter { TasteProfileManager.classifyTrackLanguage(storage, it) == "INDIAN" }
                    } else {
                        pool.filter {
                            val tag = TasteProfileManager.classifyTrackLanguage(storage, it)
                            tag != "ENGLISH" && tag != "FOREIGN"
                        }
                    }
                }
                TasteProfileManager.UserLanguagePreference.MIXED -> {
                    pool.filter { TasteProfileManager.classifyTrackLanguage(storage, it) != "FOREIGN" }
                }
            }
        }

        val candidates = (
            filterByLang(personalPool, strict = true) +
                filterByLang(discoveryPool, strict = true) +
                filterByLang(personalPool, strict = false) +
                filterByLang(discoveryPool, strict = false)
            ).distinctBy { TrackUtils.normalizeTrackKey(it.title, it.artist) }

        if (candidates.isEmpty()) {
            return locked?.url?.takeIf { isValidHeroArtwork(it) }?.let { upgradeToHdHeroArtwork(it) } ?: ""
        }

        val recentIds = storage.getRecentVybeFlowPosterIds().toSet()
        val chosen = candidates.firstOrNull { track ->
            val hd = upgradeToHdHeroArtwork(track.artworkUrl)
            track.id !in recentIds && hd !in recentIds
        } ?: candidates.first()

        val hdUrl = upgradeToHdHeroArtwork(chosen.artworkUrl)
        storage.saveLockedVybeFlowPoster(
            url = hdUrl,
            trackId = chosen.id,
            languageMode = langMode.name,
            timestampMs = now
        )
        return hdUrl
    }

    /**
     * Selects a verified, taste- and language-matched Artist Spotlight hero at index 0,
     * rejecting unrelated non-Latin/foreign scripts (unless explicitly played/followed by the user)
     * and rotating smoothly every 6 hours or new calendar day without back-to-back repeats.
     */
    suspend fun selectRotatingSpotlightArtists(
        storage: LocalMusicStorage,
        musicRepository: MusicRepository,
        affinityArtists: List<String>,
        followedArtists: List<FollowedArtist>,
        recentAndLikedTracks: List<Track>,
        baseArtists: List<ArtistSummary>,
        forceRotate: Boolean = false
    ): List<ArtistSummary> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val explicitSet = (
            affinityArtists +
                followedArtists.map { it.name } +
                recentAndLikedTracks.map { TrackUtils.extractPrimaryArtist(it.artist) }
            )
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() }
            .toSet()

        val langMode = TasteProfileManager.detectUserLanguagePreference(
            storage = storage,
            likedTracks = recentAndLikedTracks,
            followedArtists = followedArtists
        )

        fun matchesLanguageAndScript(summary: ArtistSummary): Boolean {
            if (!ArtistRepository.isValidArtistImageUrl(summary.imageUrl)) return false
            if (!TasteProfileManager.isAllowedSpotlightScript(summary.name, explicitSet)) return false
            if (explicitSet.contains(summary.name.trim().lowercase())) return true
            val tag = TasteProfileManager.classifyArtistLanguage(summary.name, summary.genre)
            return when (langMode) {
                TasteProfileManager.UserLanguagePreference.ENGLISH_ONLY -> tag == "ENGLISH"
                TasteProfileManager.UserLanguagePreference.HINDI_INDIAN_ONLY -> tag == "INDIAN"
                TasteProfileManager.UserLanguagePreference.MIXED -> tag != "FOREIGN"
            }
        }

        val locked = storage.getLockedSpotlightState()
        val lockedSummary = locked.summary
        val lockedIsFresh = !forceRotate &&
            lockedSummary != null &&
            matchesLanguageAndScript(lockedSummary) &&
            (now - locked.updatedAtMs) in 0L until SPOTLIGHT_ROTATION_TTL_MS &&
            isSameCalendarDay(locked.updatedAtMs, now)

        val cleanBase = baseArtists.filter { matchesLanguageAndScript(it) }
        if (lockedIsFresh && lockedSummary != null) {
            return@withContext (listOf(lockedSummary) + cleanBase)
                .distinctBy { it.name.trim().lowercase() }
        }

        val candidateNames = LinkedHashSet<String>()
        affinityArtists.take(5).forEach { name ->
            if (TasteProfileManager.isAllowedSpotlightScript(name, explicitSet)) candidateNames.add(name.trim())
        }
        followedArtists.take(4).forEach { fa ->
            if (TasteProfileManager.isAllowedSpotlightScript(fa.name, explicitSet)) candidateNames.add(fa.name.trim())
        }
        affinityArtists.take(2).forEach { top ->
            ArtistRepository.getGenuineRelatedArtistNames(top).take(3).forEach { peer ->
                if (TasteProfileManager.isAllowedSpotlightScript(peer, explicitSet)) candidateNames.add(peer.trim())
            }
        }

        val resolvedPool = mutableListOf<ArtistSummary>()
        val seenKeys = HashSet<String>()

        fun addSummary(summary: ArtistSummary) {
            val k = summary.name.trim().lowercase()
            if (k.isBlank() || seenKeys.contains(k)) return
            if (!matchesLanguageAndScript(summary)) return
            seenKeys.add(k)
            resolvedPool.add(summary)
        }

        for (name in candidateNames) {
            if (resolvedPool.size >= 8) break
            val cachedMatch = cleanBase.firstOrNull { it.name.equals(name, ignoreCase = true) }
                ?: ArtistRepository.findVerifiedSummary(name)
                ?: ArtistRepository.searchArtists(name).firstOrNull {
                    ArtistRepository.isValidArtistImageUrl(it.imageUrl) &&
                        TasteProfileManager.isAllowedSpotlightScript(it.name, explicitSet)
                }?.let {
                    ArtistSummary(
                        name = it.name,
                        imageUrl = it.imageUrl,
                        genre = "Artist",
                        topTrackTitle = ""
                    )
                }
            if (cachedMatch != null) addSummary(cachedMatch)
        }

        cleanBase.forEach { addSummary(it) }
        ArtistRepository.verifiedCatalog.forEach { addSummary(it) }

        if (resolvedPool.isEmpty()) {
            return@withContext baseArtists.filter { TasteProfileManager.isAllowedSpotlightScript(it.name, explicitSet) }
        }

        val lastKey = locked.lastArtistName.trim().lowercase()
        val recentSet = locked.recentHistory.toSet()
        val picked = resolvedPool.firstOrNull {
            val k = it.name.trim().lowercase()
            k != lastKey && !recentSet.contains(k)
        } ?: resolvedPool.firstOrNull {
            it.name.trim().lowercase() != lastKey
        } ?: resolvedPool.first()

        var enriched = picked
        if (enriched.topTrackTitle.isBlank() || enriched.topTrackTitle.equals("Popular Hits", ignoreCase = true)) {
            val topTrack = try {
                musicRepository.getArtistTracks(enriched.name).getOrNull()?.firstOrNull()
            } catch (_: Exception) {
                null
            }
            if (topTrack != null) {
                enriched = enriched.copy(
                    topTrackTitle = topTrack.title,
                    topTrackArtworkUrl = topTrack.artworkUrl.takeIf { it.isNotBlank() }
                )
            } else if (enriched.topTrackTitle.isBlank()) {
                enriched = enriched.copy(topTrackTitle = "Popular Hits")
            }
        }

        storage.saveLockedSpotlightArtist(enriched)
        return@withContext (listOf(enriched) + resolvedPool.filterNot {
            it.name.equals(enriched.name, ignoreCase = true)
        }).distinctBy { it.name.trim().lowercase() }
    }
}
