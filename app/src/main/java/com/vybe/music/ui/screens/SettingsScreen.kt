package com.vybe.music.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import com.vybe.music.BuildConfig
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import com.vybe.music.ui.components.VybeCrystalHeader
import com.vybe.music.ui.components.VybeTransparentGlassHeader
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.haze
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.vybe.music.ui.components.bouncyClickable
import com.vybe.music.viewmodel.PlayerViewModel


@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: PlayerViewModel,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    displayName: String = "Ayush Mahato",
    likedCount: Int = 0,
    playlistsCount: Int = 0,
    historyCount: Int = 0,
    streamingQuality: com.vybe.music.model.AudioQuality = com.vybe.music.model.AudioQuality.MAX,
    onQualitySelected: (com.vybe.music.model.AudioQuality) -> Unit = {},
    onUpdateDisplayName: (String) -> Unit = {},
    onOpenArtistDetail: (String) -> Unit = {},
    onNavigateToLibrary: () -> Unit = {}
) {
    val showAccountSyncByVm by viewModel.showAccountSync.collectAsState()
    var showAccountSyncScreen by rememberSaveable { mutableStateOf(false) }
    var activeSubScreen by rememberSaveable { mutableStateOf(SettingsSubScreen.NONE) }
    var showQualitySheet by remember { mutableStateOf(false) }
    var showFollowingSheet by remember { mutableStateOf(false) }

    val currentUser by viewModel.currentUser.collectAsState()
    val userPhotoUrl by viewModel.userPhotoUrl.collectAsState()
    val userEmail by viewModel.userEmail.collectAsState()
    val followedArtists by viewModel.followedArtists.collectAsState()
    val smartRec by viewModel.homeSmartRecommendation.collectAsState()
    val topGenre = remember(smartRec.topGenres) { smartRec.topGenres.firstOrNull().orEmpty() }

    val context = LocalContext.current
    val storage = remember { com.vybe.music.data.LocalMusicStorage(context) }

    // Reset any nested sub-screens whenever Settings is navigated to / opened
    LaunchedEffect(Unit) {
        showAccountSyncScreen = false
        activeSubScreen = SettingsSubScreen.NONE
        viewModel.closeAccountSync()
    }

    val handleBack = {
        if (activeSubScreen != SettingsSubScreen.NONE) {
            activeSubScreen = SettingsSubScreen.NONE
        } else if (showAccountSyncScreen || showAccountSyncByVm) {
            showAccountSyncScreen = false
            viewModel.closeAccountSync()
        } else {
            onBackClick()
        }
    }

    // Always register BackHandler at root so hardware/gesture Back from any subscreen pops back to main settings cleanly
    BackHandler(enabled = true, onBack = handleBack)

    if (showAccountSyncScreen || showAccountSyncByVm) {
        AccountCloudSyncScreen(
            viewModel = viewModel,
            onBackClick = {
                showAccountSyncScreen = false
                viewModel.closeAccountSync()
            },
            contentPadding = contentPadding,
            modifier = modifier
        )
        return
    }

    when (activeSubScreen) {
        SettingsSubScreen.AUDIO_PLAYBACK -> {
            AudioPlaybackScreen(
                currentQuality = streamingQuality,
                onQualitySelected = onQualitySelected,
                onBackClick = { activeSubScreen = SettingsSubScreen.NONE },
                contentPadding = contentPadding
            )
            return
        }
        SettingsSubScreen.STORAGE_DOWNLOADS -> {
            DataStorageScreen(
                storage = storage,
                onBackClick = { activeSubScreen = SettingsSubScreen.NONE },
                contentPadding = contentPadding
            )
            return
        }
        SettingsSubScreen.PERSONALIZATION -> {
            PersonalizationScreen(
                onNavigateToTaste = { viewModel.openTasteOnboarding() },
                onResetStats = { viewModel.resetListeningStatistics() },
                onBackClick = { activeSubScreen = SettingsSubScreen.NONE },
                contentPadding = contentPadding
            )
            return
        }
        SettingsSubScreen.ABOUT_SYSTEM -> {
            AboutSystemScreen(
                onBackClick = { activeSubScreen = SettingsSubScreen.NONE },
                contentPadding = contentPadding
            )
            return
        }
        else -> { /* Show main settings list */ }
    }

    var activeSheetTitle by remember { mutableStateOf<String?>(null) }
    var activeSheetDescription by remember { mutableStateOf<String?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF000000))
    ) {
        // ── Scrollable Settings Content (Passes smoothly underneath Crystal Header) ──
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                top = statusBarTop + 82.dp,
                bottom = contentPadding.calculateBottomPadding() + 24.dp
            )
        ) {
            // ── Section 1: Pure-AMOLED User Profile Grouped Card ──
            item(key = "settings_profile_header") {
                val resolvedName = (currentUser?.displayName ?: displayName).ifBlank { "VYBE Listener" }
                val initials = remember(resolvedName) {
                    resolvedName.trim()
                        .split(Regex("\\s+"))
                        .filter { it.isNotBlank() }
                        .take(2)
                        .mapNotNull { it.firstOrNull()?.uppercaseChar() }
                        .joinToString("")
                        .ifBlank { "V" }
                }
                val vibeLabel = if (topGenre.isNotBlank()) "✦ $topGenre" else "✦ VYBE Listener"
                val accountSubtitle = userEmail
                    ?: currentUser?.email
                    ?: if (currentUser != null) "Google Connected" else "Sign in to backup & sync"

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                ) {
                    // Upper Profile Block
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 8.dp, bottomEnd = 8.dp))
                            .background(Color(0xFF121212))
                            .bouncyClickable(pressedScale = 0.98f) {
                                showAccountSyncScreen = true
                            }
                            .padding(horizontal = 18.dp, vertical = 18.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // 60.dp circular user avatar (photo or crisp initials fallback)
                            if (!userPhotoUrl.isNullOrBlank()) {
                                AsyncImage(
                                    model = ImageRequest.Builder(LocalContext.current)
                                        .data(userPhotoUrl)
                                        .crossfade(true)
                                        .build(),
                                    contentDescription = resolvedName,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(60.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF1C1C1C))
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(60.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF1C1C1C)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = initials,
                                        fontSize = 20.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(16.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = resolvedName,
                                    fontSize = 21.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    text = accountSubtitle,
                                    fontSize = 12.5.sp,
                                    color = Color(0xFF9A9AA0),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(7.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(Color(0xFF1C1C1C))
                                            .padding(horizontal = 12.dp, vertical = 5.dp)
                                    ) {
                                        Text(
                                            text = vibeLabel,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = Color.White.copy(alpha = 0.90f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Text(
                                        text = "Cloud Sync ›",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color(0xFF9A9AA0)
                                    )
                                }
                            }
                        }

                        // Followed Artists Avatar Preview Strip (only when following >= 1 artist)
                        if (followedArtists.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(14.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xFF181818))
                                    .bouncyClickable(pressedScale = 0.98f) { showFollowingSheet = true }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val previewArtists = followedArtists.take(4)
                                Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
                                    previewArtists.forEach { fa ->
                                        Box(
                                            modifier = Modifier
                                                .size(26.dp)
                                                .clip(CircleShape)
                                                .background(Color(0xFF121212))
                                                .padding(2.dp)
                                                .clip(CircleShape)
                                                .background(Color(0xFF242424)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (fa.imageUrl.isNotBlank()) {
                                                AsyncImage(
                                                    model = ImageRequest.Builder(LocalContext.current)
                                                        .data(fa.imageUrl)
                                                        .crossfade(true)
                                                        .build(),
                                                    contentDescription = fa.name,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                            } else {
                                                Text(
                                                    text = fa.name.firstOrNull()?.uppercase() ?: "A",
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color.White
                                                )
                                            }
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "Following ${followedArtists.size} artist${if (followedArtists.size == 1) "" else "s"}",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFFB8B8BE),
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "›",
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFF8E8E93)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    // Joined 3-Column Metric Strip (Following | Liked | Playlists)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        // Tile 1: Following
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 24.dp, bottomEnd = 8.dp))
                                .background(Color(0xFF121212))
                                .bouncyClickable(pressedScale = 0.96f) { showFollowingSheet = true }
                                .padding(vertical = 14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "${followedArtists.size}",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum")
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Following",
                                fontSize = 12.sp,
                                color = Color(0xFF9A9AA0)
                            )
                        }

                        // Tile 2: Liked
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF121212))
                                .bouncyClickable(pressedScale = 0.96f) { onNavigateToLibrary() }
                                .padding(vertical = 14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "$likedCount",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum")
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Liked",
                                fontSize = 12.sp,
                                color = Color(0xFF9A9AA0)
                            )
                        }

                        // Tile 3: Playlists
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp, bottomStart = 8.dp, bottomEnd = 24.dp))
                                .background(Color(0xFF121212))
                                .bouncyClickable(pressedScale = 0.96f) { onNavigateToLibrary() }
                                .padding(vertical = 14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "$playlistsCount",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum")
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "Playlists",
                                fontSize = 12.sp,
                                color = Color(0xFF9A9AA0)
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(22.dp))
            }

            // ── Section 2: Playback & Audio ──
            item {
                SectionHeader(title = "Playback & Audio")
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    SettingsOptionCard(
                        icon = Icons.Default.GraphicEq,
                        title = "Audio Quality & Equalizer",
                        subtitle = "Streaming quality, hardware equalizer & sound",
                        index = 0,
                        total = 1,
                        onClick = {
                            activeSubScreen = SettingsSubScreen.AUDIO_PLAYBACK
                        }
                    )
                }
                Spacer(modifier = Modifier.height(22.dp))
            }

            // ── Section 3: Storage & Personalization ──
            item {
                SectionHeader(title = "Storage & Personalization")
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    SettingsOptionCard(
                        icon = Icons.Default.CloudQueue,
                        title = "Storage & Downloads",
                        subtitle = "Offline directory, Music/VYBE/, clear cache",
                        index = 0,
                        total = 2,
                        onClick = {
                            activeSubScreen = SettingsSubScreen.STORAGE_DOWNLOADS
                        }
                    )
                    SettingsOptionCard(
                        icon = Icons.Default.AutoAwesome,
                        title = "Personalization",
                        subtitle = "Taste profile, favorite artists & statistics",
                        index = 1,
                        total = 2,
                        onClick = {
                            activeSubScreen = SettingsSubScreen.PERSONALIZATION
                        }
                    )
                }
                Spacer(modifier = Modifier.height(22.dp))
            }

            // ── Section 4: About VYBE ──
            item {
                SectionHeader(title = "About")
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    SettingsOptionCard(
                        icon = Icons.Default.Info,
                        title = "About VYBE",
                        subtitle = "v${BuildConfig.VERSION_NAME} • MIT License, GitHub",
                        index = 0,
                        total = 1,
                        onClick = {
                            activeSubScreen = SettingsSubScreen.ABOUT_SYSTEM
                        }
                    )
                }
                Spacer(modifier = Modifier.height(22.dp))
            }
        }

        // ── Single Source-of-Truth Crystal-Clear Zero-Blur Header ──
        VybeCrystalHeader(
            title = "Settings",
            showBackButton = true,
            onBackClick = handleBack,
            modifier = Modifier.align(Alignment.TopCenter)
        )
    }

    // Modal Sheet for Audio Quality Selection
    if (showQualitySheet) {
        ModalBottomSheet(
            onDismissRequest = { showQualitySheet = false },
            sheetState = sheetState,
            containerColor = Color(0xFF141414),
            tonalElevation = 0.dp,
            scrimColor = Color.Black.copy(alpha = 0.65f),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 22.dp, vertical = 12.dp)
                    .padding(bottom = 36.dp)
            ) {
                Text(
                    text = "Streaming Audio Quality",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Select default audio resolution for all playback streams",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Normal,
                    color = Color(0xFF8E8E93)
                )

                Spacer(modifier = Modifier.height(18.dp))

                com.vybe.music.model.AudioQuality.values().forEach { quality ->
                    val isSelected = quality == streamingQuality
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 5.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (isSelected) Color(0xFF222222) else Color(0xFF1A1A1A))
                            .clickable {
                                onQualitySelected(quality)
                                showQualitySheet = false
                            }
                            .padding(horizontal = 18.dp, vertical = 14.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = quality.title,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = quality.subtitle,
                                    fontSize = 12.5.sp,
                                    color = if (isSelected) Color.White.copy(alpha = 0.85f) else Color(0xFF8E8E93)
                                )
                            }
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = "Selected",
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Modal Sheet for Settings Item Details
    if (activeSheetTitle != null) {
        ModalBottomSheet(
            onDismissRequest = { activeSheetTitle = null },
            sheetState = sheetState,
            containerColor = Color(0xFF141414),
            tonalElevation = 0.dp,
            scrimColor = Color.Black.copy(alpha = 0.65f),
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 16.dp)
                    .padding(bottom = 36.dp)
            ) {
                Text(
                    text = activeSheetTitle.orEmpty(),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = activeSheetDescription.orEmpty(),
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Normal,
                    color = Color(0xFFC7C7CC),
                    lineHeight = 22.sp
                )
                Spacer(modifier = Modifier.height(24.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(CircleShape)
                        .background(Color(0xFF262626))
                        .clickable { activeSheetTitle = null }
                        .padding(vertical = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Close",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                }
            }
        }
    }

    // Interactive Following Artists Bottom Sheet
    if (showFollowingSheet) {
        val followingSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showFollowingSheet = false },
            sheetState = followingSheetState,
            containerColor = Color(0xFF0E0E0E),
            tonalElevation = 0.dp,
            scrimColor = Color.Black.copy(alpha = 0.72f),
            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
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
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Following",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color(0xFF1C1C1C))
                            .padding(horizontal = 10.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = "${followedArtists.size}",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (followedArtists.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color(0xFF121212))
                            .padding(horizontal = 20.dp, vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "No artists followed yet",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Follow artists from their profile page to see their latest tracks on Home",
                            fontSize = 13.sp,
                            color = Color(0xFF9A9AA0),
                            textAlign = TextAlign.Center
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(360.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(
                            items = followedArtists,
                            key = { it.id },
                            contentType = { "followed_artist_row" }
                        ) { artist ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(Color(0xFF121212))
                                    .bouncyClickable(pressedScale = 0.98f) {
                                        showFollowingSheet = false
                                        onOpenArtistDetail(artist.name)
                                    }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (artist.imageUrl.isNotBlank()) {
                                    AsyncImage(
                                        model = ImageRequest.Builder(LocalContext.current)
                                            .data(artist.imageUrl)
                                            .crossfade(true)
                                            .build(),
                                        contentDescription = artist.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFF1C1C1C))
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFF1C1C1C)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Person,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.width(12.dp))

                                Text(
                                    text = artist.name,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )

                                Spacer(modifier = Modifier.width(8.dp))

                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(Color(0xFF1C1C1C))
                                        .bouncyClickable(pressedScale = 0.92f) {
                                            viewModel.toggleFollowArtist(artist.name, artist.imageUrl, artist.id)
                                        }
                                        .padding(horizontal = 14.dp, vertical = 7.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "Following",
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White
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

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        color = Color(0xFF9E9E9E),
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = 20.dp, bottom = 10.dp)
    )
}

@Composable
private fun SettingsOptionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    index: Int,
    total: Int,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(getGroupedCardShape(index, total))
            .background(Color(0xFF141414))
            .bouncyClickable(pressedScale = 0.97f, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 15.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 44.dp × 44.dp dark rounded icon tile (#1F1F1F, RoundedCornerShape(14.dp))
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF1F1F1F)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }

            Spacer(modifier = Modifier.width(14.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Normal,
                    color = Color(0xFF9E9E9E),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = Color(0xFF9E9E9E),
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
