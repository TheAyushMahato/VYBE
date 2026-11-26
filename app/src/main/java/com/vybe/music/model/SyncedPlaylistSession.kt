package com.vybe.music.model

import androidx.compose.runtime.Immutable

@Immutable
data class SyncedPlaylistSession(
    val playlistAId: String,
    val playlistBId: String,
    val playlistAName: String,
    val playlistBName: String,
    val playlistAArtwork: String = "",
    val playlistBArtwork: String = "",
    val combinedTracks: List<Track> = emptyList(),
    val isActive: Boolean = true
) {
    val title: String
        get() = "$playlistAName × $playlistBName"

    val subtitle: String
        get() = "Synced Mix • ${combinedTracks.size} ${if (combinedTracks.size == 1) "track" else "tracks"}"
}
