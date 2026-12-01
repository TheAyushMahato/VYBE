package com.vybe.music.ui.screens

import android.content.Context
import android.os.Build
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import com.vybe.music.data.repository.ArtistRepository
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import com.vybe.music.ui.components.VybeTrackArtwork
import com.vybe.music.utils.VybeHaptics
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import com.vybe.music.model.EditorialAlbum
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import androidx.compose.ui.zIndex
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.haze
import dev.chrisbanes.haze.hazeChild
import com.vybe.music.model.ArtistSummary
import com.vybe.music.model.Track
import com.vybe.music.ui.components.ArtistSpotlightCard
import com.vybe.music.ui.components.HomeScreenSkeleton
import com.vybe.music.ui.components.MiniEqualizerBars
import com.vybe.music.ui.components.VybeCrystalHeader
import com.vybe.music.ui.components.VybeGlassTopHeader
import com.vybe.music.ui.components.VybeTransparentGlassHeader
import com.vybe.music.ui.components.bouncyClickable
import com.vybe.music.ui.theme.AmoledBlack
import com.vybe.music.ui.theme.PureWhite
import com.vybe.music.ui.theme.SurfaceCard
import com.vybe.music.ui.theme.VybeDisplayFontFamily
import com.vybe.music.utils.TrackUtils
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class SpotlightArtist(
    val name: String,
    val imageUrl: String,
    val genre: String
)

val curatedHomeArtists = emptyList<SpotlightArtist>()

data class EditorialMix(
    val title: String,
    val subtitle: String,
    val artworkUrl: String,
    val tracks: List<Track>
)

object VybeFlowHeroPosters {
    // No hardcoded personal covers — Vybe Flow resolves exclusively from this user's taste & live charts
    val CURATED_ICONIC_POSTERS = emptyList<String>()

    fun isValidHeroArtwork(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.lowercase()
        if (lower.contains("default_artist") || lower.contains("/artist//") || lower.contains("d41d8cd98f00b204e9800998ecf8427e")) return false
        if (lower.contains("bts") || lower.contains("bangtan")) return false
        return true
    }

    fun upgradeToHdArtwork(url: String): String {
        var hd = url
        if (hd.contains("500x500")) {
            hd = hd.replace("500x500", "1000x1000")
        }
        if (hd.contains("100x100bb")) {
            hd = hd.replace("100x100bb", "1000x1000bb")
        }
        return hd
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    currentTrack: Track?,
    isPlaying: Boolean,
    trendingTracks: List<Track>,
    top5DailyTracks: List<Track> = emptyList(),
    spotlightArtists: List<ArtistSummary> = emptyList(),
    vybeFlowPosterUrl: String = "",
    quickPicks: List<Track> = emptyList(),
    freshFinds: List<Track> = emptyList(),
    albumsForYou: List<EditorialAlbum> = emptyList(),
    selectedArtist: String = "Arijit Singh",
    userSelectedArtists: Set<String> = emptySet(),
    userGenres: List<String> = emptyList(),
    favoriteTrackIds: Set<String> = emptySet(),
    likedTracks: List<Track> = emptyList(),
    artistTracks: List<Track> = emptyList(),
    isArtistLoading: Boolean = false,
    isHomeLoading: Boolean = false,
    onArtistSelect: (String) -> Unit = {},
    onSearchArtist: (String) -> Unit = {},
    onSearchClick: () -> Unit = {},
    onProfileClick: () -> Unit = {},
    onRefreshClick: () -> Unit = {},
    isRefreshingHome: Boolean = false,
    onRefreshHome: () -> Unit = {},
    heroRefreshKey: Int = 0,
    onTrackClick: (Track, List<Track>) -> Unit = { _, _ -> },
    onTrackOptionClick: (Track) -> Unit = {},
    followedArtists: List<com.vybe.music.model.FollowedArtist> = emptyList(),
    followedArtistsTracks: List<Track> = emptyList(),
    homeSmartRecommendation: com.vybe.music.data.HomeSmartRecommendation = com.vybe.music.data.HomeSmartRecommendation(),
    onVibeGenreSelect: (String) -> Unit = {},
    onPlayTracks: (List<Track>, Boolean) -> Unit = { _, _ -> },
    onOpenArtistDetail: (String, Boolean) -> Unit = { _, _ -> },
    onAlbumClick: (browseId: String?, albumTitle: String, artistName: String, artworkUrl: String, year: String) -> Unit = { _, _, _, _, _ -> },
    recentTracks: List<Track> = emptyList(),
    onPlayVybeFlow: () -> Unit = {},
    userPhotoUrl: String? = null,
    hazeState: HazeState? = null,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp)
) {
    val greeting = remember {
        when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            else -> "Good evening"
        }
    }

    val liveDate = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                LocalDate.now().format(
                    DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.getDefault())
                ).uppercase(Locale.getDefault())
            } catch (e: Exception) {
                "TUESDAY, NOVEMBER 24"
            }
        } else {
            "TUESDAY, NOVEMBER 24"
        }
    }

    // Unified master track pool: combines top5DailyTracks and trendingTracks, strictly deduplicated (preferring clean albums & library likes)
    val allTracks = remember(trendingTracks, top5DailyTracks, favoriteTrackIds) {
        val base = if (trendingTracks.isNotEmpty()) trendingTracks else com.vybe.music.data.repository.GlobalChartRepository.DEFAULT_TOP5_CHART
        val combined = top5DailyTracks + base
        TrackUtils.deduplicateTracks(combined, favoriteTrackIds)
    }

    val context = LocalContext.current

    // Single taste-matched Artist Spotlight hero (6h / new-day rotation, zero auto-carousel)
    val activeSpotlightArtists = remember(spotlightArtists) {
        if (spotlightArtists.isNotEmpty()) {
            spotlightArtists.take(1)
        } else {
            ArtistRepository.getInitialSpotlightArtists()
        }
    }

    // 5-hour locked, language-matched Vybe Flow Hero Poster (resolved per-UID in PlayerViewModel)
    val dailyHeroPosterUrl = remember(vybeFlowPosterUrl) {
        if (VybeFlowHeroPosters.isValidHeroArtwork(vybeFlowPosterUrl)) {
            VybeFlowHeroPosters.upgradeToHdArtwork(vybeFlowPosterUrl)
        } else {
            ""
        }
    }

    // Top 5 tracks (mapped to best album versions from allTracks)
    val heroTracks = remember(top5DailyTracks, allTracks, favoriteTrackIds) {
        val base = if (top5DailyTracks.isNotEmpty()) {
            top5DailyTracks.map { chartTrack ->
                val key = TrackUtils.normalizeTrackKey(chartTrack.title, chartTrack.artist)
                allTracks.firstOrNull { TrackUtils.normalizeTrackKey(it.title, it.artist) == key } ?: chartTrack
            }
        } else {
            allTracks
        }
        TrackUtils.deduplicateTracks(base, favoriteTrackIds).take(5)
    }

    // 1. Quick picks tracks (strictly mirrors personalized quickPicks or user's own taste, never unrelated charts)
    val quickPicksTracks = remember(quickPicks, likedTracks, recentTracks, allTracks, heroTracks) {
        val heroKeys = heroTracks.map { TrackUtils.normalizeTrackKey(it.title, it.artist) }.toSet()
        val pool = when {
            quickPicks.isNotEmpty() -> quickPicks
            likedTracks.isNotEmpty() || recentTracks.isNotEmpty() -> TrackUtils.deduplicateTracks(likedTracks + recentTracks)
            else -> allTracks
        }
        val nonHero = pool.filter { TrackUtils.normalizeTrackKey(it.title, it.artist) !in heroKeys }
        if (nonHero.isNotEmpty()) nonHero.take(12) else pool.take(12)
    }

    // 3. Jump back in tracks (100% genuine listening history ONLY — never pad or fall back to charts)
    val jumpBackInTracks = remember(recentTracks) {
        TrackUtils.deduplicateTracks(recentTracks)
            .filter {
                it.title.isNotBlank() &&
                    !it.title.equals("I'm old but I ain't dead", ignoreCase = true)
            }
            .take(8)
    }

    // 2. Fresh finds tracks (100% unheard & cross-deduplicated; snapshot history keys per feed/refresh so playing from Fresh finds doesn't shift list mid-session)
    val snapshotHistoryKeys = remember(freshFinds, heroRefreshKey) {
        jumpBackInTracks.flatMap { listOf(it.id, TrackUtils.normalizeTrackKey(it.title, it.artist)) }.toSet()
    }
    val freshFindsTracks = remember(freshFinds, heroTracks, quickPicksTracks, homeSmartRecommendation.tracks, snapshotHistoryKeys) {
        if (freshFinds.isEmpty()) {
            emptyList()
        } else {
            val usedIds = (heroTracks + quickPicksTracks + homeSmartRecommendation.tracks)
                .map { it.id }
                .toSet() + snapshotHistoryKeys
            val usedKeys = (heroTracks + quickPicksTracks + homeSmartRecommendation.tracks)
                .map { TrackUtils.normalizeTrackKey(it.title, it.artist) }
                .toSet() + snapshotHistoryKeys
            freshFinds
                .filter { track ->
                    track.id !in usedIds &&
                        TrackUtils.normalizeTrackKey(track.title, track.artist) !in usedKeys
                }
                .take(12)
        }
    }

    // 4. Mixes to explore items (dynamically generated from user's real listening/liked/followed artists)
    val mixes = remember(allTracks, userSelectedArtists, likedTracks, recentTracks, quickPicks) {
        val personalPool = TrackUtils.deduplicateTracks(likedTracks + recentTracks + quickPicks + allTracks)
        val userArtistsList = userSelectedArtists
            .filter { it.isNotBlank() && !it.equals("Featured", ignoreCase = true) }
            .distinctBy { it.lowercase() }
        val generated = mutableListOf<EditorialMix>()

        for (artistName in userArtistsList.take(4)) {
            val matchingTracks = personalPool.filter { it.artist.contains(artistName, ignoreCase = true) }
            val summary = ArtistRepository.findVerifiedSummary(artistName)
            val validSummaryImg = summary?.imageUrl?.takeIf { ArtistRepository.isValidArtistImageUrl(it) }
            val topTrackCover = matchingTracks.firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl
                ?: personalPool.firstOrNull { it.artist.contains(artistName, ignoreCase = true) && it.artworkUrl.isNotBlank() }?.artworkUrl
            val artUrl = topTrackCover ?: validSummaryImg ?: ""
            val mixTracks = if (matchingTracks.isNotEmpty()) {
                matchingTracks
            } else {
                personalPool.filter { t ->
                    userArtistsList.any { a -> t.artist.contains(a, ignoreCase = true) }
                }.ifEmpty { allTracks.take(8) }
            }

            generated.add(
                EditorialMix(
                    title = "$artistName Mix",
                    subtitle = "Top tracks, melodic vibes & hits",
                    artworkUrl = artUrl,
                    tracks = mixTracks
                )
            )
        }

        val fallbackCover1 = (likedTracks + recentTracks + quickPicks + allTracks).firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl.orEmpty()
        val fallbackCover2 = (likedTracks + recentTracks + quickPicks + allTracks).drop(1).firstOrNull { it.artworkUrl.isNotBlank() }?.artworkUrl ?: fallbackCover1

        if (generated.size < 4 && (likedTracks.isNotEmpty() || recentTracks.isNotEmpty() || allTracks.isNotEmpty())) {
            val chillPool = (recentTracks + likedTracks + allTracks).distinctBy { it.id }.take(8)
            if (chillPool.isNotEmpty()) {
                generated.add(
                    EditorialMix(
                        title = "Late Night Chill",
                        subtitle = "Atmospheric & mellow picks for you",
                        artworkUrl = fallbackCover1,
                        tracks = chillPool
                    )
                )
            }
        }
        if (generated.size < 4 && (quickPicks.isNotEmpty() || allTracks.isNotEmpty())) {
            val discoverPool = (quickPicks + allTracks).distinctBy { it.id }.take(8)
            if (discoverPool.isNotEmpty()) {
                generated.add(
                    EditorialMix(
                        title = "Discover Weekly",
                        subtitle = "Fresh tracks picked for your taste",
                        artworkUrl = fallbackCover2,
                        tracks = discoverPool
                    )
                )
            }
        }
        generated.take(4)
    }

    // 5. Dynamic Artists for you (100% derived from user's real listening/liked/followed/related artists)
    val homeArtistsForYou = remember(userSelectedArtists, recentTracks, likedTracks, spotlightArtists, allTracks) {
        val personalPool = TrackUtils.deduplicateTracks(likedTracks + recentTracks + allTracks)
        val seedNames = (
            userSelectedArtists +
                (recentTracks + likedTracks).map { TrackUtils.extractPrimaryArtist(it.artist) }
            )
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.equals("Featured", true) && !it.equals("Unknown Artist", true) }
            .distinctBy { it.lowercase() }

        // Synchronously find verified catalog peers matching the same genres as user's top artists
        val seedGenres = seedNames.take(3).mapNotNull { name ->
            ArtistRepository.findVerifiedSummary(name)?.genre?.lowercase()
        }
        val genreTokens = seedGenres.flatMap { it.split("/", ",", " ") }.map { it.trim() }.filter { it.length >= 3 }.toSet()
        val peerCatalogArtists = if (genreTokens.isNotEmpty()) {
            ArtistRepository.verifiedCatalog.filter { summary ->
                seedNames.none { it.equals(summary.name, ignoreCase = true) } &&
                    genreTokens.any { tok -> summary.genre.lowercase().contains(tok) }
            }.map { it.name }
        } else {
            spotlightArtists.map { it.name }
        }

        val chartArtistNames = if (seedNames.isEmpty()) {
            allTracks.map { TrackUtils.extractPrimaryArtist(it.artist) }
                .filter { it.isNotBlank() }
                .distinctBy { it.lowercase() }
        } else emptyList()

        val orderedNames = (seedNames + peerCatalogArtists + chartArtistNames)
            .distinctBy { it.lowercase() }
            .take(8)

        orderedNames.map { artistName ->
            val summary = ArtistRepository.findVerifiedSummary(artistName)
            val validPic = summary?.imageUrl?.takeIf { ArtistRepository.isValidArtistImageUrl(it) }
                ?: personalPool.firstOrNull { it.artist.contains(artistName, ignoreCase = true) && it.artworkUrl.isNotBlank() }?.artworkUrl
                ?: ""
            SpotlightArtist(name = artistName, imageUrl = validPic, genre = summary?.genre ?: "Artist")
        }
    }

    // 6. Trending today tracks
    val trendingTodayTracks = remember(allTracks) {
        allTracks
    }

    // 7. Favorites to revisit tracks (strictly pulls user's actual liked tracks, hides if empty)
    val favoriteTracks = remember(likedTracks) {
        if (likedTracks.isNotEmpty()) likedTracks.shuffled(java.util.Random(42)).take(8) else emptyList()
    }

    var showMoreAlbumsSheet by rememberSaveable { mutableStateOf(false) }

    // 8. Albums for you items
    val albums = remember(allTracks, albumsForYou) {
        if (albumsForYou.isNotEmpty()) {
            albumsForYou
        } else {
            listOf(
                EditorialAlbum(
                    title = "Brahmastra",
                    subtitle = "Pritam • 2022",
                    artist = "Pritam",
                    year = "2022",
                    artworkUrl = "https://c.saavncdn.com/871/Brahmastra-Original-Motion-Picture-Soundtrack-Hindi-2022-20221006155213-500x500.jpg",
                    sampleTrack = allTracks.firstOrNull { it.album.contains("Brahmastra", ignoreCase = true) } ?: allTracks.first()
                ),
                EditorialAlbum(
                    title = "G.O.A.T.",
                    subtitle = "Diljit Dosanjh • 2020",
                    artist = "Diljit Dosanjh",
                    year = "2020",
                    browseId = "MPREb_grVglC0todv",
                    artworkUrl = "https://c.saavncdn.com/597/G-O-A-T-Punjabi-2020-20240708055140-500x500.jpg",
                    sampleTrack = allTracks.firstOrNull { it.album.contains("G.O.A.T", ignoreCase = true) } ?: allTracks.getOrElse(1) { allTracks.first() }
                ),
                EditorialAlbum(
                    title = "Bad Newz",
                    subtitle = "Karan Aujla • 2024",
                    artist = "Karan Aujla",
                    year = "2024",
                    artworkUrl = "https://c.saavncdn.com/992/Bad-Newz-Hindi-2024-20250730113701-500x500.jpg",
                    sampleTrack = allTracks.firstOrNull { it.album.contains("Bad Newz", ignoreCase = true) } ?: allTracks.getOrElse(2) { allTracks.first() }
                ),
                EditorialAlbum(
                    title = "Winning Speech",
                    subtitle = "Karan Aujla • 2024",
                    artist = "Karan Aujla",
                    year = "2024",
                    artworkUrl = "https://c.saavncdn.com/089/Winning-Speech-Punjabi-2024-20260626013220-500x500.jpg",
                    sampleTrack = allTracks.firstOrNull { it.album.contains("Winning", ignoreCase = true) } ?: allTracks.getOrElse(3) { allTracks.first() }
                ),
                EditorialAlbum(
                    title = "MoonChild Era",
                    subtitle = "Diljit Dosanjh • 2021",
                    artist = "Diljit Dosanjh",
                    year = "2021",
                    browseId = "MPREb_hv8LEmvUqnE",
                    artworkUrl = "https://c.saavncdn.com/209/MoonChild-Era-Punjabi-2021-20240715073449-500x500.jpg",
                    sampleTrack = allTracks.firstOrNull { it.album.contains("MoonChild", ignoreCase = true) } ?: allTracks.getOrElse(4) { allTracks.first() }
                ),
                EditorialAlbum(
                    title = "Aashiqui 2",
                    subtitle = "Mithoon • 2013",
                    artist = "Mithoon",
                    year = "2013",
                    artworkUrl = "https://c.saavncdn.com/430/Aashiqui-2-Hindi-2013-500x500.jpg",
                    sampleTrack = allTracks.firstOrNull { it.album.contains("Aashiqui", ignoreCase = true) } ?: allTracks.first()
                )
            )
        }
    }

    // 9. New releases tracks
    val newReleasesTracks = remember(allTracks) {
        allTracks.takeLast(8).ifEmpty { allTracks }
    }

    if (allTracks.isEmpty() && isHomeLoading) {
        HomeScreenSkeleton(
            contentPadding = contentPadding,
            modifier = modifier
        )
        return
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(AmoledBlack)
    ) {
        // ── Scrolling Content (Passes smoothly underneath Crystal Header) ────
        val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

        // Pull-to-refresh setup
        val pullState = rememberPullToRefreshState()
        val hapticPtr = LocalHapticFeedback.current
        var hapticFired by remember { mutableStateOf(false) }
        LaunchedEffect(pullState.distanceFraction) {
            if (pullState.distanceFraction >= 1f && !hapticFired) {
                hapticPtr.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                hapticFired = true
            }
            if (pullState.distanceFraction < 0.5f) hapticFired = false
        }

        val lazyListState = rememberLazyListState()
        val crystalHazeState = remember { HazeState() }
        val isHeaderScrolled by remember {
            derivedStateOf {
                lazyListState.firstVisibleItemIndex > 0 || lazyListState.firstVisibleItemScrollOffset > 12
            }
        }

        PullToRefreshBox(
            isRefreshing = isRefreshingHome,
            onRefresh = onRefreshHome,
            state = pullState,
            modifier = Modifier
                .fillMaxSize()
                .haze(state = crystalHazeState),
            indicator = {
                PullToRefreshDefaults.Indicator(
                    state = pullState,
                    isRefreshing = isRefreshingHome,
                    containerColor = Color(0xFF1E1E1E),
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = statusBarTop + 64.dp)
                )
            }
        ) {
        LazyColumn(
            state = lazyListState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = statusBarTop + 64.dp,
                bottom = contentPadding.calculateBottomPadding()
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {

            // ── Dynamic Greeting & Date Row (on pure #000000 black) ────
            item(key = "home_greeting", contentType = "greeting") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = greeting,
                        style = MaterialTheme.typography.headlineLarge.copy(
                            fontFamily = VybeDisplayFontFamily,
                            fontWeight = FontWeight.Bold,
                            fontSize = 30.sp,
                            letterSpacing = 0.3.sp,
                            color = Color.White
                        )
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = liveDate,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            color = Color(0xFF8E8E8E),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 1.4.sp
                        )
                    )
                }
            }

            // ── Hero Container: Vybe Flow (top 26.dp, bottom 8.dp) ────
            item(key = "home_vybe_flow", contentType = "vybe_flow") {
                VybeFlowHeroCard(
                    artworkUrl = dailyHeroPosterUrl,
                    onPlayClick = {
                        onPlayVybeFlow()
                    },
                    shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp, bottomStart = 8.dp, bottomEnd = 8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp)
                )
            }

            // ── Section 1: Quick picks ────
            item(key = "home_quick_picks", contentType = "carousel_section") {
                val quickPicksListState = rememberAutoResetLazyListState(
                    firstItemKey = quickPicksTracks.firstOrNull()?.id,
                    refreshTrigger = heroRefreshKey
                )
                val cleanSeedArtist = selectedArtist.trim()
                val quickPicksSubtitle = if (cleanSeedArtist.isNotBlank() && !cleanSeedArtist.equals("Featured", ignoreCase = true)) {
                    "Because you listen to $cleanSeedArtist"
                } else {
                    "Popular picks to get you started"
                }
                HomeGroupedSection(
                    title = "Quick picks",
                    subtitle = quickPicksSubtitle,
                    shape = RoundedCornerShape(8.dp),
                    showShuffleIcon = true,
                    showPlayAll = true,
                    onShuffleClick = { onPlayTracks(quickPicksTracks, true) },
                    onPlayAllClick = { onPlayTracks(quickPicksTracks, false) }
                ) {
                    LazyRow(
                        state = quickPicksListState,
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(quickPicksTracks, key = { "qp_${it.id}" }, contentType = { "track_card" }) { track ->
                            val isCurrent = currentTrack?.id == track.id
                            EditorialCard(
                                artworkUrl = track.artworkUrl,
                                title = track.title,
                                subtitle = track.artist,
                                showPlayOverlay = true,
                                isPlaying = isPlaying && isCurrent,
                                onClick = { onTrackClick(track, quickPicksTracks) },
                                onPlayOverlayClick = { onTrackClick(track, quickPicksTracks) }
                            )
                        }
                    }
                }
            }

            // ── Section 1.5: Dynamic Personalized Genre Recommendations (1-line marquee header, zero pill tags) ────
            if (homeSmartRecommendation.tracks.isNotEmpty()) {
                item(key = "home_smart_genre_recs", contentType = "smart_genre_section") {
                    val smartRecListState = rememberAutoResetLazyListState(
                        firstItemKey = homeSmartRecommendation.tracks.firstOrNull()?.id,
                        refreshTrigger = heroRefreshKey
                    )
                    val recTitle = if (homeSmartRecommendation.activeGenre.isNotBlank()) {
                        "Because you listen to ${homeSmartRecommendation.activeGenre}"
                    } else {
                        "Picked for your vibe"
                    }
                    HomeGroupedSection(
                        title = recTitle,
                        subtitle = "Tailored to your listening taste",
                        singleLineMarquee = true,
                        shape = RoundedCornerShape(8.dp),
                        showShuffleIcon = true,
                        showPlayAll = true,
                        onShuffleClick = { onPlayTracks(homeSmartRecommendation.tracks, true) },
                        onPlayAllClick = { onPlayTracks(homeSmartRecommendation.tracks, false) }
                    ) {
                        LazyRow(
                            state = smartRecListState,
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(
                                items = homeSmartRecommendation.tracks,
                                key = { "smart_${it.id}" },
                                contentType = { "track_card" }
                            ) { track ->
                                val isCurrent = currentTrack?.id == track.id
                                EditorialCard(
                                    artworkUrl = track.artworkUrl,
                                    title = track.title,
                                    subtitle = track.artist,
                                    showPlayOverlay = true,
                                    isPlaying = isPlaying && isCurrent,
                                    onClick = { onTrackClick(track, homeSmartRecommendation.tracks) },
                                    onPlayOverlayClick = { onTrackClick(track, homeSmartRecommendation.tracks) }
                                )
                            }
                        }
                    }
                }
            }

            // ── Section 2: Fresh finds ────
            if (freshFindsTracks.isNotEmpty()) {
                item(key = "home_fresh_finds", contentType = "carousel_section") {
                    val freshFindsListState = rememberAutoResetLazyListState(
                        firstItemKey = freshFindsTracks.firstOrNull()?.id,
                        refreshTrigger = heroRefreshKey
                    )
                    HomeGroupedSection(
                        title = "Fresh finds",
                        subtitle = "New unheard tracks tailored to your taste",
                        shape = RoundedCornerShape(8.dp),
                        showShuffleIcon = true,
                        showPlayAll = true,
                        onShuffleClick = { onPlayTracks(freshFindsTracks, true) },
                        onPlayAllClick = { onPlayTracks(freshFindsTracks, false) }
                    ) {
                        LazyRow(
                            state = freshFindsListState,
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(freshFindsTracks, key = { "ff_${it.id}" }, contentType = { "track_card" }) { track ->
                                val isCurrent = currentTrack?.id == track.id
                                EditorialCard(
                                    artworkUrl = track.artworkUrl,
                                    title = track.title,
                                    subtitle = track.artist,
                                    badgeText = "NEW",
                                    showPlayOverlay = true,
                                    isPlaying = isPlaying && isCurrent,
                                    onClick = { onTrackClick(track, freshFindsTracks) },
                                    onPlayOverlayClick = { onTrackClick(track, freshFindsTracks) }
                                )
                            }
                        }
                    }
                }
            }

            // ── Section 3: Jump back in (only when user has >= 2 real played history tracks) ────
            if (jumpBackInTracks.size >= 2) {
                item(key = "home_jump_back_in", contentType = "carousel_section") {
                    val jumpBackInListState = rememberAutoResetLazyListState(
                        firstItemKey = jumpBackInTracks.firstOrNull()?.id,
                        refreshTrigger = heroRefreshKey
                    )
                    HomeGroupedSection(
                        title = "Jump back in",
                        subtitle = "From your listening history",
                        shape = RoundedCornerShape(8.dp),
                        showPlayAll = true,
                        onPlayAllClick = { onPlayTracks(jumpBackInTracks, false) }
                    ) {
                        LazyRow(
                            state = jumpBackInListState,
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(jumpBackInTracks, key = { "jbi_${it.id}" }, contentType = { "track_card" }) { track ->
                                val isCurrent = currentTrack?.id == track.id
                                EditorialCard(
                                    artworkUrl = track.artworkUrl,
                                    title = track.title,
                                    subtitle = track.artist,
                                    showPlayOverlay = true,
                                    isPlaying = isPlaying && isCurrent,
                                    onClick = { onTrackClick(track, jumpBackInTracks) },
                                    onPlayOverlayClick = { onTrackClick(track, jumpBackInTracks) },
                                    onOptionClick = { onTrackOptionClick(track) }
                                )
                            }
                        }
                    }
                }
            }

            // ── Section 4: Mixes to explore ────
            item(key = "home_mixes", contentType = "carousel_section") {
                val mixesListState = rememberAutoResetLazyListState(
                    firstItemKey = mixes.firstOrNull()?.title,
                    refreshTrigger = heroRefreshKey
                )
                HomeGroupedSection(
                    title = "Mixes to explore",
                    subtitle = "Familiar favorites, fresh combinations...",
                    shape = RoundedCornerShape(8.dp),
                    showShufflePill = true,
                    onShuffleClick = {
                        val allMixTracks = mixes.flatMap { it.tracks }
                        onPlayTracks(allMixTracks, true)
                    }
                ) {
                    LazyRow(
                        state = mixesListState,
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(mixes, key = { "mix_${it.title}" }, contentType = { "mix_card" }) { mix ->
                            val firstTrack = mix.tracks.firstOrNull() ?: allTracks.first()
                            val isCurrent = currentTrack?.id == firstTrack.id
                            EditorialCard(
                                artworkUrl = mix.artworkUrl,
                                title = mix.title,
                                subtitle = mix.subtitle,
                                badgeText = "((o)) MIX",
                                showPlayOverlay = true,
                                isPlaying = isPlaying && isCurrent,
                                onClick = { onPlayTracks(mix.tracks, false) },
                                onPlayOverlayClick = { onPlayTracks(mix.tracks, false) }
                            )
                        }
                    }
                }
            }

            // ── Artist Spotlight Card (Swipeable Top 5 Pager) ────
            if (activeSpotlightArtists.isNotEmpty()) {
                item(key = "home_spotlight", contentType = "spotlight") {
                    ArtistSpotlightCard(
                        artists = activeSpotlightArtists,
                        onPlayArtistClick = { artist -> onOpenArtistDetail(artist.name, true) },
                        onViewArtistClick = { artist -> onOpenArtistDetail(artist.name, false) },
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                    )
                }
            }

            // ── Section 5: Artists for you ────
            if (homeArtistsForYou.isNotEmpty()) {
                item(key = "home_artists_for_you", contentType = "carousel_section") {
                    val artistsListState = rememberAutoResetLazyListState(
                        firstItemKey = homeArtistsForYou.firstOrNull()?.name,
                        refreshTrigger = heroRefreshKey
                    )
                    HomeGroupedSection(
                        title = "Artists for you",
                        subtitle = "Verified artists • Tap card for profile, tap play for radio queue",
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        LazyRow(
                            state = artistsListState,
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            items(homeArtistsForYou, key = { "art_${it.name}" }, contentType = { "artist_card" }) { artist ->
                                ArtistCircleCard(
                                    artist = artist,
                                    onArtistClick = {
                                        onOpenArtistDetail(artist.name, false)
                                    },
                                    onPlayRadioClick = {
                                        onOpenArtistDetail(artist.name, true)
                                    }
                                )
                            }
                        }
                    }
                }
            }

            // ── Section 5.5: Songs by Followed Artists (Pure #121212 3-row horizontal snap grid) ────
            if (followedArtists.isNotEmpty() && followedArtistsTracks.isNotEmpty()) {
                item(key = "home_followed_artists_songs", contentType = "followed_artists_section") {
                    val configuration = LocalConfiguration.current
                    val columnWidth = (configuration.screenWidthDp.dp * 0.84f).coerceIn(280.dp, 360.dp)
                    val columns = remember(followedArtistsTracks) {
                        val capped = followedArtistsTracks.take(12)
                        val usable = if (capped.size >= 3) (capped.size / 3) * 3 else capped.size
                        capped.take(usable).chunked(3)
                    }
                    val followedListState = rememberAutoResetLazyListState(
                        firstItemKey = "${columns.firstOrNull()?.firstOrNull()?.id}_${followedArtistsTracks.size}",
                        refreshTrigger = heroRefreshKey
                    )
                    val snapFling = rememberSnapFlingBehavior(lazyListState = followedListState)

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF121212))
                            .padding(top = 16.dp, bottom = 18.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp)
                            ) {
                                Text(
                                    text = "Songs by Followed Artists",
                                    color = PureWhite,
                                    fontSize = 21.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = (-0.3).sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Clip,
                                    modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE)
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "Fresh picks from artists you follow",
                                    color = Color(0xFF8E8E8E),
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF1C1C1C))
                                    .bouncyClickable(pressedScale = 0.88f) {
                                        VybeHaptics.click(context)
                                        onPlayTracks(followedArtistsTracks, true)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Shuffle,
                                    contentDescription = "Shuffle followed artists",
                                    tint = PureWhite,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        LazyRow(
                            state = followedListState,
                            flingBehavior = snapFling,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clipToBounds(),
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(
                                items = columns,
                                key = { col -> "fa_col_${col.firstOrNull()?.id ?: col.hashCode()}" },
                                contentType = { "followed_artists_col" }
                            ) { columnTracks ->
                                Column(
                                    modifier = Modifier.width(columnWidth),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    columnTracks.forEach { track ->
                                        val isCurrent = currentTrack?.id == track.id
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .bouncyClickable(pressedScale = 0.98f) {
                                                        VybeHaptics.click(context)
                                                        onTrackClick(track, followedArtistsTracks)
                                                    },
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                VybeTrackArtwork(
                                                    track = track,
                                                    modifier = Modifier.size(54.dp),
                                                    shape = RoundedCornerShape(8.dp),
                                                    targetSizePx = 160
                                                )
                                                Spacer(modifier = Modifier.width(12.dp))
                                                Column(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .padding(end = 6.dp)
                                                ) {
                                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                                        Text(
                                                            text = track.title,
                                                            color = PureWhite,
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
                                                        text = track.artist,
                                                        color = Color(0xFF8E8E8E),
                                                        fontSize = 13.sp,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .size(38.dp)
                                                    .clip(CircleShape)
                                                    .bouncyClickable(pressedScale = 0.88f) {
                                                        VybeHaptics.click(context)
                                                        onTrackOptionClick(track)
                                                    },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.MoreVert,
                                                    contentDescription = "Options",
                                                    tint = Color(0xFFB3B3B3),
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ── Section 6: Trending today ────
            item(key = "home_trending", contentType = "carousel_section") {
                val trendingListState = rememberAutoResetLazyListState(
                    firstItemKey = trendingTodayTracks.firstOrNull()?.id,
                    refreshTrigger = heroRefreshKey
                )
                HomeGroupedSection(
                    title = "Trending today",
                    subtitle = "Most played tracks worldwide right now",
                    shape = RoundedCornerShape(8.dp),
                    showShuffleIcon = true,
                    showPlayAll = true,
                    onShuffleClick = { onPlayTracks(trendingTodayTracks, true) },
                    onPlayAllClick = { onPlayTracks(trendingTodayTracks, false) }
                ) {
                    LazyRow(
                        state = trendingListState,
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(trendingTodayTracks, key = { "tt_${it.id}" }, contentType = { "track_card" }) { track ->
                            val isCurrent = currentTrack?.id == track.id
                            EditorialCard(
                                artworkUrl = track.artworkUrl,
                                title = track.title,
                                subtitle = track.artist,
                                showPlayOverlay = true,
                                isPlaying = isPlaying && isCurrent,
                                onClick = { onTrackClick(track, trendingTodayTracks) },
                                onPlayOverlayClick = { onTrackClick(track, trendingTodayTracks) }
                            )
                        }
                    }
                }
            }

            // ── Section 7: Favorites to revisit ────
            if (favoriteTracks.isNotEmpty()) {
                item(key = "home_favorites", contentType = "carousel_section") {
                    val favoritesListState = rememberAutoResetLazyListState(
                        firstItemKey = favoriteTracks.firstOrNull()?.id,
                        refreshTrigger = heroRefreshKey
                    )
                    val favCountText = if (likedTracks.isNotEmpty()) "${likedTracks.size}" else "${favoriteTrackIds.size}"
                    HomeGroupedSection(
                        title = "Favorites to revisit",
                        subtitle = "From your $favCountText liked tracks",
                        shape = RoundedCornerShape(8.dp),
                        showPlayAll = true,
                        onPlayAllClick = { onPlayTracks(favoriteTracks, false) }
                    ) {
                        LazyRow(
                            state = favoritesListState,
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(favoriteTracks, key = { "fav_${it.id}" }, contentType = { "track_card" }) { track ->
                                val isCurrent = currentTrack?.id == track.id
                                EditorialCard(
                                    artworkUrl = track.artworkUrl,
                                    title = track.title,
                                    subtitle = track.artist,
                                    showPlayOverlay = true,
                                    isPlaying = isPlaying && isCurrent,
                                    onClick = { onTrackClick(track, favoriteTracks) },
                                    onPlayOverlayClick = { onTrackClick(track, favoriteTracks) }
                                )
                            }
                        }
                    }
                }
            }

            // ── Section 8: Albums for you ────
            item(key = "home_albums", contentType = "carousel_section") {
                val albumsListState = rememberAutoResetLazyListState(
                    firstItemKey = albums.firstOrNull()?.title,
                    refreshTrigger = heroRefreshKey
                )
                HomeGroupedSection(
                    title = "Albums for you",
                    subtitle = "Original Master Studio Artwork",
                    shape = RoundedCornerShape(8.dp),
                    showMorePill = true,
                    onMoreClick = { showMoreAlbumsSheet = true }
                ) {
                    LazyRow(
                        state = albumsListState,
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(albums, key = { "alb_${it.title}" }, contentType = { "album_card" }) { album ->
                            EditorialCard(
                                artworkUrl = album.artworkUrl,
                                title = album.title,
                                subtitle = album.subtitle,
                                showPlayOverlay = false, // NO play overlay on artwork
                                onClick = {
                                    onAlbumClick(album.browseId, album.title, album.artist, album.artworkUrl, album.year)
                                }
                            )
                        }
                    }
                }
            }

            // ── Section 9: New releases (Bottom-most Container: top 8.dp, bottom 26.dp) ────
            item(key = "home_new_releases", contentType = "carousel_section") {
                val newReleasesListState = rememberAutoResetLazyListState(
                    firstItemKey = newReleasesTracks.firstOrNull()?.id,
                    refreshTrigger = heroRefreshKey
                )
                HomeGroupedSection(
                    title = "New releases",
                    subtitle = "Fresh drops and new albums",
                    shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 26.dp, bottomEnd = 26.dp),
                    showPlayAll = true,
                    onPlayAllClick = { onPlayTracks(newReleasesTracks, false) }
                ) {
                    LazyRow(
                        state = newReleasesListState,
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(newReleasesTracks, key = { "nr_${it.id}" }, contentType = { "track_card" }) { track ->
                            val isCurrent = currentTrack?.id == track.id
                            EditorialCard(
                                artworkUrl = track.artworkUrl,
                                title = track.title,
                                subtitle = track.artist,
                                badgeText = "NEW",
                                showPlayOverlay = true,
                                isPlaying = isPlaying && isCurrent,
                                onClick = { onTrackClick(track, newReleasesTracks) },
                                onPlayOverlayClick = { onTrackClick(track, newReleasesTracks) }
                            )
                        }
                    }
                }
            }

            // ── Bottom Footer ────────────────────────────────────────────────
            item(key = "home_footer", contentType = "footer") {
                val formattedTime = remember {
                    try {
                        val cal = Calendar.getInstance()
                        val hour = cal.get(Calendar.HOUR)
                        val displayHour = if (hour == 0) 12 else hour
                        val minute = String.format("%02d", cal.get(Calendar.MINUTE))
                        val amPm = if (cal.get(Calendar.AM_PM) == Calendar.AM) "AM" else "PM"
                        "$displayHour:$minute $amPm"
                    } catch (e: Exception) {
                        "2:00 PM"
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp, bottom = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "♪  Updated $formattedTime • Made for you from your taste",
                        style = MaterialTheme.typography.bodySmall.copy(
                            color = Color(0xFF757575),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 0.2.sp
                        ),
                        textAlign = TextAlign.Center
                    )
                }

                Spacer(modifier = Modifier.height(160.dp))
            }
        }
        } // end PullToRefreshBox

        // ── Single Source-of-Truth Crystal Glass Header ──
        VybeCrystalHeader(
            title = "Home",
            isScrolled = isHeaderScrolled,
            hazeState = crystalHazeState,
            onSearchClick = onSearchClick,
            onProfileClick = onProfileClick,
            userPhotoUrl = userPhotoUrl,
            modifier = Modifier.align(Alignment.TopCenter)
        )
    }

    if (showMoreAlbumsSheet) {
        val albumSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showMoreAlbumsSheet = false },
            sheetState = albumSheetState,
            containerColor = Color(0xFF141414),
            tonalElevation = 0.dp,
            scrimColor = Color.Black.copy(alpha = 0.65f),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            dragHandle = {
                Box(
                    modifier = Modifier
                        .padding(vertical = 12.dp)
                        .width(36.dp)
                        .height(4.dp)
                        .background(Color.White.copy(alpha = 0.2f), RoundedCornerShape(2.dp))
                )
            }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 32.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Albums for you",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            text = "Original Master Studio Artwork",
                            fontSize = 13.sp,
                            color = Color.White.copy(alpha = 0.6f)
                        )
                    }
                }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 540.dp)
                ) {
                    items(albums, key = { "more_alb_${it.title}" }, contentType = { "album_card" }) { album ->
                        EditorialCard(
                            artworkUrl = album.artworkUrl,
                            title = album.title,
                            subtitle = album.subtitle,
                            showPlayOverlay = false,
                            fixedWidth = null,
                            onClick = {
                                showMoreAlbumsSheet = false
                                onAlbumClick(album.browseId, album.title, album.artist, album.artworkUrl, album.year)
                            }
                        )
                    }
                }
            }
        }
    }
}

// ── Auto-Reset Horizontal Carousel State Helper ─────────────────────────────

@Composable
private fun rememberAutoResetLazyListState(
    firstItemKey: Any?,
    refreshTrigger: Any? = Unit
): LazyListState {
    val listState = rememberLazyListState()
    var hasUserManuallyScrolled by remember { mutableStateOf(false) }

    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                hasUserManuallyScrolled = true
            }
        }
    }

    LaunchedEffect(refreshTrigger) {
        hasUserManuallyScrolled = false
        withFrameNanos { }
        if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
            listState.scrollToItem(0, 0)
        }
    }

    LaunchedEffect(firstItemKey) {
        if (!hasUserManuallyScrolled) {
            withFrameNanos { }
            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) {
                listState.scrollToItem(0, 0)
            }
        }
    }

    LaunchedEffect(listState) {
        snapshotFlow {
            Pair(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        }.collect { (index, offset) ->
            if (!hasUserManuallyScrolled && (index > 0 || offset > 0)) {
                withFrameNanos { }
                if (!hasUserManuallyScrolled && (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0)) {
                    listState.scrollToItem(0, 0)
                }
            }
        }
    }

    return listState
}

// ── Grouped Container Surface ────────────────────────────────────────────────

@Composable
private fun HomeGroupedSection(
    title: String,
    subtitle: String,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(8.dp),
    containerColor: Color = Color(0xFF121212),
    onShuffleClick: (() -> Unit)? = null,
    onPlayAllClick: (() -> Unit)? = null,
    onMoreClick: (() -> Unit)? = null,
    showShuffleIcon: Boolean = false,
    showPlayAll: Boolean = false,
    showShufflePill: Boolean = false,
    showMorePill: Boolean = false,
    singleLineMarquee: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (containerColor != Color.Transparent) {
                    Modifier
                        .padding(horizontal = 12.dp)
                        .clip(shape)
                        .background(containerColor)
                } else {
                    Modifier
                }
            )
            .padding(top = 16.dp, bottom = 18.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            SectionHeader(
                title = title,
                subtitle = subtitle,
                onShuffleClick = onShuffleClick,
                onPlayAllClick = onPlayAllClick,
                onMoreClick = onMoreClick,
                showShuffleIcon = showShuffleIcon,
                showPlayAll = showPlayAll,
                showShufflePill = showShufflePill,
                showMorePill = showMorePill,
                singleLineMarquee = singleLineMarquee,
                modifier = Modifier.padding(bottom = 12.dp)
            )
            content()
        }
    }
}

// ── 'VYBE FLOW' Hero Editorial Card ─────────────────────────────────────────

@Composable
private fun VybeFlowHeroCard(
    artworkUrl: String,
    onPlayClick: () -> Unit,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp, bottomStart = 8.dp, bottomEnd = 8.dp),
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(245.dp)
            .clip(shape)
            .background(Color(0xFF121212))
    ) {
        // 1. Atmospheric, rich artwork backdrop (clearly visible & moody)
        AsyncImage(
            model = ImageRequest.Builder(LocalContext.current)
                .data(artworkUrl)
                .crossfade(true)
                .build(),
            contentDescription = "Vybe Flow Poster",
            contentScale = ContentScale.Crop,
            alpha = 0.82f,
            modifier = Modifier.fillMaxSize()
        )

        // 2. Soft bottom scrim maxing around 0.68f (keeps artwork visible, never crushed to black)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Black.copy(alpha = 0.12f),
                        0.48f to Color.Black.copy(alpha = 0.36f),
                        1.0f to Color.Black.copy(alpha = 0.68f)
                    )
                )
        )

        // 3. Soft left-to-right readability vignette maxing around 0.62f
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0.0f to Color.Black.copy(alpha = 0.62f),
                        0.55f to Color.Black.copy(alpha = 0.28f),
                        1.0f to Color.Transparent
                    )
                )
        )

        // 4. Sleek Editorial Hierarchy
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.Top,
            horizontalAlignment = Alignment.Start
        ) {
            // Top Badge: Sleek borderless smoky translucent pill
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.14f))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.88f),
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = "MADE FOR YOU",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.2.sp,
                    color = Color.White.copy(alpha = 0.90f)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Title (12.dp below badge): Wide geometric display styling
            Text(
                text = "Vybe Flow",
                style = MaterialTheme.typography.headlineLarge.copy(
                    fontFamily = VybeDisplayFontFamily,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    letterSpacing = 0.2.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(8.dp))

            // Subtitle (8.dp below title)
            Text(
                text = "An endless stream shaped by your taste",
                fontSize = 14.sp,
                fontWeight = FontWeight.Normal,
                color = Color(0xFFD6D6D6),
                letterSpacing = 0.1.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.height(22.dp))

            // Pure Crisp White Play Pill (#FFFFFF background with pure Color.Black icon & text)
            Box(
                modifier = Modifier
                    .height(44.dp)
                    .clip(CircleShape)
                    .background(Color.White)
                    .bouncyClickable(pressedScale = 0.92f, onClick = onPlayClick)
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = "Play",
                        tint = Color.Black,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Play",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.Black
                    )
                }
            }
        }
    }
}

// ── Reusable Component 1: SectionHeader ──────────────────────────────────────

@Composable
private fun SectionHeader(
    title: String,
    subtitle: String,
    onShuffleClick: (() -> Unit)? = null,
    onPlayAllClick: (() -> Unit)? = null,
    onMoreClick: (() -> Unit)? = null,
    showShuffleIcon: Boolean = false,
    showPlayAll: Boolean = false,
    showShufflePill: Boolean = false,
    showMorePill: Boolean = false,
    singleLineMarquee: Boolean = false,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 20.sp,
                    letterSpacing = (-0.3).sp,
                    color = PureWhite
                ),
                maxLines = 1,
                softWrap = false,
                overflow = if (singleLineMarquee) TextOverflow.Clip else TextOverflow.Ellipsis,
                modifier = if (singleLineMarquee) Modifier.basicMarquee(iterations = Int.MAX_VALUE) else Modifier
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = Color(0xFF8E8E93),
                    fontSize = 12.5.sp,
                    letterSpacing = 0.1.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Right side controls (spaced 8.dp apart, borderless dark #1E1E22 buttons)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Circular Shuffle button (36.dp, #1E1E22)
            if (showShuffleIcon) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1C1C1C))
                        .bouncyClickable(pressedScale = 0.88f) { onShuffleClick?.invoke() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Shuffle,
                        contentDescription = "Shuffle",
                        tint = PureWhite,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            // Pill Play all button
            if (showPlayAll) {
                Box(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFF1C1C1C))
                        .bouncyClickable(pressedScale = 0.90f) { onPlayAllClick?.invoke() }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = "Play all",
                            tint = PureWhite,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Play all",
                            color = PureWhite,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Pill Shuffle button
            if (showShufflePill) {
                Box(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFF1C1C1C))
                        .bouncyClickable(pressedScale = 0.90f) { onShuffleClick?.invoke() }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shuffle,
                            contentDescription = "Shuffle",
                            tint = PureWhite,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = "Shuffle",
                            color = PureWhite,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Pill More button
            if (showMorePill) {
                Box(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFF1C1C1C))
                        .bouncyClickable(pressedScale = 0.90f) { onMoreClick?.invoke() }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "More",
                            color = PureWhite,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = "More",
                            tint = PureWhite,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
            }
        }
    }
}

// ── Reusable Component 2: EditorialCard ──────────────────────────────────────

@Composable
private fun EditorialCard(
    artworkUrl: String,
    title: String,
    subtitle: String,
    badgeText: String? = null,
    showPlayOverlay: Boolean = true,
    isPlaying: Boolean = false,
    onClick: () -> Unit,
    onPlayOverlayClick: (() -> Unit)? = null,
    onOptionClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    fixedWidth: androidx.compose.ui.unit.Dp? = 156.dp
) {
    val cardContext = LocalContext.current
    Column(
        modifier = modifier
            .then(if (fixedWidth != null) Modifier.width(fixedWidth) else Modifier.fillMaxWidth())
            .bouncyClickable(pressedScale = 0.96f) {
                VybeHaptics.click(cardContext)
                onClick()
            }
    ) {
        // Rounded square artwork (13.dp corners, zero borders)
        Box(
            modifier = Modifier
                .then(if (fixedWidth != null) Modifier.size(fixedWidth) else Modifier.fillMaxWidth().aspectRatio(1f))
                .shadow(
                    elevation = 10.dp,
                    shape = RoundedCornerShape(13.dp),
                    ambientColor = Color.Black,
                    spotColor = Color.Black
                )
                .clip(RoundedCornerShape(13.dp))
                .background(Color(0xFF161616))
        ) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(artworkUrl)
                    .crossfade(200)
                    .build(),
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )

            // Optional top-left translucent dark pill badge ("NEW" or "((o)) MIX")
            if (!badgeText.isNullOrEmpty()) {
                Box(
                    modifier = Modifier
                        .padding(8.dp)
                        .align(Alignment.TopStart)
                        .clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = badgeText,
                        color = PureWhite,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.3.sp
                    )
                }
            }

            // Optional top-right circular 3-dots menu button (28.dp)
            if (onOptionClick != null) {
                Box(
                    modifier = Modifier
                        .padding(6.dp)
                        .align(Alignment.TopEnd)
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.62f))
                        .bouncyClickable(pressedScale = 0.85f) {
                            VybeHaptics.click(cardContext)
                            onOptionClick()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = "More options",
                        tint = PureWhite,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            // Optional bottom-right circular dark translucent button (38.dp, #000000 at 60% alpha)
            if (showPlayOverlay) {
                Box(
                    modifier = Modifier
                        .padding(8.dp)
                        .align(Alignment.BottomEnd)
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.60f))
                        .bouncyClickable(pressedScale = 0.85f) {
                            (onPlayOverlayClick ?: onClick).invoke()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (isPlaying) {
                        MiniEqualizerBars(
                            modifier = Modifier
                                .size(width = 16.dp, height = 14.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.PlayArrow,
                            contentDescription = "Play",
                            tint = PureWhite,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Below artwork: bold white title (14.5.sp, 1 line ellipsis) + muted grey artist/subtitle (12.5.sp, 1 line ellipsis)
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 14.5.sp,
                color = PureWhite
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 12.5.sp,
                color = Color(0xFF8E8E93)
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

// ── Reusable Component 3: ArtistCircleCard ───────────────────────────────────

@Composable
private fun ArtistCircleCard(
    artist: SpotlightArtist,
    onArtistClick: () -> Unit,
    onPlayRadioClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .width(136.dp)
            .bouncyClickable(pressedScale = 0.96f, onClick = onArtistClick),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(136.dp)
                .shadow(
                    elevation = 14.dp,
                    shape = CircleShape,
                    ambientColor = Color.Black,
                    spotColor = Color.Black
                )
        ) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(artist.imageUrl)
                    .crossfade(200)
                    .build(),
                contentDescription = artist.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
            )

            // Small dark translucent flame badge at bottom-left
            Box(
                modifier = Modifier
                    .padding(start = 4.dp, bottom = 4.dp)
                    .align(Alignment.BottomStart)
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.65f)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "🔥",
                    fontSize = 15.sp
                )
            }

            // Solid white circular Play button (38.dp, black play triangle) at bottom-right
            Box(
                modifier = Modifier
                    .padding(end = 4.dp, bottom = 4.dp)
                    .align(Alignment.BottomEnd)
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(PureWhite)
                    .bouncyClickable(pressedScale = 0.84f, onClick = onPlayRadioClick),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = "Play Artist Radio",
                    tint = AmoledBlack,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Centered bold white artist name below
        Text(
            text = artist.name,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 14.5.sp,
                color = PureWhite
            ),
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
