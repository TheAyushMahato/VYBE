package com.vybe.music.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Shuffle
import com.vybe.music.ui.components.MiniEqualizerBars
import com.vybe.music.utils.VybeHaptics
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.vybe.music.model.AlbumDetail
import com.vybe.music.model.Track
import com.vybe.music.ui.components.AlbumDetailSkeleton
import com.vybe.music.ui.components.bouncyClickable

@Composable
fun AlbumDetailScreen(
    albumDetail: AlbumDetail?,
    isLoading: Boolean,
    currentTrack: Track?,
    isPlaying: Boolean,
    isShuffleEnabled: Boolean = false,
    onBackClick: () -> Unit,
    onPlayAllClick: (List<Track>, Boolean) -> Unit,
    onTrackClick: (Track, List<Track>) -> Unit,
    onArtistClick: (String) -> Unit,
    onTrackOptionClick: (Track) -> Unit = {},
    onAddToQueue: (List<Track>) -> Unit = {},
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp)
) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    var showHeaderOptions by remember { mutableStateOf(false) }

    val showStickyHeader by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 380
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF000000))
    ) {
        if (albumDetail == null && isLoading) {
            AlbumDetailSkeleton(
                onBackClick = onBackClick,
                contentPadding = contentPadding
            )
            return
        }

        val album = albumDetail ?: return
        val tracks = album.tracks
        val isCurrentAlbumPlaying = isPlaying && tracks.any { it.id == currentTrack?.id }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                bottom = contentPadding.calculateBottomPadding() + 115.dp
            )
        ) {
            // ── 1. Tall Edge-to-Edge Full-Bleed Hero Header (440.dp) ────────
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(440.dp)
                ) {
                    // Full-bleed album artwork
                    if (album.artworkUrl.isNotBlank()) {
                        AsyncImage(
                            model = ImageRequest.Builder(context)
                                .data(album.artworkUrl)
                                .crossfade(true)
                                .build(),
                            contentDescription = album.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    // Multi-stop vertical black gradient seamlessly merging into AMOLED black
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Black.copy(alpha = 0.35f),
                                        Color.Transparent,
                                        Color(0xFF000000).copy(alpha = 0.65f),
                                        Color(0xFF000000)
                                    )
                                )
                            )
                    )

                    // Floating Glass Top Bar inside Hero
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // 44.dp circular dark translucent Back button
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.45f))
                                .bouncyClickable(onClick = onBackClick),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        // 44.dp circular dark translucent Options button
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.45f))
                                .bouncyClickable(pressedScale = 0.88f) {
                                    showHeaderOptions = true
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "Options",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    // Hero Bottom Content
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomStart)
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        // 34sp bold Album Title
                        Text(
                            text = album.title,
                            color = Color.White,
                            fontSize = 34.sp,
                            fontWeight = FontWeight.Bold,
                            lineHeight = 38.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        // Clickable Artist Name Pill
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.14f))
                                .bouncyClickable { onArtistClick(album.artist) }
                                .padding(horizontal = 12.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = album.artist,
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Subtitle: Artist • Year • Track count • Duration
                        val totalDurationMs = tracks.sumOf { it.durationMs }
                        val formattedDuration = if (totalDurationMs > 0) {
                            val totalMinutes = totalDurationMs / 60000
                            if (totalMinutes > 60) "${totalMinutes / 60} hr ${totalMinutes % 60} min" else "$totalMinutes min"
                        } else null

                        val songCountText = if (tracks.isNotEmpty()) {
                            "${tracks.size} songs"
                        } else if (album.trackCount > 0) {
                            "${album.trackCount} songs"
                        } else null

                        val subtitleParts = listOfNotNull(
                            album.artist.takeIf { it.isNotBlank() },
                            album.year.takeIf { it.isNotBlank() },
                            songCountText,
                            formattedDuration
                        )
                        val subtitleText = subtitleParts.joinToString(" • ")

                        if (subtitleText.isNotBlank()) {
                            Text(
                                text = subtitleText,
                                color = Color(0xFFA0A0A0),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        // Action Row: 50dp Shuffle | 50dp Radio | 54dp Play capsule pill
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                // 50dp circular Shuffle button
                                val isShuffleActive = isShuffleEnabled && isCurrentAlbumPlaying
                                Box(
                                    modifier = Modifier
                                        .size(50.dp)
                                        .clip(CircleShape)
                                        .background(if (isShuffleActive) Color.White else Color(0xFF242424))
                                        .bouncyClickable {
                                            if (tracks.isNotEmpty()) onPlayAllClick(tracks, true)
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Shuffle,
                                        contentDescription = "Shuffle",
                                        tint = if (isShuffleActive) Color(0xFF111111) else Color.White,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }

                                // 50dp circular Radio button
                                Box(
                                    modifier = Modifier
                                        .size(50.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF242424))
                                        .bouncyClickable {
                                            if (tracks.isNotEmpty()) onPlayAllClick(tracks, false)
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Radio,
                                        contentDescription = "Album Radio",
                                        tint = Color.White,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }

                            // 54dp Soft Off-White Play Capsule Pill Button
                            Box(
                                modifier = Modifier
                                    .height(54.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFFDCDCDC))
                                    .bouncyClickable {
                                        if (tracks.isNotEmpty()) {
                                            VybeHaptics.click(context)
                                            if (isCurrentAlbumPlaying) {
                                                onTrackClick(currentTrack ?: tracks.first(), tracks)
                                            } else {
                                                onPlayAllClick(tracks, false)
                                            }
                                        }
                                    }
                                    .padding(horizontal = 24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isCurrentAlbumPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = if (isCurrentAlbumPlaying) "Pause Album" else "Play Album",
                                        tint = Color(0xFF121212),
                                        modifier = Modifier.size(24.dp)
                                    )
                                    Text(
                                        text = if (isCurrentAlbumPlaying) "Pause" else "Play",
                                        color = Color(0xFF121212),
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // ── 2. Tracklist (Material 3 Expressive Grouped Cards) ───────────
            if (tracks.isNotEmpty()) {
                item {
                    Text(
                        text = "Tracks",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 10.dp)
                    )
                }

                val displayTracks = tracks.distinctBy { it.id }
                itemsIndexed(
                    items = displayTracks,
                    key = { _, item -> item.id },
                    contentType = { _, _ -> "track_row" }
                ) { index, track ->
                    val isFirst = index == 0
                    val isLast = index == displayTracks.lastIndex
                    val isSingle = displayTracks.size == 1

                    val cardShape = when {
                        isSingle -> RoundedCornerShape(24.dp)
                        isFirst -> RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 6.dp, bottomEnd = 6.dp)
                        isLast -> RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 24.dp, bottomEnd = 24.dp)
                        else -> RoundedCornerShape(6.dp)
                    }

                    val isCurrent = currentTrack?.id == track.id
                    val formatDuration = formatTrackDuration(track.durationMs)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 2.dp)
                            .clip(cardShape)
                            .background(if (isCurrent) Color(0xFF1C1C1C) else Color(0xFF141414))
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .bouncyClickable(pressedScale = 0.98f) {
                                    VybeHaptics.click(context)
                                    onTrackClick(track, tracks)
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // Track Number / Artwork
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFF1E1E1E)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (track.artworkUrl.isNotBlank()) {
                                    AsyncImage(
                                        model = ImageRequest.Builder(LocalContext.current)
                                            .data(track.artworkUrl)
                                            .crossfade(true)
                                            .build(),
                                        contentDescription = track.title,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Text(
                                        text = "${index + 1}",
                                        color = if (isCurrent) Color.White else Color(0xFF888888),
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            // Title & Subtitle
                            Column(
                                modifier = Modifier.weight(1f)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = track.title,
                                        color = Color.White,
                                        fontSize = 15.sp,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (isCurrent) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        MiniEqualizerBars(isPlaying = isPlaying, modifier = Modifier.size(14.dp))
                                    }
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "${track.artist} • $formatDuration",
                                    color = Color(0xFFA8A8A8),
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        // 3-dots overflow button
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF262626))
                                .bouncyClickable(pressedScale = 0.88f) {
                                    onTrackOptionClick(track)
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "Options",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            } else if (!isLoading) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "No tracks available in this release",
                            color = Color(0xFF888888),
                            fontSize = 14.sp
                        )
                    }
                }
            }
        }

        // ── Sticky Collapsed Header on Scroll ────────────────────────────────
        AnimatedVisibility(
            visible = showStickyHeader,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0A0A0A).copy(alpha = 0.94f))
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1E1E1E))
                            .bouncyClickable(onClick = onBackClick),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    if (album.artworkUrl.isNotBlank()) {
                        AsyncImage(
                            model = ImageRequest.Builder(context)
                                .data(album.artworkUrl)
                                .crossfade(true)
                                .build(),
                            contentDescription = album.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFF222222))
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                    }

                    Text(
                        text = album.title,
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    Spacer(modifier = Modifier.width(10.dp))

                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFDCDCDC))
                            .bouncyClickable {
                                if (tracks.isNotEmpty()) {
                                    if (isCurrentAlbumPlaying) {
                                        onTrackClick(currentTrack ?: tracks.first(), tracks)
                                    } else {
                                        onPlayAllClick(tracks, false)
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isCurrentAlbumPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = "Play",
                            tint = Color(0xFF121212),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }

        if (showHeaderOptions && albumDetail != null) {
            AlbumHeaderOptionsSheet(
                show = true,
                onDismiss = { showHeaderOptions = false },
                albumDetail = albumDetail,
                onPlayAll = { shuffle ->
                    showHeaderOptions = false
                    onPlayAllClick(albumDetail.tracks, shuffle)
                },
                onAddToQueue = {
                    showHeaderOptions = false
                    onAddToQueue(albumDetail.tracks)
                },
                onGoToArtist = {
                    showHeaderOptions = false
                    onArtistClick(albumDetail.artist)
                }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AlbumHeaderOptionsSheet(
    show: Boolean,
    onDismiss: () -> Unit,
    albumDetail: AlbumDetail,
    onPlayAll: (Boolean) -> Unit,
    onAddToQueue: () -> Unit,
    onGoToArtist: () -> Unit
) {
    if (!show) return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF0E0E0E),
        tonalElevation = 0.dp,
        scrimColor = Color.Black.copy(alpha = 0.70f),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 12.dp)
                    .size(width = 38.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.25f))
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header: Artwork + Album Title + Subtitle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AsyncImage(
                    model = ImageRequest.Builder(LocalContext.current)
                        .data(albumDetail.artworkUrl)
                        .crossfade(true)
                        .build(),
                    contentDescription = albumDetail.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(52.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF222222))
                )

                Spacer(modifier = Modifier.width(14.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = albumDetail.title,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${albumDetail.artist} • ${albumDetail.tracks.size} songs",
                        fontSize = 13.sp,
                        color = Color(0xFF9E9E9E),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Actions in sleek #141414 surface
            AlbumOptionActionRow(
                icon = Icons.Rounded.PlayArrow,
                title = "Play All",
                onClick = { onPlayAll(false) }
            )
            AlbumOptionActionRow(
                icon = Icons.Rounded.Shuffle,
                title = "Shuffle Album",
                onClick = { onPlayAll(true) }
            )
            AlbumOptionActionRow(
                icon = Icons.AutoMirrored.Filled.QueueMusic,
                title = "Add Album to Queue",
                onClick = onAddToQueue
            )
            AlbumOptionActionRow(
                icon = Icons.Rounded.Person,
                title = "Go to Artist (${albumDetail.artist})",
                onClick = onGoToArtist
            )
        }
    }
}

@Composable
private fun AlbumOptionActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF141414))
            .bouncyClickable(pressedScale = 0.96f, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(Color(0xFF222222)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = title,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White,
            modifier = Modifier.weight(1f)
        )
    }
}

private fun formatTrackDuration(durationMs: Long): String {
    if (durationMs <= 0) return "3:00"
    val totalSeconds = durationMs / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%d:%02d".format(minutes, seconds)
}
