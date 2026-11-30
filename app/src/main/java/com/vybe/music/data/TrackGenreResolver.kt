package com.vybe.music.data

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.vybe.music.model.Track
import com.vybe.music.utils.TrackUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Resolves the accurate genre for any track using a 2-level cache (in-memory + LocalMusicStorage)
 * and network lookups (iTunes Search API -> Deezer Track/Album API -> smart offline fallback).
 * Strictly executes all network & disk I/O on Dispatchers.IO.
 */
object TrackGenreResolver {
    private const val TAG = "TrackGenreResolver"

    private val memoryCache = ConcurrentHashMap<String, String>()
    private val gson = Gson()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var diskLoaded = false

    private fun ensureDiskLoaded(storage: LocalMusicStorage) {
        if (diskLoaded) return
        synchronized(this) {
            if (!diskLoaded) {
                try {
                    memoryCache.putAll(storage.getGenreCacheMap())
                } catch (_: Exception) {}
                diskLoaded = true
            }
        }
    }

    fun normalizeTrackGenreKey(track: Track): String {
        val artist = TrackUtils.extractPrimaryArtist(track.artist).lowercase().trim()
        val title = cleanTrackTitle(track.title).lowercase().trim()
        return if (artist.isNotBlank() && title.isNotBlank()) "$artist|$title" else track.id
    }

    fun getCachedGenre(storage: LocalMusicStorage, track: Track): String? {
        ensureDiskLoaded(storage)
        val key = normalizeTrackGenreKey(track)
        return memoryCache[key] ?: memoryCache[track.id]
    }

    suspend fun resolveGenre(storage: LocalMusicStorage, track: Track): String = withContext(Dispatchers.IO) {
        ensureDiskLoaded(storage)
        val key = normalizeTrackGenreKey(track)
        memoryCache[key]?.let { return@withContext it }
        memoryCache[track.id]?.let { return@withContext it }

        val cleanArtist = TrackUtils.extractPrimaryArtist(track.artist)
        val cleanTitle = cleanTrackTitle(track.title)

        // 1. Query iTunes Search API
        val itunesGenre = queryItunesGenre(cleanArtist, cleanTitle)
        if (!itunesGenre.isNullOrBlank()) {
            val normalized = normalizeGenreName(itunesGenre)
            cacheGenre(storage, key, track.id, normalized)
            return@withContext normalized
        }

        // 2. Fallback to Deezer Track -> Album Genre API
        val deezerGenre = queryDeezerGenre(cleanArtist, cleanTitle)
        if (!deezerGenre.isNullOrBlank()) {
            val normalized = normalizeGenreName(deezerGenre)
            cacheGenre(storage, key, track.id, normalized)
            return@withContext normalized
        }

        // 3. Smart offline heuristic ONLY if both network lookups fail
        val offline = inferOfflineGenre(track)
        cacheGenre(storage, key, track.id, offline)
        offline
    }

    private fun cacheGenre(storage: LocalMusicStorage, key: String, trackId: String, genre: String) {
        memoryCache[key] = genre
        memoryCache[trackId] = genre
        try {
            storage.saveGenreCacheMap(memoryCache.toMap())
        } catch (_: Exception) {}
    }

    private fun queryItunesGenre(artist: String, title: String): String? {
        return try {
            val term = URLEncoder.encode("$artist $title".trim(), "UTF-8")
            val url = "https://itunes.apple.com/search?term=$term&entity=song&limit=3"
            val req = Request.Builder().url(url).build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val root = gson.fromJson(body, JsonObject::class.java)
                val results = root.getAsJsonArray("results") ?: return null
                if (results.size() == 0) return null

                val lowerArtist = artist.lowercase()
                var bestGenre: String? = null
                for (elem in results) {
                    val obj = elem.asJsonObject
                    val genre = obj.get("primaryGenreName")?.asString
                    val resArtist = obj.get("artistName")?.asString?.lowercase().orEmpty()
                    if (!genre.isNullOrBlank()) {
                        if (bestGenre == null) bestGenre = genre
                        if (lowerArtist.isNotBlank() && (resArtist.contains(lowerArtist) || lowerArtist.contains(resArtist))) {
                            return genre
                        }
                    }
                }
                bestGenre
            }
        } catch (e: Exception) {
            Log.d(TAG, "iTunes genre lookup failed: ${e.message}")
            null
        }
    }

    private fun queryDeezerGenre(artist: String, title: String): String? {
        return try {
            val q = URLEncoder.encode("artist:\"$artist\" track:\"$title\"", "UTF-8")
            val searchUrl = "https://api.deezer.com/search?q=$q&limit=1"
            val req = Request.Builder().url(searchUrl).build()
            val albumId = httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val root = gson.fromJson(body, JsonObject::class.java)
                val data = root.getAsJsonArray("data") ?: return null
                if (data.size() == 0) return null
                data[0].asJsonObject.getAsJsonObject("album")?.get("id")?.asLong
            } ?: return null

            val albumUrl = "https://api.deezer.com/album/$albumId"
            httpClient.newCall(Request.Builder().url(albumUrl).build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val root = gson.fromJson(body, JsonObject::class.java)
                val genres = root.getAsJsonObject("genres")?.getAsJsonArray("data") ?: return null
                if (genres.size() == 0) return null
                genres[0].asJsonObject.get("name")?.asString
            }
        } catch (e: Exception) {
            Log.d(TAG, "Deezer genre lookup failed: ${e.message}")
            null
        }
    }

    private fun cleanTrackTitle(rawTitle: String): String {
        return rawTitle
            .replace(Regex("""(?i)\((?:feat\.|ft\.|with|from|official|remastered|lyrics|audio|video).*?\)"""), "")
            .replace(Regex("""(?i)\[(?:official|lyrics|audio|video|hd|4k).*?\]"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    fun normalizeGenreName(raw: String): String {
        val trimmed = raw.trim()
        val lower = trimmed.lowercase()
        return when {
            lower.contains("hip-hop") || lower.contains("hip hop") || lower == "rap" -> "Hip-Hop / Rap"
            lower.contains("r&b") || lower.contains("soul") -> "R&B / Soul"
            lower.contains("bollywood") || lower.contains("filmi") -> "Bollywood"
            lower.contains("indian pop") || lower.contains("indi-pop") || lower.contains("indian") -> "Indian Pop"
            lower.contains("punjabi") -> "Punjabi"
            lower.contains("electronic") || lower.contains("edm") || lower.contains("dance") || lower.contains("house") -> "Electronic"
            lower.contains("alternative") -> "Alternative"
            lower.contains("indie") -> "Indie"
            lower.contains("rock") -> "Rock"
            lower.contains("metal") -> "Metal"
            lower.contains("classical") -> "Classical"
            lower.contains("soundtrack") -> "Soundtrack"
            lower.contains("jazz") -> "Jazz"
            lower.contains("blues") -> "Blues"
            lower.contains("country") -> "Country"
            lower.contains("k-pop") || lower.contains("kpop") -> "K-Pop"
            lower.contains("latin") -> "Latin"
            lower.contains("pop") -> "Pop"
            trimmed.isNotBlank() -> trimmed
            else -> "Music"
        }
    }

    private fun inferOfflineGenre(track: Track): String {
        val lower = "${track.title} ${track.artist} ${track.album}".lowercase()
        return when {
            lower.contains("bollywood") || lower.contains("arijit") || lower.contains("pritam") || lower.contains("shreya") -> "Bollywood"
            lower.contains("punjabi") || lower.contains("diljit") || lower.contains("karan aujla") || lower.contains("sidhu") -> "Punjabi"
            lower.contains("r&b") || lower.contains("weeknd") || lower.contains("sza") || lower.contains("frank ocean") -> "R&B / Soul"
            lower.contains("rap") || lower.contains("hip hop") || lower.contains("drake") || lower.contains("kendrick") -> "Hip-Hop / Rap"
            lower.contains("rock") || lower.contains("metal") || lower.contains("arctic monkeys") -> "Rock"
            lower.contains("dance") || lower.contains("edm") || lower.contains("remix") -> "Electronic"
            lower.contains("classical") || lower.contains("piano") -> "Classical"
            lower.contains("lofi") || lower.contains("lo-fi") || lower.contains("chill") -> "Lo-Fi / Chill"
            lower.contains("indie") || lower.contains("acoustic") -> "Indie"
            lower.contains("soundtrack") || lower.contains("theme") || lower.contains("from \"") -> "Soundtrack"
            else -> "Music"
        }
    }
}
