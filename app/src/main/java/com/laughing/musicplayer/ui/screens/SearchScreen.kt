package com.laughing.musicplayer.ui.screens

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.model.UnifiedSearchTab
import com.laughing.musicplayer.data.youtube.YouTubeCollectionResult
import com.laughing.musicplayer.data.youtube.YouTubeExploreMood
import com.laughing.musicplayer.data.youtube.YouTubeSearchTab
import com.laughing.musicplayer.ui.components.AddToPlaylistDialog
import com.laughing.musicplayer.ui.components.AppleCard
import com.laughing.musicplayer.ui.components.ArtworkImage
import com.laughing.musicplayer.ui.components.LocalMiniPlayerBottomClearance
import com.laughing.musicplayer.ui.components.TrackRowItem
import com.laughing.musicplayer.ui.components.appleFilterChipBorder
import com.laughing.musicplayer.ui.components.appleFilterChipColors
import com.laughing.musicplayer.ui.components.appleOutlinedTextFieldColors
import com.laughing.musicplayer.ui.theme.LocalMusicPlayerColors
import com.laughing.musicplayer.ui.viewmodel.MusicPlayerViewModel

@Composable
fun SearchScreen(
    viewModel: MusicPlayerViewModel,
    onOpenPlaylist: (YouTubeCollectionResult) -> Unit = {}
) {
    val colors = LocalMusicPlayerColors.current
    val searchState by viewModel.unifiedSearchState.collectAsStateWithLifecycle()
    val exploreState by viewModel.exploreState.collectAsStateWithLifecycle()
    val playback by viewModel.playbackState.collectAsStateWithLifecycle()

    // Local TextFieldValue keeps IME composition & cursor selection isolated from ViewModel flows and survives rotation
    var textFieldValue by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(searchState.query))
    }

    val voiceSearchLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (spoken.isNotBlank()) {
                textFieldValue = TextFieldValue(
                    text = spoken,
                    selection = TextRange(spoken.length)
                )
                viewModel.submitUnifiedSearch(spoken)
            }
        }
    }

    LaunchedEffect(textFieldValue.text) {
        if (textFieldValue.text != searchState.query) {
            viewModel.updateSearchQuery(textFieldValue.text)
        }
    }

    val isQueryBlank = textFieldValue.text.isBlank()
    val showExploreFeed = isQueryBlank &&
        (searchState.activeTab == UnifiedSearchTab.ALL || searchState.activeTab == UnifiedSearchTab.YOUTUBE_MUSIC)

    LaunchedEffect(showExploreFeed) {
        if (showExploreFeed) {
            viewModel.loadYouTubeExploreIfNeeded()
        }
    }

    val bottomClearance = LocalMiniPlayerBottomClearance.current

    val searchInputField: @Composable (Modifier) -> Unit = { inputModifier ->
        val placeholderText = when (searchState.activeTab) {
            UnifiedSearchTab.ALL -> "Tìm bài hát, remix, cover, Telegram & YouTube..."
            UnifiedSearchTab.OFFLINE -> "Tìm bài hát, nghệ sĩ, tên tệp Offline (không dấu)..."
            UnifiedSearchTab.TELEGRAM -> "Tìm nhạc, chủ đề Forum, kênh Telegram..."
            UnifiedSearchTab.YOUTUBE_MUSIC -> "Tìm nhạc, remix, cover, live, lofi trên YouTube..."
        }
        CompactSearchTextField(
            value = textFieldValue,
            onValueChange = { textFieldValue = it },
            placeholderText = placeholderText,
            accentColor = colors.accent,
            textColor = colors.textPrimary,
            onClear = {
                textFieldValue = TextFieldValue("")
                viewModel.updateSearchQuery("")
            },
            onVoiceClick = {
                try {
                    voiceSearchLauncher.launch(buildVoiceSearchIntent())
                } catch (_: ActivityNotFoundException) {
                    viewModel.postToast("Thiết bị không hỗ trợ nhập giọng nói")
                } catch (_: SecurityException) {
                    viewModel.postToast("Thiết bị không hỗ trợ nhập giọng nói")
                }
            },
            onSubmitSearch = {
                viewModel.updateSearchQuery(textFieldValue.text)
                viewModel.submitUnifiedSearch()
            },
            modifier = inputModifier
        )
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .testTag("search_screen")
    ) {
        val isLandscape = maxWidth >= 600.dp || (maxWidth > maxHeight && maxHeight < 520.dp)
        val isCompactHeight = maxWidth > maxHeight && maxHeight < 560.dp
        val useCompactRows = isCompactHeight || (maxWidth > maxHeight)

        Column(modifier = Modifier.fillMaxSize()) {
            // Pinned compact Explore header + slim search bar + horizontally scrollable 30dp source filter strip
            Column(
                modifier = Modifier.padding(
                    horizontal = if (isCompactHeight) 12.dp else 16.dp,
                    vertical = if (isCompactHeight) 4.dp else if (isLandscape) 6.dp else 8.dp
                ),
                verticalArrangement = Arrangement.spacedBy(
                    if (isCompactHeight) 4.dp else 6.dp
                )
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (showExploreFeed) "Khám phá" else "Tìm kiếm",
                        style = when {
                            isCompactHeight -> MaterialTheme.typography.titleLarge
                            isLandscape -> MaterialTheme.typography.headlineSmall
                            else -> MaterialTheme.typography.headlineMedium
                        },
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                        maxLines = 1
                    )
                    if (isLandscape) {
                        searchInputField(
                            Modifier
                                .weight(1f)
                                .widthIn(max = 520.dp)
                        )
                        if (searchState.activeTab == UnifiedSearchTab.YOUTUBE_MUSIC) {
                            Button(
                                onClick = {
                                    viewModel.updateSearchQuery(textFieldValue.text)
                                    viewModel.submitUnifiedSearch()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
                                shape = RoundedCornerShape(14.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .heightIn(min = 38.dp)
                                    .testTag("yt_search_submit")
                            ) {
                                Text("Tìm", maxLines = 1, softWrap = false)
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                    if (showExploreFeed) {
                        IconButton(
                            onClick = { viewModel.loadYouTubeExploreIfNeeded(forceRefresh = true) },
                            enabled = !exploreState.isLoading,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("explore_refresh_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = "Làm mới Khám phá",
                                tint = colors.textSecondary
                            )
                        }
                    }
                }

                if (!isLandscape) {
                    searchInputField(Modifier.fillMaxWidth())
                }

                // Unified Search Tabs: [Tất cả] | [Thư viện Offline] | [Telegram] | [YouTube Music]
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 32.dp) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(if (isCompactHeight) 6.dp else 8.dp),
                        modifier = Modifier.testTag("unified_search_tabs")
                    ) {
                        items(items = UnifiedSearchTab.entries, key = { it.name }) { tab ->
                            val selected = searchState.activeTab == tab
                            FilterChip(
                                selected = selected,
                                onClick = { viewModel.selectSearchTab(tab) },
                                label = {
                                    val countSuffix = when (tab) {
                                        UnifiedSearchTab.OFFLINE -> " (${searchState.offlineResults.size})"
                                        UnifiedSearchTab.TELEGRAM -> " (${searchState.telegramResults.size})"
                                        UnifiedSearchTab.YOUTUBE_MUSIC -> if (searchState.youtubeTracks.isNotEmpty() && !isQueryBlank) " (${searchState.youtubeTracks.size})" else ""
                                        UnifiedSearchTab.ALL -> ""
                                    }
                                    Text(
                                        text = "${tab.labelVi}$countSuffix",
                                        style = MaterialTheme.typography.labelMedium,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                },
                                colors = appleFilterChipColors(),
                                border = appleFilterChipBorder(selected),
                                modifier = Modifier
                                    .height(30.dp)
                                    .testTag("search_tab_${tab.name.lowercase()}")
                            )
                        }
                    }
                }

                if (searchState.activeTab == UnifiedSearchTab.YOUTUBE_MUSIC) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 32.dp) {
                            LazyRow(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(if (isCompactHeight) 6.dp else 8.dp)
                            ) {
                                items(items = YouTubeSearchTab.entries, key = { it.name }) { subTab ->
                                    val selectedSub = searchState.youtubeSubTab == subTab
                                    FilterChip(
                                        selected = selectedSub,
                                        onClick = { viewModel.selectSearchYouTubeSubTab(subTab) },
                                        label = {
                                            Text(
                                                text = subTab.labelVi,
                                                style = MaterialTheme.typography.labelMedium,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        },
                                        colors = appleFilterChipColors(),
                                        border = appleFilterChipBorder(selectedSub),
                                        modifier = Modifier.height(30.dp)
                                    )
                                }
                            }
                        }
                        if (!isLandscape) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Button(
                                onClick = {
                                    viewModel.updateSearchQuery(textFieldValue.text)
                                    viewModel.submitUnifiedSearch()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
                                shape = RoundedCornerShape(14.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                modifier = Modifier
                                    .heightIn(min = 34.dp)
                                    .testTag("yt_search_submit")
                            ) {
                                Text("Tìm", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(if (showExploreFeed) "explore_feed_list" else "search_results_list"),
                contentPadding = PaddingValues(top = if (isCompactHeight) 0.dp else 4.dp, bottom = bottomClearance),
                verticalArrangement = Arrangement.spacedBy(0.dp)
            ) {
                if (isQueryBlank && searchState.searchHistory.isNotEmpty()) {
                    item(key = "search_history_section") {
                        SearchHistorySection(
                            history = searchState.searchHistory,
                            compact = isCompactHeight,
                            onSelectQuery = { entry ->
                                textFieldValue = TextFieldValue(
                                    text = entry,
                                    selection = TextRange(entry.length)
                                )
                                viewModel.selectSearchHistoryItem(entry)
                            },
                            onRemoveQuery = { entry -> viewModel.removeSearchHistoryItem(entry) },
                            onClearAll = { viewModel.clearSearchHistory() }
                        )
                    }
                }

                if (!isQueryBlank && (searchState.isLoadingSuggestions || searchState.searchSuggestions.isNotEmpty())) {
                    item(key = "search_suggestions_section") {
                        SearchSuggestionsSection(
                            suggestions = searchState.searchSuggestions,
                            isLoading = searchState.isLoadingSuggestions,
                            compact = isCompactHeight,
                            onSelectSuggestion = { suggestion ->
                                textFieldValue = TextFieldValue(
                                    text = suggestion,
                                    selection = TextRange(suggestion.length)
                                )
                                viewModel.selectSearchSuggestion(suggestion)
                            }
                        )
                    }
                }
                if (showExploreFeed) {
                    item(key = "explore_moods_header") {
                        ExploreSectionHeader(
                            title = "Tâm trạng & Thể loại",
                            actionLabel = if (exploreState.selectedMood != null) "Tất cả" else null,
                            onAction = if (exploreState.selectedMood != null) {
                                { viewModel.selectExploreMood(null) }
                            } else null
                        )
                    }

                    item(key = "explore_moods_chips") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.testTag("explore_moods_row")
                        ) {
                            items(items = YouTubeExploreMood.entries, key = { it.name }) { mood ->
                                val selected = exploreState.selectedMood == mood
                                FilterChip(
                                    selected = selected,
                                    onClick = { viewModel.selectExploreMood(mood) },
                                    label = { Text(mood.labelVi) },
                                    colors = appleFilterChipColors(),
                                    border = appleFilterChipBorder(selected),
                                    modifier = Modifier.testTag("explore_mood_${mood.name.lowercase()}")
                                )
                            }
                        }
                    }

                val selectedMood = exploreState.selectedMood
                if (selectedMood != null) {
                    if (exploreState.isLoadingMood) {
                        item(key = "mood_loading") {
                            ExploreLoadingRow("Đang tải chủ đề ${selectedMood.labelVi}...")
                        }
                    } else if (exploreState.moodError != null && exploreState.moodTracks.isEmpty() && exploreState.moodPlaylists.isEmpty()) {
                        item(key = "mood_error") {
                            ExploreErrorCard(
                                message = exploreState.moodError ?: "Không thể tải chủ đề",
                                onRetry = {
                                    viewModel.selectExploreMood(null)
                                    viewModel.selectExploreMood(selectedMood)
                                }
                            )
                        }
                    } else {
                        if (exploreState.moodPlaylists.isNotEmpty()) {
                            item(key = "mood_playlists_header") {
                                ExploreSectionHeader(title = "Playlist ${selectedMood.labelVi}")
                            }
                            item(key = "mood_playlists_row") {
                                ExploreCollectionRow(
                                    items = exploreState.moodPlaylists,
                                    onOpenPlaylist = onOpenPlaylist
                                )
                            }
                        }
                        if (exploreState.moodTracks.isNotEmpty()) {
                            item(key = "mood_tracks_header") {
                                ExploreSectionHeader(
                                    title = "Bài hát ${selectedMood.labelVi}",
                                    actionLabel = "Phát tất cả",
                                    onAction = {
                                        viewModel.playTrack(exploreState.moodTracks.first(), exploreState.moodTracks)
                                    }
                                )
                            }
                            items(exploreState.moodTracks, key = { "mood_tr_${it.id}" }, contentType = { "track_row" }) { track ->
                                UnifiedTrackRow(
                                    track = track,
                                    currentTrackId = playback.currentTrack?.id,
                                    queueContext = exploreState.moodTracks,
                                    viewModel = viewModel,
                    compact = useCompactRows,
                    modifier = Modifier.animateItem()
                )
            }
        }
    }
    } else {
        if (exploreState.isLoading &&
            exploreState.featuredPlaylists.isEmpty() &&
            exploreState.chartTracks.isEmpty() &&
            exploreState.trendingTracks.isEmpty()
        ) {
            item(key = "explore_loading") {
                ExploreLoadingRow("Đang tải Khám phá YouTube...")
            }
        } else if (exploreState.errorMessage != null &&
            exploreState.featuredPlaylists.isEmpty() &&
            exploreState.chartTracks.isEmpty() &&
            exploreState.trendingTracks.isEmpty()
        ) {
            item(key = "explore_error") {
                ExploreErrorCard(
                    message = exploreState.errorMessage ?: "Không thể tải Khám phá YouTube",
                    onRetry = { viewModel.loadYouTubeExploreIfNeeded(forceRefresh = true) }
                )
            }
        }

        if (exploreState.featuredPlaylists.isNotEmpty()) {
            item(key = "explore_playlists_header") {
                ExploreSectionHeader(title = "Playlist nổi bật", compact = useCompactRows)
            }
            item(key = "explore_playlists_row") {
                ExploreCollectionRow(
                    items = exploreState.featuredPlaylists,
                    onOpenPlaylist = onOpenPlaylist
                )
            }
        }

        if (exploreState.newReleases.isNotEmpty()) {
            item(key = "explore_releases_header") {
                ExploreSectionHeader(title = "Phát hành mới", compact = useCompactRows)
            }
            item(key = "explore_releases_row") {
                ExploreCollectionRow(
                    items = exploreState.newReleases,
                    onOpenPlaylist = onOpenPlaylist
                )
            }
        }

        if (exploreState.chartTracks.isNotEmpty()) {
            item(key = "explore_charts_header") {
                ExploreSectionHeader(
                    title = "Bảng xếp hạng",
                    actionLabel = "Phát tất cả",
                    compact = useCompactRows,
                    onAction = {
                        viewModel.playTrack(exploreState.chartTracks.first(), exploreState.chartTracks)
                    }
                )
            }
            items(exploreState.chartTracks, key = { "exp_chart_${it.id}" }, contentType = { "track_row" }) { track ->
                UnifiedTrackRow(
                    track = track,
                    currentTrackId = playback.currentTrack?.id,
                    queueContext = exploreState.chartTracks,
                    viewModel = viewModel,
                    compact = useCompactRows,
                    modifier = Modifier.animateItem()
                )
            }
        }

        if (exploreState.trendingTracks.isNotEmpty()) {
            item(key = "explore_trending_header") {
                ExploreSectionHeader(
                    title = "Thịnh hành",
                    actionLabel = "Phát tất cả",
                    compact = useCompactRows,
                    onAction = {
                        viewModel.playTrack(exploreState.trendingTracks.first(), exploreState.trendingTracks)
                    }
                )
            }
            items(exploreState.trendingTracks, key = { "exp_trend_${it.id}" }, contentType = { "track_row" }) { track ->
                UnifiedTrackRow(
                    track = track,
                    currentTrackId = playback.currentTrack?.id,
                    queueContext = exploreState.trendingTracks,
                    viewModel = viewModel,
                    compact = useCompactRows,
                    modifier = Modifier.animateItem()
                )
            }
        }
    }
} else {
    val showOffline = searchState.activeTab == UnifiedSearchTab.ALL ||
        searchState.activeTab == UnifiedSearchTab.OFFLINE
    val showTelegram = searchState.activeTab == UnifiedSearchTab.ALL ||
        searchState.activeTab == UnifiedSearchTab.TELEGRAM
    val showYouTube = searchState.activeTab == UnifiedSearchTab.ALL ||
        searchState.activeTab == UnifiedSearchTab.YOUTUBE_MUSIC

    if (showOffline && searchState.offlineResults.isNotEmpty()) {
        item(key = "header_offline") {
            SearchGroupHeader(
                title = "Thư viện Offline",
                count = searchState.offlineResults.size,
                compact = useCompactRows
            )
        }
        items(searchState.offlineResults, key = { "off_${it.id}" }, contentType = { "track_row" }) { track ->
            UnifiedTrackRow(
                track = track,
                currentTrackId = playback.currentTrack?.id,
                queueContext = searchState.offlineResults,
                viewModel = viewModel,
                compact = useCompactRows,
                modifier = Modifier.animateItem()
            )
        }
    }

    if (showTelegram && searchState.telegramResults.isNotEmpty()) {
        item(key = "header_telegram") {
            SearchGroupHeader(
                title = "Telegram",
                count = searchState.telegramResults.size,
                compact = useCompactRows
            )
        }
        items(searchState.telegramResults, key = { "tg_${it.id}" }, contentType = { "track_row" }) { track ->
            UnifiedTrackRow(
                track = track,
                currentTrackId = playback.currentTrack?.id,
                queueContext = searchState.telegramResults,
                viewModel = viewModel,
                compact = useCompactRows,
                modifier = Modifier.animateItem()
            )
        }
    }

    if (showYouTube) {
        if (searchState.isSearchingYouTube) {
            item(key = "yt_loading") {
                ExploreLoadingRow("Đang tìm trên YouTube...")
            }
        }
        searchState.youtubeError?.let { err ->
            if (searchState.activeTab == UnifiedSearchTab.YOUTUBE_MUSIC || searchState.query.trim().length >= 2) {
                item(key = "yt_error") {
                    AppleCard(
                        cornerRadius = 18.dp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textPrimary,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            }
        }
        if (searchState.youtubeTracks.isNotEmpty()) {
            item(key = "header_youtube") {
                SearchGroupHeader(
                    title = "YouTube",
                    count = searchState.youtubeTracks.size,
                    compact = useCompactRows
                )
            }
            items(searchState.youtubeTracks, key = { "yt_${it.id}" }, contentType = { "track_row" }) { track ->
                UnifiedTrackRow(
                    track = track,
                    currentTrackId = playback.currentTrack?.id,
                    queueContext = searchState.youtubeTracks,
                    viewModel = viewModel,
                    onPlayOverride = { viewModel.playYouTubeSearchRadio(track) },
                    compact = useCompactRows,
                    modifier = Modifier.animateItem()
                )
            }
        }
                    if (searchState.youtubeCollections.isNotEmpty()) {
                        items(searchState.youtubeCollections, key = { "ytc_${it.id}" }, contentType = { "collection_card" }) { item ->
                            AppleCard(
                                cornerRadius = 18.dp,
                                onClick = { onOpenPlaylist(item) },
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    ArtworkImage(item.artworkUrl, item.title, Modifier.size(54.dp), 12.dp)
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(item.title, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(item.subtitle, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }

                val nothingVisible = (!showOffline || searchState.offlineResults.isEmpty()) &&
                    (!showTelegram || searchState.telegramResults.isEmpty()) &&
                    (!showYouTube || (searchState.youtubeTracks.isEmpty() && searchState.youtubeCollections.isEmpty() && !searchState.isSearchingYouTube))

                if (nothingVisible) {
                    item(key = "empty_search") {
                        AppleCard(
                            cornerRadius = 20.dp,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = if (searchState.query.isBlank()) {
                                        "Chưa có bài hát trong nguồn này"
                                    } else {
                                        "Không tìm thấy kết quả phù hợp"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.textPrimary
                                )
                                Text(
                                    text = "Hỗ trợ tìm tiếng Việt có/không dấu qua thư viện Offline, nguồn Telegram và YouTube Music.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.textSecondary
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
private fun ExploreSectionHeader(
    title: String,
    actionLabel: String? = null,
    compact: Boolean = false,
    onAction: (() -> Unit)? = null
) {
    val colors = LocalMusicPlayerColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = if (compact) 12.dp else 16.dp,
                end = 12.dp,
                top = if (compact) 6.dp else 14.dp,
                bottom = if (compact) 2.dp else 6.dp
            ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = colors.textPrimary
        )
        if (actionLabel != null && onAction != null) {
            TextButton(onClick = onAction) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp), tint = colors.accent)
                Spacer(modifier = Modifier.width(2.dp))
                Text(actionLabel, color = colors.accent, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun ExploreCollectionRow(
    items: List<YouTubeCollectionResult>,
    onOpenPlaylist: (YouTubeCollectionResult) -> Unit
) {
    val colors = LocalMusicPlayerColors.current
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(items, key = { "exp_col_${it.id}" }) { item ->
            Column(
                modifier = Modifier
                    .width(140.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onOpenPlaylist(item) }
                    .padding(bottom = 4.dp)
                    .testTag("explore_collection_${item.id.hashCode()}")
            ) {
                ArtworkImage(
                    artworkUri = item.artworkUrl,
                    contentDescription = item.title,
                    modifier = Modifier.size(140.dp),
                    cornerRadius = 14.dp
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = item.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun ExploreLoadingRow(message: String) {
    val colors = LocalMusicPlayerColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        CircularProgressIndicator(
            color = colors.accent,
            modifier = Modifier.size(22.dp),
            strokeWidth = 2.5.dp
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.textSecondary
        )
    }
}

@Composable
private fun ExploreErrorCard(
    message: String,
    onRetry: () -> Unit
) {
    val colors = LocalMusicPlayerColors.current
    AppleCard(
        cornerRadius = 18.dp,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textPrimary
            )
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text("Thử lại")
            }
        }
    }
}

@Composable
private fun SearchHistorySection(
    history: List<String>,
    compact: Boolean,
    onSelectQuery: (String) -> Unit,
    onRemoveQuery: (String) -> Unit,
    onClearAll: () -> Unit
) {
    val colors = LocalMusicPlayerColors.current
    AppleCard(
        cornerRadius = 18.dp,
        modifier = Modifier
            .padding(
                horizontal = if (compact) 12.dp else 16.dp,
                vertical = if (compact) 4.dp else 6.dp
            )
            .testTag("search_history_section")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 8.dp, top = if (compact) 4.dp else 8.dp, bottom = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.History,
                        contentDescription = null,
                        tint = colors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Tìm kiếm gần đây",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary
                    )
                }
                TextButton(
                    onClick = onClearAll,
                    modifier = Modifier.testTag("search_history_clear_all")
                ) {
                    Text("Xóa tất cả", color = colors.accent, style = MaterialTheme.typography.labelLarge)
                }
            }
            history.forEachIndexed { index, entry ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { onSelectQuery(entry) }
                        .padding(start = 14.dp, end = 4.dp)
                        .testTag("search_history_item_$index"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.History,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = entry,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { onRemoveQuery(entry) },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("search_history_delete_$index")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Xóa '$entry' khỏi lịch sử",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                if (index < history.lastIndex) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = colors.divider.copy(alpha = 0.45f),
                        modifier = Modifier.padding(horizontal = 14.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchSuggestionsSection(
    suggestions: List<String>,
    isLoading: Boolean,
    compact: Boolean,
    onSelectSuggestion: (String) -> Unit
) {
    val colors = LocalMusicPlayerColors.current
    AppleCard(
        cornerRadius = 18.dp,
        modifier = Modifier
            .padding(
                horizontal = if (compact) 12.dp else 16.dp,
                vertical = if (compact) 4.dp else 6.dp
            )
            .testTag("search_suggestions_section")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = if (compact) 6.dp else 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Gợi ý tìm kiếm",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = colors.textPrimary
                )
                if (isLoading) {
                    CircularProgressIndicator(
                        color = colors.accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier
                            .size(16.dp)
                            .testTag("search_suggestions_loading")
                    )
                }
            }
            suggestions.forEachIndexed { index, suggestion ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { onSelectSuggestion(suggestion) }
                        .padding(horizontal = 14.dp, vertical = if (compact) 4.dp else 6.dp)
                        .testTag("search_suggestion_item_$index"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = suggestion,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.CallMade,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                if (index < suggestions.lastIndex) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = colors.divider.copy(alpha = 0.45f),
                        modifier = Modifier.padding(horizontal = 14.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchGroupHeader(
    title: String,
    count: Int,
    compact: Boolean = false
) {
    val colors = LocalMusicPlayerColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = if (compact) 12.dp else 16.dp,
                end = if (compact) 12.dp else 16.dp,
                top = if (compact) 6.dp else 12.dp,
                bottom = if (compact) 2.dp else 4.dp
            ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = colors.textPrimary
        )
        Text(
            text = "$count kết quả",
            style = MaterialTheme.typography.labelMedium,
            color = colors.accent
        )
    }
}

@Composable
private fun UnifiedTrackRow(
    track: Track,
    currentTrackId: String?,
    queueContext: List<Track>,
    viewModel: MusicPlayerViewModel,
    onPlayOverride: (() -> Unit)? = null,
    compact: Boolean = false,
    modifier: Modifier = Modifier
) {
    var showAddToPlaylist by remember { mutableStateOf(false) }

    TrackRowItem(
        track = track,
        isCurrent = currentTrackId == track.id,
        onPlay = { onPlayOverride?.invoke() ?: viewModel.playTrack(track, queueContext) },
        onToggleFavorite = { viewModel.toggleFavorite(track) },
        onDownload = { viewModel.downloadTrack(track) },
        onAddToQueue = { viewModel.addToQueueNext(track) },
        onDeleteLocal = { viewModel.deleteLocalTrackOnly(track) },
        onAddToPlaylist = { showAddToPlaylist = true },
        compact = compact,
        modifier = modifier
    )

    if (showAddToPlaylist) {
        val playlists by viewModel.playlists.collectAsStateWithLifecycle()
        AddToPlaylistDialog(
            track = track,
            playlists = playlists,
            onDismiss = { showAddToPlaylist = false },
            onSelectPlaylist = { pl -> viewModel.addTrackToPlaylist(pl.id, track) },
            onCreateAndAdd = { name -> viewModel.createPlaylistAndAddTrack(name, track) }
        )
    }
}

internal fun buildVoiceSearchIntent(locale: Locale = Locale.getDefault()): Intent {
    return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
        putExtra(RecognizerIntent.EXTRA_PROMPT, "Nói tên bài hát hoặc nghệ sĩ...")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompactSearchTextField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    placeholderText: String,
    accentColor: Color,
    textColor: Color,
    onClear: () -> Unit,
    onVoiceClick: () -> Unit,
    onSubmitSearch: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val fieldColors = appleOutlinedTextFieldColors()
    val shape = RoundedCornerShape(16.dp)

    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .heightIn(min = 42.dp, max = 46.dp)
            .testTag("search_input"),
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = textColor),
        cursorBrush = SolidColor(accentColor),
        interactionSource = interactionSource,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSubmitSearch() }),
        decorationBox = { innerTextField ->
            OutlinedTextFieldDefaults.DecorationBox(
                value = value.text,
                innerTextField = innerTextField,
                enabled = true,
                singleLine = true,
                visualTransformation = VisualTransformation.None,
                interactionSource = interactionSource,
                placeholder = {
                    Text(
                        text = placeholderText,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                },
                trailingIcon = {
                    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 36.dp) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(end = 2.dp)
                        ) {
                            if (value.text.isNotEmpty()) {
                                IconButton(
                                    onClick = onClear,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .testTag("search_clear_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Clear,
                                        contentDescription = "Xóa",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            IconButton(
                                onClick = onVoiceClick,
                                modifier = Modifier
                                    .size(36.dp)
                                    .testTag("search_voice_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Mic,
                                    contentDescription = "Tìm kiếm bằng giọng nói",
                                    tint = accentColor,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                },
                colors = fieldColors,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                container = {
                    OutlinedTextFieldDefaults.Container(
                        enabled = true,
                        isError = false,
                        interactionSource = interactionSource,
                        colors = fieldColors,
                        shape = shape
                    )
                }
            )
        }
    )
}
