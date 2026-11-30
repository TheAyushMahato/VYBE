package com.vybe.music.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.vybe.music.data.repository.ArtistRepository
import com.vybe.music.model.ArtistSummary
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * Reusable Artist Spotlight Card featuring the Top 5 Global Trending Artists.
 *
 * Features:
 * - Smooth Compose HorizontalPager holding 5 Global Trending Artists so users can swipe naturally.
 * - Minimal, borderless 5-dot indicator row at the top-right (active dot pure white, inactive subtle 0.25f white).
 * - Calm 15-second auto-advance that immediately pauses/resets when the user drags/interacts (pagerState.isScrollInProgress).
 * - Smart avatar & backdrop fallback chain:
 *     1. Primary: verified high-resolution artist portrait.
 *     2. Secondary: featured top track artwork.
 *     3. Final graceful fallback: #1C1C1E circle with crisp white artist initials (zero blank grey circles).
 * - Chunky 52.dp borderless action pills (#E2E2E2 ▶ Artist and #1D1D1D View artist).
 * - Pure AMOLED dark aesthetic (#121214 container, zero outer border or strokes).
 */
@Composable
fun ArtistSpotlightCard(
    artists: List<ArtistSummary>,
    onPlayArtistClick: (ArtistSummary) -> Unit,
    onViewArtistClick: (ArtistSummary) -> Unit,
    shape: Shape = RoundedCornerShape(8.dp),
    modifier: Modifier = Modifier
) {
    if (artists.isEmpty()) return

    val displayArtists = remember(artists) {
        if (artists.size == 1) artists
        else if (artists.size >= 5) artists.take(5)
        else (artists + ArtistRepository.getInitialSpotlightArtists()).distinctBy { it.name.lowercase() }.take(5)
    }

    val pagerState = rememberPagerState(pageCount = { displayArtists.size })

    // Calm 15-second auto-advance, immediately paused/reset whenever the user interacts
    LaunchedEffect(pagerState, displayArtists.size) {
        if (displayArtists.size <= 1) return@LaunchedEffect
        while (isActive) {
            delay(15_000L)
            if (!pagerState.isScrollInProgress) {
                val nextPage = (pagerState.currentPage + 1) % displayArtists.size
                pagerState.animateScrollToPage(
                    nextPage,
                    animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing)
                )
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(256.dp)
            .clip(shape)
            .background(Color(0xFF121214))
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize()
        ) { page ->
            val artist = displayArtists.getOrElse(page) { displayArtists[0] }
            ArtistSpotlightSlide(
                artist = artist,
                onPlayArtistClick = { onPlayArtistClick(artist) },
                onViewArtistClick = { onViewArtistClick(artist) }
            )
        }

        // ── Top-Right: Minimal Borderless 5-Dot Indicator Row ──────────────────
        if (displayArtists.size > 1) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 22.dp, end = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                repeat(displayArtists.size) { index ->
                    val isSelected = pagerState.currentPage == index
                    val dotWidth by animateDpAsState(
                        targetValue = if (isSelected) 14.dp else 5.dp,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMedium
                        ),
                        label = "spotlight_dot_width"
                    )
                    Box(
                        modifier = Modifier
                            .height(5.dp)
                            .width(dotWidth)
                            .clip(CircleShape)
                            .background(if (isSelected) Color.White else Color.White.copy(alpha = 0.25f))
                    )
                }
            }
        }
    }
}

@Composable
private fun ArtistSpotlightSlide(
    artist: ArtistSummary,
    onPlayArtistClick: () -> Unit,
    onViewArtistClick: () -> Unit
) {
    val context = LocalContext.current
    var isImageError by remember(artist.name, artist.imageUrl) { mutableStateOf(false) }

    // Smart fallback chain:
    // 1. Primary: artist.imageUrl
    // 2. Secondary fallback: topTrackArtworkUrl
    // 3. Graceful initials fallback rendered inside avatar Box
    val effectiveAvatarUrl = remember(artist.imageUrl, artist.topTrackArtworkUrl, isImageError) {
        if (!isImageError && ArtistRepository.isValidArtistImageUrl(artist.imageUrl)) {
            artist.imageUrl
        } else if (!artist.topTrackArtworkUrl.isNullOrBlank()) {
            artist.topTrackArtworkUrl
        } else if (ArtistRepository.isValidArtistImageUrl(artist.imageUrl)) {
            artist.imageUrl
        } else {
            ""
        }
    }

    val backdropUrl = remember(artist.imageUrl, artist.topTrackArtworkUrl) {
        if (ArtistRepository.isValidArtistImageUrl(artist.imageUrl)) {
            artist.imageUrl
        } else if (!artist.topTrackArtworkUrl.isNullOrBlank()) {
            artist.topTrackArtworkUrl
        } else {
            artist.imageUrl
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onViewArtistClick
            )
    ) {
        // ── Background: Sharp dimmed artist backdrop (top 65%, NO blur) ─────
        if (backdropUrl.isNotBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.65f)
                    .graphicsLayer { alpha = 0.42f }
            ) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(backdropUrl)
                        .crossfade(true)
                        .build(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // ── Smooth vertical gradient fading into solid #121214 at 0.62f to 1.0f ──
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.35f to Color(0xFF121214).copy(alpha = 0.45f),
                        0.62f to Color(0xFF121214),
                        1.0f to Color(0xFF121214)
                    )
                )
        )

        // ── Card Foreground Content ──────────────────────────────────────────
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // ── Top-Left: Clean Borderless ARTIST SPOTLIGHT Pill ──
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0xFF1E1E22))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "ARTIST SPOTLIGHT",
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.6.sp
                )
            }

            // ── Middle Row: Larger Borderless Avatar & Bold Typography ──
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Circular Avatar: 82.dp, CircleShape, zero border/ring
                Box(
                    modifier = Modifier
                        .size(82.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1C1C1E))
                        .bouncyClickable(pressedScale = 0.94f) {
                            onViewArtistClick()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    // Final graceful fallback (while loading/offline): clean crisp artist initials
                    Text(
                        text = getArtistInitials(artist.name),
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold
                    )

                    // Primary (1) & Secondary Artwork (2) via AsyncImage
                    if (effectiveAvatarUrl.isNotBlank()) {
                        AsyncImage(
                            model = ImageRequest.Builder(context)
                                .data(effectiveAvatarUrl)
                                .crossfade(true)
                                .listener(
                                    onError = { _, _ ->
                                        if (!isImageError && !artist.topTrackArtworkUrl.isNullOrBlank()) {
                                            isImageError = true
                                        }
                                    }
                                )
                                .build(),
                            contentDescription = artist.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                Spacer(modifier = Modifier.width(16.dp))

                // Artist Name + Top Track Subtitle
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onViewArtistClick
                        )
                ) {
                    Text(
                        text = artist.name,
                        color = Color.White,
                        fontSize = 27.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MusicNote,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.65f),
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = artist.topTrackTitle.ifBlank { artist.genre },
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // ── Bottom Row: Chunky Borderless Action Pills (52.dp height) ──
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Left: Fill #E2E2E2, dark #111111 play triangle icon + Artist text (16.sp, FontWeight.SemiBold)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFE2E2E2))
                        .bouncyClickable(pressedScale = 0.94f) {
                            onPlayArtistClick()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "Play Artist",
                            tint = Color(0xFF111111),
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Artist",
                            color = Color(0xFF111111),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                // Right: Fill #1D1D1D (no border), crisp #FFFFFF View artist text (16.sp, FontWeight.SemiBold)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1D1D1D))
                        .bouncyClickable(pressedScale = 0.94f) {
                            onViewArtistClick()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "View artist",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

private fun getArtistInitials(name: String): String {
    val clean = name.trim().replace(Regex("""\([^)]*\)"""), "").replace(Regex("""\[[^]]*]"""), "").trim()
    val parts = clean.split(Regex("\\s+")).filter { it.isNotBlank() }
    return when {
        parts.isEmpty() -> "A"
        parts.size == 1 -> parts[0].take(2).uppercase()
        else -> "${parts[0].first().uppercase()}${parts[1].first().uppercase()}"
    }
}

@Composable
fun ArtistSpotlightCard(
    summary: ArtistSummary,
    onPlayArtistClick: () -> Unit,
    onViewArtistClick: () -> Unit,
    shape: Shape = RoundedCornerShape(8.dp),
    modifier: Modifier = Modifier
) {
    ArtistSpotlightCard(
        artists = listOf(summary),
        onPlayArtistClick = { onPlayArtistClick() },
        onViewArtistClick = { onViewArtistClick() },
        shape = shape,
        modifier = modifier
    )
}

@Composable
fun ArtistSpotlightCard(
    artistName: String,
    imageUrl: String,
    topTrackTitle: String = "Popular Hits",
    topTrackArtworkUrl: String? = null,
    onPlayArtistClick: () -> Unit,
    onViewArtistClick: () -> Unit,
    shape: Shape = RoundedCornerShape(8.dp),
    modifier: Modifier = Modifier
) {
    ArtistSpotlightCard(
        summary = ArtistSummary(
            name = artistName,
            imageUrl = imageUrl,
            topTrackTitle = topTrackTitle,
            topTrackArtworkUrl = topTrackArtworkUrl
        ),
        onPlayArtistClick = onPlayArtistClick,
        onViewArtistClick = onViewArtistClick,
        shape = shape,
        modifier = modifier
    )
}
