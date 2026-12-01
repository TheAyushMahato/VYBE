package com.vybe.music.data

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.vybe.music.model.ArtistSeed
import com.vybe.music.model.ArtistSummary
import com.vybe.music.model.CustomPlaylist
import com.vybe.music.model.Track
import com.vybe.music.data.repository.ArtistRepository
import java.io.File

data class PlaybackStats(
    val totalScrobbles: Int = 0,
    val totalPlayTimeMs: Long = 0L,
    val uniqueTrackIds: Set<String> = emptySet(),
    val uniqueArtists: Set<String> = emptySet(),
    val uniqueAlbums: Set<String> = emptySet(),
    val recentTracks: List<Track> = emptyList(),
    val trackPlayCounts: Map<String, Int> = emptyMap(),
    val trackLastPlayed: Map<String, Long> = emptyMap()
) {
    val uniqueTrackCount: Int
        get() {
            val tracksCount = recentTracks.distinctBy { normalizedKey(it) }.size
            return if (tracksCount > 0) tracksCount else uniqueTrackIds.size
        }

    val uniqueArtistCount: Int
        get() {
            val artists = recentTracks.mapNotNull { cleanArtist(it.artist) }.distinct()
            return if (artists.isNotEmpty()) artists.size else uniqueArtists.mapNotNull { cleanArtist(it) }.distinct().size
        }

    val uniqueAlbumCount: Int
        get() {
            val albums = recentTracks.mapNotNull { cleanAlbum(it.album, it.title) }.distinct()
            return if (albums.isNotEmpty()) albums.size else uniqueAlbums.mapNotNull { cleanAlbum(it) }.distinct().size
        }

    val effectiveTotalScrobbles: Int
        get() {
            val sumCounts = recentTracks.distinctBy { normalizedKey(it) }.sumOf { getPlayCount(it) }
            return if (sumCounts > 0) sumCounts else totalScrobbles
        }

    fun getPlayCount(track: Track): Int {
        val normKey = normalizedKey(track)
        val legacyKey = "${track.title.trim().lowercase()}_${track.artist.trim().lowercase()}"
        return trackPlayCounts[track.id]
            ?: trackPlayCounts[normKey]
            ?: trackPlayCounts[legacyKey]
            ?: track.playCount.coerceAtLeast(1)
    }

    companion object {
        fun cleanArtist(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val trimmed = raw.trim()
            val lower = trimmed.lowercase()
            if (lower in setOf("unknown", "unknown artist", "-", "&", "various artists", "various", "n/a", "null", "none")) {
                return null
            }
            return trimmed
        }

        fun cleanAlbum(rawAlbum: String?, trackTitle: String? = null): String? {
            if (rawAlbum.isNullOrBlank()) return null
            val trimmed = rawAlbum.trim()
            val lower = trimmed.lowercase()
            if (lower in setOf("unknown", "unknown album", "-", "&", "n/a", "null", "none", "single", "ep", "unreleased")) {
                return null
            }
            return trimmed
        }

        fun normalizedKey(track: Track): String {
            val cleanArtistName = cleanArtist(track.artist) ?: track.artist.trim()
            return "${track.title.trim().lowercase()}|${cleanArtistName.lowercase()}"
        }
    }
}

class LocalMusicStorage(
    private val context: Context,
    initialUserId: String = UserSessionManager.currentUserId
) {
    var userId: String = initialUserId
        private set

    init {
        UserSessionManager.migrateLegacyPrefsIfNeeded(context, userId)
        cleanGhostScrobblesIfNeeded()
    }

    fun switchUser(newUserId: String) {
        val previousUserId = this.userId
        this.userId = newUserId
        UserSessionManager.migrateLegacyPrefsIfNeeded(context, newUserId)
        cleanGhostScrobblesIfNeeded()
        if (previousUserId != newUserId) {
            clearHomeRecommendationCaches()
        }
    }

    fun clearHomeRecommendationCaches() {
        prefs.edit()
            .remove("smart_taste_profile_v1")
            .remove("smart_taste_profile_v2")
            .remove("home_smart_recs_v1")
            .remove("home_smart_recs_v2")
            .remove("home_smart_recs_v3")
            .remove("quick_picks_cache_v2")
            .remove("quick_picks_cache_v2_ts")
            .remove("quick_picks_cache_v3")
            .remove("quick_picks_cache_v3_ts")
            .remove("fresh_finds_cache_v2")
            .remove("fresh_finds_cache_v2_ts")
            .remove("fresh_finds_cache_v3")
            .remove("fresh_finds_cache_v3_ts")
            .remove("cached_spotlight_artists")
            .remove("cached_spotlight_artists_ts")
            .remove("spotlight_artists_timestamp")
            .remove("spotlight_last_artist_name")
            .remove("spotlight_last_artist_summary_json")
            .remove("spotlight_updated_at_ms")
            .remove("spotlight_recent_history")
            .remove("vybe_flow_poster_url")
            .remove("vybe_flow_poster_track_id")
            .remove("vybe_flow_poster_language_mode")
            .remove("vybe_flow_poster_timestamp_ms")
            .remove("vybe_flow_recent_poster_ids")
            .apply()
    }

    private val prefs: SharedPreferences
        get() = context.getSharedPreferences(
            UserSessionManager.getUserPrefsName("vybe_local_storage", userId),
            Context.MODE_PRIVATE
        )
    private val gson = Gson()

    // ── Downloads ──
    fun getDownloadedTracks(): List<Track> {
        val json = prefs.getString("downloaded_tracks", null) ?: return emptyList()
        return try {
            val type = object : TypeToken<List<Track>>() {}.type
            gson.fromJson(json, type) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveDownloadedTracks(tracks: List<Track>) {
        val json = gson.toJson(tracks)
        prefs.edit().putString("downloaded_tracks", json).apply()
    }

    fun addDownloadedTrack(track: Track) {
        val current = getDownloadedTracks().filter { it.id != track.id }
        saveDownloadedTracks(listOf(track) + current)
    }

    fun removeDownloadedTrack(trackId: String) {
        val current = getDownloadedTracks().filter { it.id != trackId }
        saveDownloadedTracks(current)
    }

    fun isTrackDownloaded(trackId: String): Boolean {
        val file = getDownloadedFileForTrack(trackId)
        return file != null && file.exists() && file.length() > 0
    }

    fun getDownloadedFileForTrack(trackId: String): File? {
        val dir = UserSessionManager.getUserDownloadsDir(context, userId)
        val file = File(dir, "${trackId}.m4a")
        return if (file.exists() && file.length() > 0) file else null
    }

    // ── Favorites & Liked Songs ──
    fun getFavoriteTrackIds(): Set<String> {
        return prefs.getStringSet("favorite_track_ids", emptySet()) ?: emptySet()
    }

    fun saveFavoriteTrackIds(ids: Set<String>) {
        prefs.edit().putStringSet("favorite_track_ids", ids).apply()
    }

    fun getLikedTracks(): List<Track> {
        val json = prefs.getString("liked_tracks_full_v1", null) ?: return emptyList()
        return try {
            val type = object : TypeToken<List<Track>>() {}.type
            gson.fromJson(json, type) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveLikedTracks(tracks: List<Track>) {
        val json = gson.toJson(tracks)
        prefs.edit().putString("liked_tracks_full_v1", json).commit()
    }

    fun addLikedTrack(track: Track) {
        val current = getLikedTracks().filter { it.id != track.id }
        saveLikedTracks(listOf(track) + current)
    }

    fun removeLikedTrack(trackId: String) {
        val current = getLikedTracks().filter { it.id != trackId }
        saveLikedTracks(current)
    }

    fun updateTrackArtwork(trackId: String, newArtworkUrl: String) {
        updateTrackArtworkEverywhere(trackId, newArtworkUrl)
    }

    fun updateTrackArtworkEverywhere(trackId: String, newArtworkUrl: String) {
        if (trackId.isBlank() || newArtworkUrl.isBlank()) return
        // 1. Downloaded tracks
        val downloaded = getDownloadedTracks().map { if (it.id == trackId) it.copy(artworkUrl = newArtworkUrl) else it }
        saveDownloadedTracks(downloaded)
        // 2. Liked tracks
        val liked = getLikedTracks().map { if (it.id == trackId) it.copy(artworkUrl = newArtworkUrl) else it }
        saveLikedTracks(liked)
        // 3. Custom playlists
        val playlists = getCustomPlaylists()
        var playlistsModified = false
        val updatedPlaylists = playlists.map { pl ->
            val updatedTracks = pl.tracks.map { tr ->
                if (tr.id == trackId) {
                    playlistsModified = true
                    tr.copy(artworkUrl = newArtworkUrl)
                } else tr
            }
            if (updatedTracks != pl.tracks) pl.copy(tracks = updatedTracks) else pl
        }
        if (playlistsModified) {
            saveCustomPlaylists(updatedPlaylists)
        }
        // 4. Playback stats recent tracks
        val stats = getPlaybackStats()
        val updatedRecent = stats.recentTracks.map { if (it.id == trackId) it.copy(artworkUrl = newArtworkUrl) else it }
        if (updatedRecent != stats.recentTracks) {
            savePlaybackStats(stats.copy(recentTracks = updatedRecent))
        }
    }

    // ── Date-Keyed Global Top 5 Daily Cache ──
    fun getCachedGlobalTop5(dateKey: String): List<Track>? {
        val json = prefs.getString("global_top5_v3_$dateKey", null) ?: return null
        return try {
            val type = object : TypeToken<List<Track>>() {}.type
            gson.fromJson(json, type)
        } catch (e: Exception) {
            null
        }
    }

    fun saveCachedGlobalTop5(dateKey: String, tracks: List<Track>) {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith("global_top5") && it != "global_top5_v3_$dateKey" }.forEach {
            editor.remove(it)
        }
        val json = gson.toJson(tracks)
        editor.putString("global_top5_v3_$dateKey", json).apply()
    }

    fun clearStaleGlobalTop5Cache(todayDateKey: String) {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith("global_top5") && it != "global_top5_v3_$todayDateKey" }.forEach {
            editor.remove(it)
        }
        editor.apply()
    }

    // ── Playlists ──
    fun getCustomPlaylists(): List<CustomPlaylist> {
        val json = prefs.getString("custom_playlists", null) ?: return emptyList()
        return try {
            val type = object : TypeToken<List<CustomPlaylist>>() {}.type
            gson.fromJson(json, type) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveCustomPlaylists(playlists: List<CustomPlaylist>) {
        val json = gson.toJson(playlists)
        prefs.edit().putString("custom_playlists", json).apply()
    }

    fun removeTrackFromPlaylist(playlistId: String, trackId: String): Boolean {
        val playlists = getCustomPlaylists()
        val target = playlists.find { it.id == playlistId } ?: return false
        val updatedTracks = target.tracks.filter { it.id != trackId }
        val updated = playlists.map { pl ->
            if (pl.id == playlistId) pl.copy(tracks = updatedTracks) else pl
        }
        saveCustomPlaylists(updated)
        return true
    }

    // ── Followed Artists ──
    fun getFollowedArtists(): List<com.vybe.music.model.FollowedArtist> {
        val json = prefs.getString("followed_artists", null) ?: return emptyList()
        return try {
            val type = object : TypeToken<List<com.vybe.music.model.FollowedArtist>>() {}.type
            gson.fromJson(json, type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveFollowedArtists(artists: List<com.vybe.music.model.FollowedArtist>) {
        prefs.edit().putString("followed_artists", gson.toJson(artists)).apply()
    }

    // ── Per-Track Genre Cache & Smart Taste Profile ──
    fun getGenreCacheMap(): Map<String, String> {
        val json = prefs.getString("track_genre_cache_v1", null) ?: return emptyMap()
        return try {
            val type = object : TypeToken<Map<String, String>>() {}.type
            gson.fromJson<Map<String, String>>(json, type) ?: emptyMap()
        } catch (_: Exception) {
            emptyMap()
        }
    }

    fun saveGenreCacheMap(cache: Map<String, String>) {
        // Cap at 500 entries to keep SharedPreferences lightweight
        val trimmed = if (cache.size > 500) cache.entries.toList().takeLast(500).associate { it.key to it.value } else cache
        prefs.edit().putString("track_genre_cache_v1", gson.toJson(trimmed)).apply()
    }

    fun getSmartTasteProfileJson(): String? = prefs.getString("smart_taste_profile_v2", null)

    fun saveSmartTasteProfileJson(json: String) {
        prefs.edit()
            .remove("smart_taste_profile_v1")
            .putString("smart_taste_profile_v2", json)
            .apply()
    }

    fun getCachedHomeSmartRecsJson(): String? = prefs.getString("home_smart_recs_v3", null)

    fun saveCachedHomeSmartRecsJson(json: String) {
        prefs.edit()
            .remove("home_smart_recs_v1")
            .remove("home_smart_recs_v2")
            .putString("home_smart_recs_v3", json)
            .apply()
    }

    fun getCachedQuickPicksV2(): List<Track>? {
        val ts = prefs.getLong("quick_picks_cache_v3_ts", 0L)
        if (System.currentTimeMillis() - ts > 4L * 3600L * 1000L) return null
        val json = prefs.getString("quick_picks_cache_v3", null) ?: return null
        return try {
            val type = object : TypeToken<List<Track>>() {}.type
            gson.fromJson<List<Track>>(json, type)?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    fun saveCachedQuickPicksV2(tracks: List<Track>) {
        if (tracks.isEmpty()) {
            prefs.edit()
                .remove("quick_picks_cache_v2")
                .remove("quick_picks_cache_v2_ts")
                .remove("quick_picks_cache_v3")
                .remove("quick_picks_cache_v3_ts")
                .apply()
            return
        }
        prefs.edit()
            .remove("quick_picks_cache_v2")
            .remove("quick_picks_cache_v2_ts")
            .putString("quick_picks_cache_v3", gson.toJson(tracks))
            .putLong("quick_picks_cache_v3_ts", System.currentTimeMillis())
            .apply()
    }

    fun getCachedFreshFindsV2(): List<Track>? {
        val ts = prefs.getLong("fresh_finds_cache_v3_ts", 0L)
        if (System.currentTimeMillis() - ts > 4L * 3600L * 1000L) return null
        val json = prefs.getString("fresh_finds_cache_v3", null) ?: return null
        return try {
            val type = object : TypeToken<List<Track>>() {}.type
            gson.fromJson<List<Track>>(json, type)?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    fun saveCachedFreshFindsV2(tracks: List<Track>) {
        if (tracks.isEmpty()) {
            prefs.edit()
                .remove("fresh_finds_cache_v2")
                .remove("fresh_finds_cache_v2_ts")
                .remove("fresh_finds_cache_v3")
                .remove("fresh_finds_cache_v3_ts")
                .apply()
            return
        }
        prefs.edit()
            .remove("fresh_finds_cache_v2")
            .remove("fresh_finds_cache_v2_ts")
            .putString("fresh_finds_cache_v3", gson.toJson(tracks))
            .putLong("fresh_finds_cache_v3_ts", System.currentTimeMillis())
            .apply()
    }

    // ── Synced Playlists ──
    fun getActiveSyncedPair(): Pair<String, String>? {
        val a = prefs.getString("active_synced_playlist_a", null)
        val b = prefs.getString("active_synced_playlist_b", null)
        return if (!a.isNullOrBlank() && !b.isNullOrBlank()) Pair(a, b) else null
    }

    fun saveActiveSyncedPair(pair: Pair<String, String>?) {
        if (pair != null) {
            prefs.edit()
                .putString("active_synced_playlist_a", pair.first)
                .putString("active_synced_playlist_b", pair.second)
                .apply()
        } else {
            prefs.edit()
                .remove("active_synced_playlist_a")
                .remove("active_synced_playlist_b")
                .apply()
        }
    }

    // ── Playback Stats ──
    fun getPlaybackStats(): PlaybackStats {
        val json = prefs.getString("playback_stats", null) ?: return PlaybackStats()
        return try {
            val parsed = gson.fromJson(json, PlaybackStats::class.java) ?: PlaybackStats()
            val playCounts = (parsed.trackPlayCounts ?: emptyMap()).toMutableMap()
            val lastPlayed = (parsed.trackLastPlayed ?: emptyMap()).toMutableMap()
            val mappedRecent = (parsed.recentTracks ?: emptyList()).map { track ->
                val count = playCounts[track.id]
                    ?: playCounts[PlaybackStats.normalizedKey(track)]
                    ?: track.playCount.coerceAtLeast(1)
                playCounts[track.id] = count
                track.copy(playCount = count)
            }
            parsed.copy(
                uniqueTrackIds = parsed.uniqueTrackIds ?: emptySet(),
                uniqueArtists = parsed.uniqueArtists ?: emptySet(),
                uniqueAlbums = parsed.uniqueAlbums ?: emptySet(),
                recentTracks = mappedRecent,
                trackPlayCounts = playCounts,
                trackLastPlayed = lastPlayed
            )
        } catch (e: Exception) {
            PlaybackStats()
        }
    }

    fun savePlaybackStats(stats: PlaybackStats) {
        val json = gson.toJson(stats)
        prefs.edit().putString("playback_stats", json).apply()
    }

    /**
     * Increments total listening time based on actual elapsed playback milliseconds.
     */
    @Synchronized
    fun addListeningTime(deltaMs: Long): PlaybackStats {
        if (deltaMs <= 0) return getPlaybackStats()
        val current = getPlaybackStats()
        val updated = current.copy(
            totalPlayTimeMs = current.totalPlayTimeMs + deltaMs
        )
        savePlaybackStats(updated)
        return updated
    }

    /**
     * Records a track play: increments cumulative playCount by +1, updates lastPlayedTimestamp,
     * bumps to top of recent tracks list, and increments total scrobbles.
     */
    @Synchronized
    fun recordTrackPlay(track: Track): PlaybackStats {
        val current = getPlaybackStats()
        val normKey = PlaybackStats.normalizedKey(track)
        val legacyKey = "${track.title.trim().lowercase()}_${track.artist.trim().lowercase()}"
        val currentCount = current.trackPlayCounts[track.id]
            ?: current.trackPlayCounts[normKey]
            ?: current.trackPlayCounts[legacyKey]
            ?: current.recentTracks.find { it.id == track.id || PlaybackStats.normalizedKey(it) == normKey }?.playCount
            ?: 0
        val newCount = currentCount + 1
        val now = System.currentTimeMillis()

        val updatedPlayCounts = (current.trackPlayCounts ?: emptyMap()).toMutableMap()
        updatedPlayCounts[track.id] = newCount
        updatedPlayCounts[normKey] = newCount

        val updatedLastPlayed = (current.trackLastPlayed ?: emptyMap()).toMutableMap()
        updatedLastPlayed[track.id] = now
        updatedLastPlayed[normKey] = now

        val updatedTrack = track.copy(playCount = newCount, lastPlayedTimestamp = now)

        // Deduplicate recent tracks: remove previous occurrence, then prepend at top
        val filteredRecent = (current.recentTracks ?: emptyList()).filter {
            it.id != track.id && PlaybackStats.normalizedKey(it) != normKey
        }
        val newRecent = (listOf(updatedTrack) + filteredRecent).take(2000)

        val cleanTrackIds = newRecent.map { it.id }.toSet()
        val cleanArtists = newRecent.mapNotNull { PlaybackStats.cleanArtist(it.artist) }.toSet()
        val cleanAlbums = newRecent.mapNotNull { PlaybackStats.cleanAlbum(it.album, it.title) }.toSet()
        val totalScrobbles = newRecent.sumOf {
            updatedPlayCounts[it.id] ?: updatedPlayCounts[PlaybackStats.normalizedKey(it)] ?: it.playCount.coerceAtLeast(1)
        }

        val updated = current.copy(
            totalScrobbles = totalScrobbles,
            uniqueTrackIds = cleanTrackIds,
            uniqueArtists = cleanArtists,
            uniqueAlbums = cleanAlbums,
            recentTracks = newRecent,
            trackPlayCounts = updatedPlayCounts,
            trackLastPlayed = updatedLastPlayed
        )
        savePlaybackStats(updated)
        return updated
    }

    // Backward-compatible alias
    @Synchronized
    fun recordScrobble(track: Track): PlaybackStats {
        return recordTrackPlay(track)
    }

    @Synchronized
    fun removeTrackFromHistory(track: Track): PlaybackStats {
        val current = getPlaybackStats()
        val targetNorm = PlaybackStats.normalizedKey(track)
        val legacyKey = "${track.title.trim().lowercase()}_${track.artist.trim().lowercase()}"

        val remainingRecent = (current.recentTracks ?: emptyList()).filterNot {
            it.id == track.id || PlaybackStats.normalizedKey(it) == targetNorm
        }
        val updatedPlayCounts = (current.trackPlayCounts ?: emptyMap()).toMutableMap().apply {
            remove(track.id)
            remove(targetNorm)
            remove(legacyKey)
        }
        val updatedLastPlayed = (current.trackLastPlayed ?: emptyMap()).toMutableMap().apply {
            remove(track.id)
            remove(targetNorm)
            remove(legacyKey)
        }

        val cleanTrackIds = remainingRecent.map { it.id }.toSet()
        val cleanArtists = remainingRecent.mapNotNull { PlaybackStats.cleanArtist(it.artist) }.toSet()
        val cleanAlbums = remainingRecent.mapNotNull { PlaybackStats.cleanAlbum(it.album, it.title) }.toSet()
        val totalScrobbles = remainingRecent.sumOf {
            updatedPlayCounts[it.id] ?: updatedPlayCounts[PlaybackStats.normalizedKey(it)] ?: it.playCount.coerceAtLeast(1)
        }

        val updated = current.copy(
            totalScrobbles = totalScrobbles,
            uniqueTrackIds = cleanTrackIds,
            uniqueArtists = cleanArtists,
            uniqueAlbums = cleanAlbums,
            recentTracks = remainingRecent,
            trackPlayCounts = updatedPlayCounts,
            trackLastPlayed = updatedLastPlayed
        )
        savePlaybackStats(updated)
        return updated
    }

    @Synchronized
    fun resetListeningStatistics(): PlaybackStats {
        val empty = PlaybackStats()
        savePlaybackStats(empty)
        return empty
    }

    /**
     * One-time startup migration to clean up inflated / ghost / unplayed scrobbles and sync
     * uniqueTrackIds, uniqueArtists, uniqueAlbums, and totalScrobbles with actual deduplicated recent tracks.
     */
    private fun cleanGhostScrobblesIfNeeded() {
        if (prefs.getBoolean("stats_cleaned_v5", false)) return
        try {
            val current = getPlaybackStats()
            val existingRecent = current.recentTracks ?: emptyList()
            if (existingRecent.isEmpty() && current.totalScrobbles == 0) {
                prefs.edit().putBoolean("stats_cleaned_v4", true).putBoolean("stats_cleaned_v5", true).apply()
                return
            }

            // Deduplicate tracks by normalized key and scrub known placeholder/unplayed artifacts
            val seenKeys = mutableSetOf<String>()
            val cleanedRecent = mutableListOf<Track>()
            val playCounts = (current.trackPlayCounts ?: emptyMap()).toMutableMap()
            val lastPlayed = (current.trackLastPlayed ?: emptyMap()).toMutableMap()

            for (track in existingRecent) {
                val trimmedTitle = track.title.trim()
                if (trimmedTitle.isBlank() || trimmedTitle.equals("I'm old but I ain't dead", ignoreCase = true)) {
                    continue
                }
                val key = PlaybackStats.normalizedKey(track)
                val legacyKey = "${trimmedTitle.lowercase()}_${track.artist.trim().lowercase()}"
                val recordedCount = playCounts[track.id]
                    ?: playCounts[key]
                    ?: playCounts[legacyKey]
                    ?: track.playCount
                if (recordedCount <= 0) continue

                if (seenKeys.add(key)) {
                    val safeCount = recordedCount.coerceIn(1, 150)
                    playCounts[track.id] = safeCount
                    playCounts[key] = safeCount
                    val ts = track.lastPlayedTimestamp.takeIf { it > 0L }
                        ?: lastPlayed[track.id]
                        ?: lastPlayed[key]
                        ?: System.currentTimeMillis()
                    lastPlayed[track.id] = ts
                    lastPlayed[key] = ts
                    cleanedRecent.add(track.copy(playCount = safeCount, lastPlayedTimestamp = ts))
                }
            }

            val cleanTrackIds = cleanedRecent.map { it.id }.toSet()
            val cleanArtists = cleanedRecent.mapNotNull { PlaybackStats.cleanArtist(it.artist) }.toSet()
            val cleanAlbums = cleanedRecent.mapNotNull { PlaybackStats.cleanAlbum(it.album, it.title) }.toSet()
            val totalScrobbles = cleanedRecent.sumOf { it.playCount }

            val cleanedStats = current.copy(
                totalScrobbles = totalScrobbles,
                uniqueTrackIds = cleanTrackIds,
                uniqueArtists = cleanArtists,
                uniqueAlbums = cleanAlbums,
                recentTracks = cleanedRecent,
                trackPlayCounts = playCounts,
                trackLastPlayed = lastPlayed
            )
            savePlaybackStats(cleanedStats)
            prefs.edit().putBoolean("stats_cleaned_v4", true).putBoolean("stats_cleaned_v5", true).apply()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // ── User Profile Display Name & Auth Cache ──
    fun getDisplayName(): String {
        return prefs.getString("user_display_name", "Ayush Mahato") ?: "Ayush Mahato"
    }

    fun saveDisplayName(name: String) {
        prefs.edit().putString("user_display_name", name.trim()).apply()
    }

    fun getCachedPhotoUrl(): String? = prefs.getString("user_photo_url", null)
    fun saveCachedPhotoUrl(url: String?) = prefs.edit().putString("user_photo_url", url).apply()

    fun getCachedEmail(): String? = prefs.getString("user_email", null)
    fun saveCachedEmail(email: String?) = prefs.edit().putString("user_email", email).apply()

    fun getLastSyncedTime(): Long = prefs.getLong("last_synced_time", 0L)
    fun saveLastSyncedTime(time: Long) = prefs.edit().putLong("last_synced_time", time).apply()

    // ── Streaming Audio Quality ──
    fun getStreamingQuality(): com.vybe.music.model.AudioQuality {
        val name = prefs.getString("streaming_audio_quality", com.vybe.music.model.AudioQuality.MAX.name)
        return try {
            com.vybe.music.model.AudioQuality.valueOf(name ?: com.vybe.music.model.AudioQuality.MAX.name)
        } catch (e: Exception) {
            com.vybe.music.model.AudioQuality.MAX
        }
    }

    fun saveStreamingQuality(quality: com.vybe.music.model.AudioQuality) {
        prefs.edit().putString("streaming_audio_quality", quality.name).apply()
    }

    // ── Recent Searches ──
    fun getRecentSearches(): List<String> {
        val json = prefs.getString("recent_searches", null) ?: return emptyList()
        return try {
            val type = object : TypeToken<List<String>>() {}.type
            val raw: List<String> = gson.fromJson(json, type) ?: emptyList()
            val deduped = raw.map { it.trim() }
                .filter { it.length >= 2 }
                .distinctBy { it.lowercase() }

            if (!prefs.getBoolean("cleaned_partial_recent_searches_v1", false)) {
                val cleaned = deduped.filterNot { candidate ->
                    deduped.any { other ->
                        other.length > candidate.length &&
                            other.startsWith(candidate, ignoreCase = true)
                    }
                }
                prefs.edit()
                    .putString("recent_searches", gson.toJson(cleaned))
                    .putBoolean("cleaned_partial_recent_searches_v1", true)
                    .apply()
                cleaned
            } else {
                deduped
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun addRecentSearch(query: String) {
        val trimmed = query.trim()
        if (trimmed.isBlank() || trimmed.length < 2) return
        val current = getRecentSearches()
            .filter { !it.equals(trimmed, ignoreCase = true) }
        val updated = (listOf(trimmed) + current)
            .distinctBy { it.lowercase() }
            .take(20)
        prefs.edit().putString("recent_searches", gson.toJson(updated)).apply()
    }

    fun removeRecentSearch(query: String) {
        val trimmed = query.trim()
        val current = getRecentSearches().filter { !it.equals(trimmed, ignoreCase = true) }
        prefs.edit().putString("recent_searches", gson.toJson(current)).apply()
    }

    fun clearRecentSearches() {
        prefs.edit().remove("recent_searches").apply()
    }

    // ── Live Trending Cache (6-12 hours expiration) ──
    fun getCachedTrendingTracks(): List<Track>? {
        val timestamp = prefs.getLong("trending_cache_timestamp", 0L)
        val now = System.currentTimeMillis()
        if (now - timestamp > 8 * 3600 * 1000L) {
            return null
        }
        val json = prefs.getString("cached_trending_tracks", null) ?: return null
        return try {
            val type = object : TypeToken<List<Track>>() {}.type
            gson.fromJson(json, type)
        } catch (e: Exception) {
            null
        }
    }

    fun saveCachedTrendingTracks(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val json = gson.toJson(tracks)
        prefs.edit()
            .putString("cached_trending_tracks", json)
            .putLong("trending_cache_timestamp", System.currentTimeMillis())
            .apply()
    }

    // ── Dedicated 24-Hour Top 5 Global Trending Artists Cache ──
    fun getCachedSpotlightArtists(): List<ArtistSummary>? {
        val timestamp = prefs.getLong("spotlight_artists_timestamp", 0L)
        val now = System.currentTimeMillis()
        val age = now - timestamp
        // 24-hour TTL: 24 * 60 * 60 * 1000L
        if (age > 24 * 3600 * 1000L || age < 0L) {
            return null
        }
        val json = prefs.getString("cached_spotlight_artists", null) ?: return null
        return try {
            val type = object : TypeToken<List<ArtistSummary>>() {}.type
            val list = gson.fromJson<List<ArtistSummary>>(json, type)
            val clean = list?.filter {
                ArtistRepository.isValidArtistImageUrl(it.imageUrl) &&
                    TasteProfileManager.isAllowedSpotlightScript(it.name)
            }
            if (!clean.isNullOrEmpty() && clean.size >= 5) {
                clean
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    fun saveCachedSpotlightArtists(artists: List<ArtistSummary>) {
        if (artists.isEmpty()) return
        val json = gson.toJson(artists)
        prefs.edit()
            .putString("cached_spotlight_artists", json)
            .putLong("spotlight_artists_timestamp", System.currentTimeMillis())
            .apply()
    }

    data class LockedSpotlightState(
        val summary: ArtistSummary? = null,
        val lastArtistName: String = "",
        val updatedAtMs: Long = 0L,
        val recentHistory: List<String> = emptyList()
    )

    fun getLockedSpotlightState(): LockedSpotlightState {
        val lastArtist = prefs.getString("spotlight_last_artist_name", "")?.trim().orEmpty()
        val updatedAt = prefs.getLong("spotlight_updated_at_ms", 0L)
        val json = prefs.getString("spotlight_last_artist_summary_json", null)
        val summary = try {
            if (!json.isNullOrBlank()) gson.fromJson(json, ArtistSummary::class.java) else null
        } catch (_: Exception) {
            null
        }
        val history = prefs.getString("spotlight_recent_history", "")
            ?.split("|")
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?: emptyList()
        return LockedSpotlightState(
            summary = summary,
            lastArtistName = lastArtist,
            updatedAtMs = updatedAt,
            recentHistory = history
        )
    }

    fun saveLockedSpotlightArtist(summary: ArtistSummary) {
        val prevHistory = prefs.getString("spotlight_recent_history", "")
            ?.split("|")
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?: emptyList()
        val lowerName = summary.name.trim().lowercase()
        val nextHistory = (listOf(lowerName) + prevHistory.filterNot { it == lowerName })
            .take(5)
            .joinToString("|")
        prefs.edit()
            .putString("spotlight_last_artist_name", summary.name)
            .putString("spotlight_last_artist_summary_json", gson.toJson(summary))
            .putLong("spotlight_updated_at_ms", System.currentTimeMillis())
            .putString("spotlight_recent_history", nextHistory)
            .apply()
    }

    data class LockedVybeFlowPoster(
        val url: String,
        val trackId: String,
        val languageMode: String,
        val timestampMs: Long
    )

    fun getLockedVybeFlowPoster(): LockedVybeFlowPoster? {
        val url = prefs.getString("vybe_flow_poster_url", null)?.trim().orEmpty()
        if (url.isBlank()) return null
        val trackId = prefs.getString("vybe_flow_poster_track_id", "")?.trim().orEmpty()
        val mode = prefs.getString("vybe_flow_poster_language_mode", "")?.trim().orEmpty()
        val ts = prefs.getLong("vybe_flow_poster_timestamp_ms", 0L)
        return LockedVybeFlowPoster(url = url, trackId = trackId, languageMode = mode, timestampMs = ts)
    }

    fun saveLockedVybeFlowPoster(
        url: String,
        trackId: String,
        languageMode: String,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        val recent = getRecentVybeFlowPosterIds()
        val key = trackId.ifBlank { url }
        val updatedRecent = (listOf(key) + recent.filterNot { it == key }).take(6).joinToString("|")
        prefs.edit()
            .putString("vybe_flow_poster_url", url)
            .putString("vybe_flow_poster_track_id", trackId)
            .putString("vybe_flow_poster_language_mode", languageMode)
            .putLong("vybe_flow_poster_timestamp_ms", timestampMs)
            .putString("vybe_flow_recent_poster_ids", updatedRecent)
            .apply()
    }

    fun getRecentVybeFlowPosterIds(): List<String> {
        return prefs.getString("vybe_flow_recent_poster_ids", "")
            ?.split("|")
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?: emptyList()
    }

    // ── Personalized Onboarding Taste Preferences ──
    fun hasCompletedOnboarding(): Boolean {
        return prefs.getBoolean("has_completed_onboarding", false)
    }

    fun setCompletedOnboarding(completed: Boolean) {
        prefs.edit().putBoolean("has_completed_onboarding", completed).apply()
    }

    fun getSelectedLanguages(): Set<String> {
        return prefs.getStringSet("selected_languages", emptySet()) ?: emptySet()
    }

    fun getSelectedGenres(): Set<String> {
        return prefs.getStringSet("selected_genres", emptySet()) ?: emptySet()
    }

    fun getSelectedArtists(): Set<String> {
        return prefs.getStringSet("selected_artists", emptySet()) ?: emptySet()
    }

    fun getSelectedArtistSeeds(): List<ArtistSeed> {
        val json = prefs.getString("selected_artist_seeds_json", null) ?: return emptyList()
        return try {
            val type = object : TypeToken<List<ArtistSeed>>() {}.type
            val rawSeeds: List<ArtistSeed> = gson.fromJson(json, type) ?: emptyList()
            var changed = false
            val cleanedSeeds = rawSeeds.map { seed ->
                if (!ArtistRepository.isValidArtistImageUrl(seed.imageUrl)) {
                    changed = true
                    val verified = ArtistRepository.findVerifiedSummary(seed.name)?.imageUrl
                    val fallback = if (ArtistRepository.isValidArtistImageUrl(verified)) verified!! else ""
                    seed.copy(imageUrl = fallback)
                } else seed
            }
            if (changed) {
                prefs.edit().putString("selected_artist_seeds_json", gson.toJson(cleanedSeeds)).apply()
            }
            cleanedSeeds
        } catch (_: Exception) { emptyList() }
    }

    /**
     * Purges any previously cached invalid/placeholder artist image URLs from local storage
     * so broken silhouettes are replaced immediately on launch.
     */
    fun purgeInvalidArtistCaches() {
        val json = prefs.getString("selected_artist_seeds_json", null) ?: return
        try {
            val type = object : TypeToken<List<ArtistSeed>>() {}.type
            val rawSeeds: List<ArtistSeed> = gson.fromJson(json, type) ?: return
            var changed = false
            val cleanedSeeds = rawSeeds.map { seed ->
                if (!ArtistRepository.isValidArtistImageUrl(seed.imageUrl)) {
                    changed = true
                    val verified = ArtistRepository.findVerifiedSummary(seed.name)?.imageUrl
                    val fallback = if (ArtistRepository.isValidArtistImageUrl(verified)) verified!! else ""
                    seed.copy(imageUrl = fallback)
                } else seed
            }
            if (changed) {
                prefs.edit().putString("selected_artist_seeds_json", gson.toJson(cleanedSeeds)).apply()
            }
        } catch (_: Exception) {}
    }

    fun saveTastePreferences(
        languages: Set<String>,
        genres: Set<String>,
        artists: Set<String>,
        artistSeeds: List<ArtistSeed> = emptyList(),
        completed: Boolean = true
    ) {
        val seedsToSave = if (artistSeeds.isNotEmpty()) {
            artistSeeds
        } else {
            artists.map { ArtistSeed(id = it.lowercase().replace(Regex("[^a-z0-9]"), "_"), name = it, imageUrl = "") }
        }
        prefs.edit()
            .putStringSet("selected_languages", languages)
            .putStringSet("selected_genres", genres)
            .putStringSet("selected_artists", artists)
            .putString("selected_artist_seeds_json", gson.toJson(seedsToSave))
            .putBoolean("has_completed_onboarding", completed)
            .apply()
    }

    // ── Local Taste Engine: computes user preferences from ALL 4 real user signals ──
    fun getUserTasteProfile(): UserTasteProfile {
        val stats = getPlaybackStats()
        val liked = getLikedTracks()
        val followed = getFollowedArtists()
        val playlists = getCustomPlaylists()
        val playlistTracks = playlists.flatMap { it.tracks }
        val favorites = getFavoriteTrackIds()
        val recentSearches = getRecentSearches()
        val selectedLanguages = getSelectedLanguages()
        val selectedGenres = getSelectedGenres()
        val selectedArtists = getSelectedArtists()

        // 1. Compute top artists dynamically from Listening History / Scrobbles, Likes, Follows, Playlists
        val artistScores = LinkedHashMap<String, Float>()
        val canonicalNames = LinkedHashMap<String, String>()
        fun addArtistScore(raw: String, delta: Float) {
            val primary = com.vybe.music.utils.TrackUtils.extractPrimaryArtist(raw).trim()
            if (primary.isBlank() ||
                primary.equals("Unknown", ignoreCase = true) ||
                primary.equals("Unknown Artist", ignoreCase = true) ||
                primary.equals("YouTube", ignoreCase = true)
            ) return
            val key = primary.lowercase()
            canonicalNames.putIfAbsent(key, primary)
            artistScores[key] = (artistScores[key] ?: 0f) + delta
        }

        val seenHistory = HashSet<String>()
        stats.recentTracks.forEachIndexed { idx, track ->
            val normKey = PlaybackStats.normalizedKey(track)
            if (seenHistory.add(normKey)) {
                val plays = stats.getPlayCount(track).coerceAtLeast(1)
                val recencyBoost = if (idx < 10) 2.5f else 0.75f
                val favBonus = if (favorites.contains(track.id)) 2.0f else 0f
                addArtistScore(track.artist, plays * 3.0f + recencyBoost + favBonus)
            }
        }
        liked.forEach { addArtistScore(it.artist, 4.0f) }
        followed.forEach { addArtistScore(it.name, 8.0f) }
        playlistTracks.forEach { addArtistScore(it.artist, 2.0f) }

        val hasRealActivity = artistScores.isNotEmpty()
        for (artist in selectedArtists) {
            addArtistScore(artist, if (hasRealActivity) 1.5f else 4.0f)
        }

        val topArtists = artistScores.entries
            .sortedByDescending { it.value }
            .mapNotNull { canonicalNames[it.key] }
            .filter { it.isNotBlank() }
            .take(6)

        // 2. Infer top genres / languages from ALL user tracks + searches
        val allSignalTracks = stats.recentTracks + liked + playlistTracks
        val allArtistsAndTitles = (
            allSignalTracks.map { "${it.artist} ${it.title} ${it.album}" } +
                followed.map { it.name } +
                recentSearches
            ).joinToString(" ").lowercase()

        val detectedGenres = mutableListOf<String>()
        detectedGenres.addAll(selectedGenres)

        val punjabiKeywords = listOf("punjabi", "dosanjh", "aujla", "dhillon", "sidhu", "moose", "shubh", "karan", "diljit", "talwiinder", "arjan")
        val hindiKeywords = listOf("arijit", "pritam", "shreya", "kumar", "atif", "badshah", "honey", "neha", "jubin", "armaan", "bollywood", "hindi", "kk", "darshan")
        val englishKeywords = listOf("weeknd", "swift", "lipa", "sheeran", "bieber", "drake", "billie", "sabrina", "travis", "post malone", "pop", "hip hop", "arctic monkeys", "neighbourhood")
        val southKeywords = listOf("anirudh", "sid sriram", "ar rahman", "thaman", "devi sri", "tamil", "telugu")

        if (punjabiKeywords.any { allArtistsAndTitles.contains(it) } && !detectedGenres.contains("Punjabi Hits")) detectedGenres.add("Punjabi Hits")
        if (hindiKeywords.any { allArtistsAndTitles.contains(it) } && !detectedGenres.contains("Bollywood Hindi")) detectedGenres.add("Bollywood Hindi")
        if (englishKeywords.any { allArtistsAndTitles.contains(it) } && !detectedGenres.contains("Global Pop")) detectedGenres.add("Global Pop")
        if (southKeywords.any { allArtistsAndTitles.contains(it) } && !detectedGenres.contains("South Hits")) detectedGenres.add("South Hits")

        val seedQueries = mutableListOf<String>()
        topArtists.forEach { seedQueries.add("$it Top Songs") }
        selectedGenres.forEach { seedQueries.add("$it Hits") }
        selectedLanguages.forEach { seedQueries.add("$it Songs") }
        detectedGenres.forEach { seedQueries.add(it) }

        val finalSeeds = seedQueries.distinct().take(10).ifEmpty {
            listOf("Trending Hits", "Popular Music")
        }

        return UserTasteProfile(
            topArtists = topArtists,
            topGenres = detectedGenres,
            recentSearches = recentSearches,
            seedQueries = finalSeeds,
            selectedLanguages = selectedLanguages.toList(),
            selectedGenres = selectedGenres.toList(),
            selectedArtists = selectedArtists.toList()
        )
    }
}

data class UserTasteProfile(
    val topArtists: List<String> = emptyList(),
    val topGenres: List<String> = emptyList(),
    val recentSearches: List<String> = emptyList(),
    val seedQueries: List<String> = emptyList(),
    val selectedLanguages: List<String> = emptyList(),
    val selectedGenres: List<String> = emptyList(),
    val selectedArtists: List<String> = emptyList()
)
