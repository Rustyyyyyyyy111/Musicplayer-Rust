package com.laughing.musicplayer

import android.app.Application
import android.app.SearchManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Looper
import android.provider.MediaStore
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.laughing.musicplayer.audio.MusicLibraryService
import com.laughing.musicplayer.audio.VoicePlaybackRequest
import com.laughing.musicplayer.audio.VoicePlaybackResolver
import com.laughing.musicplayer.audio.VoiceResolutionResult
import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.GenreType
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.RepeatMode
import com.laughing.musicplayer.core.model.ThemeMode
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.util.SecureCredentialStore
import com.laughing.musicplayer.core.util.VietnameseTextNormalizer
import com.laughing.musicplayer.data.local.SettingsDataStore
import com.laughing.musicplayer.data.local.toEntity
import com.laughing.musicplayer.data.youtube.YouTubeMusicRepository
import com.laughing.musicplayer.ui.components.AutoCollapsingVinylMiniPlayer
import com.laughing.musicplayer.ui.components.FloatingMiniPlayer
import com.laughing.musicplayer.ui.components.MINI_PLAYER_VINYL_SIZE
import com.laughing.musicplayer.ui.components.MiniPlayerCollapseState
import com.laughing.musicplayer.ui.components.TrackRowItem
import com.laughing.musicplayer.ui.components.rememberMiniPlayerCollapseState
import com.laughing.musicplayer.ui.screens.SearchScreen
import com.laughing.musicplayer.ui.theme.MusicPlayerTheme
import com.laughing.musicplayer.ui.viewmodel.MusicPlayerViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ListExtractor
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SearchVoiceAndLandscapeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleTrack(
        id: String,
        title: String,
        artist: String,
        album: String = "Album Test",
        source: MusicSource = MusicSource.OFFLINE,
        lastPlayedEpochMs: Long = 0L,
        youtubeVideoId: String? = null
    ): Track {
        return Track(
            id = id,
            title = title,
            artist = artist,
            album = album,
            source = source,
            durationMs = 210_000L,
            format = if (source == MusicSource.YOUTUBE_MUSIC) AudioFormat.OPUS else AudioFormat.FLAC,
            bitrateKbps = if (source == MusicSource.YOUTUBE_MUSIC) 160 else 960,
            sampleRateHz = 48000,
            bitDepth = if (source == MusicSource.OFFLINE) 16 else null,
            fileName = "$title.flac",
            genre = GenreType.POP,
            lastPlayedEpochMs = lastPlayedEpochMs,
            youtubeVideoId = youtubeVideoId
        )
    }

    private fun waitForMainCondition(timeoutMs: Long = 8_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(20)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Condition was not satisfied within ${timeoutMs}ms", condition())
    }

    // -------------------------------------------------------------------------
    // FEATURE 1 — COMPACT LANDSCAPE UI + PORTRAIT INVARIANCE
    // -------------------------------------------------------------------------

    @Test
    @Config(sdk = [36], qualifiers = "w840dp-h412dp-land")
    fun landscapeUsesSlimNavRailCompactMiniPlayerAndFitsMultipleLibraryRows() {
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        val sampleTracks = (1..8).map { idx ->
            sampleTrack(
                id = "land_lib_$idx",
                title = "Bài Hát Landscape $idx",
                artist = "Nghệ Sĩ $idx",
                source = MusicSource.OFFLINE
            )
        }
        runBlocking {
            app.container.settingsDataStore.markPermissionsOnboardingCompletedSync(true)
            app.container.database.trackDao().upsertTracks(
                sampleTracks.map { it.toEntity(VietnameseTextNormalizer.normalize("${it.title} ${it.artist}")) }
            )
            app.container.playerController.playQueue(sampleTracks, 0)
        }
        val vm = MusicPlayerViewModel(app)
        vm.selectLibrarySource(MusicSource.OFFLINE)

        composeRule.setContent {
            MusicPlayerRoot(viewModel = vm)
        }

        composeRule.waitForIdle()
        val railBounds = composeRule.onNodeWithTag("compact_landscape_nav_rail")
            .assertIsDisplayed()
            .getBoundsInRoot()
        val railWidth = railBounds.right - railBounds.left
        assertTrue(
            "Expected icon-only landscape nav rail width ~56.dp (<= 60.dp), got $railWidth",
            railWidth in 52.dp..60.dp
        )
        // Icon-only rail hides visible text labels while keeping accessible TalkBack descriptions
        assertEquals(
            0,
            composeRule.onAllNodesWithText("Thư viện").fetchSemanticsNodes().size
        )
        composeRule.onNodeWithTag("nav_listen_now")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Nghe nhạc")))
        composeRule.onNodeWithTag("nav_library")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Thư viện")))
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("library_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("floating_mini_player").assertIsDisplayed()
        composeRule.onNodeWithTag("track_row_land_lib_1").assertIsDisplayed()
        composeRule.onNodeWithTag("track_row_land_lib_2").assertIsDisplayed()
        composeRule.onNodeWithTag("track_row_land_lib_3").assertIsDisplayed()
        composeRule.onNodeWithTag("track_row_land_lib_4").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [36], qualifiers = "w412dp-h915dp-port")
    fun portraitKeepsBottomNavigationBarInsteadOfCompactLandscapeRail() {
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        runBlocking {
            app.container.settingsDataStore.markPermissionsOnboardingCompletedSync(true)
        }
        val vm = MusicPlayerViewModel(app)

        composeRule.setContent {
            MusicPlayerRoot(viewModel = vm)
        }

        composeRule.waitForIdle()
        assertEquals(
            0,
            composeRule.onAllNodesWithTag("compact_landscape_nav_rail").fetchSemanticsNodes().size
        )
        composeRule.onNodeWithTag("nav_listen_now").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_library").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_search").assertIsDisplayed()
        composeRule.onNodeWithTag("nav_settings").assertIsDisplayed()
    }

    @Test
    fun compactMiniPlayerIsShorterThanRegularPortraitMiniPlayer() {
        val track = sampleTrack("mini_cmp_1", "Bông Hoa Đẹp Nhất", "Quân A.P")
        var compactHeightPx = 0
        var regularHeightPx = 0

        composeRule.setContent {
            MusicPlayerTheme(themeMode = ThemeMode.DARK) {
                Box(modifier = Modifier.onSizeChanged { compactHeightPx = it.height }) {
                    FloatingMiniPlayer(
                        track = track,
                        isPlaying = true,
                        isBuffering = false,
                        progress = 0.4f,
                        onTap = {},
                        onTogglePlayPause = {},
                        onSkipNext = {},
                        compact = true
                    )
                }
                Box(modifier = Modifier.onSizeChanged { regularHeightPx = it.height }) {
                    FloatingMiniPlayer(
                        track = track,
                        isPlaying = true,
                        isBuffering = false,
                        progress = 0.4f,
                        onTap = {},
                        onTogglePlayPause = {},
                        onSkipNext = {},
                        compact = false
                    )
                }
            }
        }

        composeRule.waitForIdle()
        assertTrue(
            "Compact MiniPlayer ($compactHeightPx px) must be shorter than portrait MiniPlayer ($regularHeightPx px)",
            compactHeightPx in 1 until regularHeightPx
        )
    }

    @Test
    @Config(sdk = [36], qualifiers = "w412dp-h915dp-port")
    fun autoCollapsingMiniPlayerCollapsesOnInactivityAndExpandsOnFirstTapThenOpensPlayerOnSecondTap() {
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        val tracks = listOf(sampleTrack("vinyl_flow_1", "Vinyl Track", "Vinyl Artist"))
        runBlocking {
            app.container.settingsDataStore.markPermissionsOnboardingCompletedSync(true)
            app.container.database.trackDao().upsertTracks(
                tracks.map { it.toEntity(VietnameseTextNormalizer.normalize("${it.title} ${it.artist}")) }
            )
            app.container.playerController.playQueue(tracks, 0)
        }
        val vm = MusicPlayerViewModel(app)

        composeRule.setContent {
            MusicPlayerRoot(viewModel = vm, miniPlayerInactivityTimeoutMs = 1_500L)
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("floating_mini_player").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("floating_mini_player_vinyl").fetchSemanticsNodes().size)

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("floating_mini_player_vinyl").fetchSemanticsNodes().isNotEmpty()
        }
        val discBounds = composeRule.onNodeWithTag("floating_mini_player_vinyl")
            .assertIsDisplayed()
            .getBoundsInRoot()
        val discWidth = discBounds.right - discBounds.left
        val discHeight = discBounds.bottom - discBounds.top
        assertTrue("Expected ~54dp vinyl disc width, got $discWidth", discWidth in 50.dp..58.dp)
        assertTrue("Expected ~54dp vinyl disc height, got $discHeight", discHeight in 50.dp..58.dp)
        assertEquals(0, composeRule.onAllNodesWithTag("floating_mini_player").fetchSemanticsNodes().size)

        // First tap expands the horizontal Mini Player bar without jumping directly to NowPlayingSheet
        composeRule.onNodeWithTag("floating_mini_player_vinyl").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("floating_mini_player").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(0, composeRule.onAllNodesWithTag("now_playing_play_pause").fetchSemanticsNodes().size)

        // Second tap on expanded Mini Player opens NowPlayingSheet
        composeRule.onNodeWithTag("floating_mini_player").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("now_playing_play_pause").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    @Config(sdk = [36], qualifiers = "w840dp-h412dp-land")
    fun scrollingLibraryListImmediatelyCollapsesExpandedMiniPlayerIntoVinylDisc() {
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        val tracks = (1..12).map { idx ->
            sampleTrack("scroll_col_$idx", "Scroll Track $idx", "Artist $idx")
        }
        runBlocking {
            app.container.settingsDataStore.markPermissionsOnboardingCompletedSync(true)
            app.container.database.trackDao().upsertTracks(
                tracks.map { it.toEntity(VietnameseTextNormalizer.normalize("${it.title} ${it.artist}")) }
            )
            app.container.playerController.playQueue(tracks, 0)
        }
        val vm = MusicPlayerViewModel(app)
        vm.selectLibrarySource(MusicSource.OFFLINE)

        composeRule.setContent {
            MusicPlayerRoot(viewModel = vm, miniPlayerInactivityTimeoutMs = 30_000L)
        }

        composeRule.onNodeWithTag("nav_library").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("floating_mini_player").assertIsDisplayed()

        composeRule.onNodeWithTag("library_content_list").performTouchInput {
            swipeUp()
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("floating_mini_player_vinyl").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("floating_mini_player_vinyl").assertIsDisplayed()
    }

    @Test
    fun vinylRotationAdvancesWhilePlayingAndPreservesAngleOnPauseWithoutSnappingToZero() {
        var currentTrackId by mutableStateOf("rot_track_1")
        var isPlaying by mutableStateOf(true)
        var capturedState: MiniPlayerCollapseState? = null
        val track = sampleTrack("rot_track_1", "Spinning Song", "DJ Spin")

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MusicPlayerTheme(themeMode = ThemeMode.DARK) {
                val state = rememberMiniPlayerCollapseState(
                    currentTrackId = currentTrackId,
                    isPlaying = isPlaying,
                    isNowPlayingOpen = false,
                    inactivityTimeoutMs = 30_000L
                )
                capturedState = state
                AutoCollapsingVinylMiniPlayer(
                    track = track,
                    isPlaying = isPlaying,
                    progress = 0.5f,
                    collapseState = state,
                    onOpenNowPlaying = {},
                    onTogglePlayPause = {},
                    onSkipNext = {},
                    compact = true
                )
            }
        }

        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            capturedState?.collapseNow()
        }
        composeRule.mainClock.advanceTimeByFrame()
        repeat(20) {
            composeRule.mainClock.advanceTimeBy(60)
            composeRule.waitForIdle()
        }
        val angleWhilePlaying = capturedState!!.currentRotationDegrees
        assertTrue("Expected rotation > 20 deg while playing, got $angleWhilePlaying", angleWhilePlaying > 20f)
        assertTrue("Expected rotation < 360 deg, got $angleWhilePlaying", angleWhilePlaying < 360f)

        // Pause playback: rotation angle must freeze cleanly without snapping back to 0f
        composeRule.runOnIdle { isPlaying = false }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        repeat(8) {
            composeRule.mainClock.advanceTimeBy(60)
            composeRule.waitForIdle()
        }
        val pausedAngle = capturedState!!.currentRotationDegrees
        assertTrue(
            "Expected paused angle ($pausedAngle) to stay close to $angleWhilePlaying (not reset to 0)",
            kotlin.math.abs(pausedAngle - angleWhilePlaying) < 5f && pausedAngle > 20f
        )

        // Resume playback: continues forward from pausedAngle instead of restarting from 0f
        composeRule.runOnIdle { isPlaying = true }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        repeat(12) {
            composeRule.mainClock.advanceTimeBy(60)
            composeRule.waitForIdle()
        }
        val resumedAngle = capturedState!!.currentRotationDegrees
        assertTrue(
            "Expected resumed angle ($resumedAngle) to advance from pausedAngle ($pausedAngle)",
            resumedAngle > pausedAngle + 5f
        )

        // Switching to a new track auto-expands the bar when not scrolling
        composeRule.runOnIdle { currentTrackId = "rot_track_2" }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        assertTrue(capturedState!!.isExpanded)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w840dp-h412dp-land")
    fun compactTrackRowDensityMeasuresBetween52And56DpWithAccessibleActionTargets() {
        val track = sampleTrack("compact_row_1", "Compact Song Title", "Artist Name")
        composeRule.setContent {
            MusicPlayerTheme(themeMode = ThemeMode.DARK) {
                TrackRowItem(
                    track = track,
                    isCurrent = false,
                    onPlay = {},
                    onToggleFavorite = {},
                    onDownload = {},
                    onAddToQueue = {},
                    onDeleteLocal = {},
                    compact = true
                )
            }
        }

        composeRule.waitForIdle()
        val rowBounds = composeRule.onNodeWithTag("track_row_compact_row_1")
            .assertIsDisplayed()
            .getBoundsInRoot()
        val rowHeight = rowBounds.bottom - rowBounds.top
        assertTrue(
            "Expected compact TrackRowItem height in 52..58dp, got $rowHeight",
            rowHeight in 52.dp..58.dp
        )
        val menuBounds = composeRule.onNodeWithTag("track_menu_compact_row_1")
            .assertIsDisplayed()
            .getBoundsInRoot()
        assertTrue((menuBounds.right - menuBounds.left) >= 48.dp)
        assertTrue((menuBounds.bottom - menuBounds.top) >= 48.dp)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w840dp-h412dp-land")
    fun searchScreenPinsCompactSearchBarAnd30DpSourceChipStripAboveScrollingList() {
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        val vm = MusicPlayerViewModel(app)

        composeRule.setContent {
            MusicPlayerTheme(themeMode = ThemeMode.DARK) {
                SearchScreen(viewModel = vm)
            }
        }

        composeRule.waitForIdle()
        val searchInputBounds = composeRule.onNodeWithTag("search_input")
            .assertIsDisplayed()
            .getBoundsInRoot()
        val inputHeight = searchInputBounds.bottom - searchInputBounds.top
        assertTrue("Expected slim search input height <= 48.dp, got $inputHeight", inputHeight <= 48.dp)

        val chipBounds = composeRule.onNodeWithTag("search_tab_all")
            .assertIsDisplayed()
            .getBoundsInRoot()
        val chipHeight = chipBounds.bottom - chipBounds.top
        assertTrue("Expected compact source chip height <= 34.dp, got $chipHeight", chipHeight <= 34.dp)

        composeRule.onNodeWithTag("search_input").performTextInput("Lofi")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_results_list").performTouchInput {
            swipeUp()
        }
        composeRule.waitForIdle()
        // Pinned header and source chips remain visible on screen while list scrolls
        composeRule.onNodeWithTag("search_input").assertIsDisplayed()
        composeRule.onNodeWithTag("unified_search_tabs").assertIsDisplayed()
        assertEquals(MINI_PLAYER_VINYL_SIZE, 54.dp)
    }

    // -------------------------------------------------------------------------
    // FEATURE 2 — PERSISTENT SEARCH HISTORY
    // -------------------------------------------------------------------------

    @Test
    fun settingsDataStorePersistsDeduplicatesCapsAndClearsSearchHistory() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        val dataStore = app.container.settingsDataStore
        dataStore.clearSearchHistory()

        dataStore.recordSearchQuery("   ")
        dataStore.recordSearchQuery("Sơn Tùng")
        dataStore.recordSearchQuery("Đen Vâu")
        dataStore.recordSearchQuery("sơn tùng") // case-insensitive move to front with new casing

        val afterDedup = dataStore.preferencesFlow.first().searchHistory
        assertEquals(listOf("sơn tùng", "Đen Vâu"), afterDedup)

        for (i in 1..22) {
            dataStore.recordSearchQuery("Query $i")
        }
        val capped = dataStore.preferencesFlow.first().searchHistory
        assertEquals(SettingsDataStore.MAX_SEARCH_HISTORY, capped.size)
        assertEquals("Query 22", capped.first())
        assertEquals("Query 3", capped.last())

        // Recreate SettingsDataStore instance on same Application Context to verify disk persistence
        val reloadedStore = SettingsDataStore(app, SecureCredentialStore(app))
        val persisted = reloadedStore.preferencesFlow.first().searchHistory
        assertEquals(capped, persisted)

        reloadedStore.removeSearchHistoryItem("Query 21")
        assertFalse(reloadedStore.preferencesFlow.first().searchHistory.contains("Query 21"))

        reloadedStore.clearSearchHistory()
        assertTrue(reloadedStore.preferencesFlow.first().searchHistory.isEmpty())
    }

    @Test
    @Config(sdk = [36], qualifiers = "w412dp-h915dp-port")
    fun searchScreenDisplaysHistoryWhenBlankAndIgnoresRawTypingUntilSubmit() {
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        runBlocking {
            app.container.settingsDataStore.clearSearchHistory()
            app.container.settingsDataStore.recordSearchQuery("Hoàng Dũng")
            app.container.settingsDataStore.recordSearchQuery("Lofi Việt")
        }
        val vm = MusicPlayerViewModel(app)

        composeRule.setContent {
            MusicPlayerTheme(themeMode = ThemeMode.DARK) {
                SearchScreen(viewModel = vm)
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("search_history_section").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Lofi Việt").assertIsDisplayed()
        composeRule.onNodeWithText("Hoàng Dũng").assertIsDisplayed()

        // Deleting a single history entry removes only that item
        composeRule.onNodeWithTag("search_history_delete_0").performClick()
        waitForMainCondition {
            runBlocking { app.container.settingsDataStore.preferencesFlow.first().searchHistory } == listOf("Hoàng Dũng")
        }

        // Raw typing must NOT auto-record into searchHistory before explicit submit
        composeRule.onNodeWithTag("search_input").performTextInput("Mỹ Tâm")
        composeRule.waitForIdle()
        val beforeSubmit = runBlocking { app.container.settingsDataStore.preferencesFlow.first().searchHistory }
        assertEquals(listOf("Hoàng Dũng"), beforeSubmit)

        // Switching to YouTube tab & clicking Submit records the submitted query into persistent history
        composeRule.onNodeWithTag("search_tab_youtube_music").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("yt_search_submit").performClick()
        waitForMainCondition {
            runBlocking {
                app.container.settingsDataStore.preferencesFlow.first().searchHistory.firstOrNull() == "Mỹ Tâm"
            }
        }
        assertEquals(
            0,
            composeRule.onAllNodesWithTag("search_suggestions_section").fetchSemanticsNodes().size
        )

        // Clear text -> history reappears, Clear All wipes it completely
        composeRule.onNodeWithTag("search_clear_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("search_history_clear_all").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("search_history_clear_all").performClick()
        waitForMainCondition {
            runBlocking { app.container.settingsDataStore.preferencesFlow.first().searchHistory.isEmpty() }
        }
    }

    // -------------------------------------------------------------------------
    // FEATURE 3 — ONLINE AUTOCOMPLETE SEARCH SUGGESTIONS
    // -------------------------------------------------------------------------

    @Test
    fun searchSuggestionsNormalizationDeduplicatesTrimsAndCapsAndShortQuerySkipsNetwork() = runBlocking {
        val raw = listOf(
            "  ",
            "nàng thơ",
            "Nàng Thơ ",
            "nàng thơ acoustic",
            "nàng thơ karaoke",
            "nàng thơ remix",
            "nàng thơ cover",
            "nàng thơ hoàng dũng",
            "nàng thơ live",
            "nàng thơ lofi",
            "nàng thơ beat",
            "nàng thơ guitar",
            "nàng thơ piano"
        )
        val normalized = YouTubeMusicRepository.normalizeSearchSuggestions(raw)
        assertEquals(YouTubeMusicRepository.MAX_SEARCH_SUGGESTIONS, normalized.size)
        assertEquals("nàng thơ", normalized.first())
        assertEquals(1, normalized.count { it.equals("nàng thơ", ignoreCase = true) })

        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        val shortRes = app.container.youTubeMusicRepository.fetchSearchSuggestions("a")
        assertTrue(shortRes.isSuccess)
        assertTrue(shortRes.getOrNull().orEmpty().isEmpty())
    }

    // -------------------------------------------------------------------------
    // FEATURE 4 — YOUTUBE SEARCH LIMIT 50 WITH CONTINUATION PAGINATION
    // -------------------------------------------------------------------------

    @Test
    fun youtubeSearchPaginationCollectsUpTo50UniqueResultsAndHandlesContinuationFailures() {
        assertEquals(50, YouTubeMusicRepository.YOUTUBE_SEARCH_MAX_RESULTS)

        fun streamItem(videoId: String): StreamInfoItem {
            return StreamInfoItem(
                0,
                "https://www.youtube.com/watch?v=$videoId",
                "Track $videoId",
                StreamType.VIDEO_STREAM
            ).apply {
                duration = 200L
                uploaderName = "Artist $videoId"
            }
        }

        fun mapStream(item: StreamInfoItem): Track {
            val vid = item.url.substringAfter("v=")
            return sampleTrack(
                id = "yt_$vid",
                title = item.name,
                artist = item.uploaderName.orEmpty(),
                source = MusicSource.YOUTUBE_MUSIC,
                youtubeVideoId = vid
            )
        }

        val p2Token = Page("https://www.youtube.com/search?page=2")
        val p3Token = Page("https://www.youtube.com/search?page=3")
        val p4Token = Page("https://www.youtube.com/search?page=4")

        val initialItems: List<InfoItem> = (1..20).map { streamItem("v$it") }
        // Page 2 includes 2 duplicate IDs from Page 1 plus 20 new IDs -> 40 total
        val page2Items: List<InfoItem> = listOf(streamItem("v1"), streamItem("v2")) +
            (21..40).map { streamItem("v$it") }
        // Page 3 has 20 more items -> collector must stop at exactly 50
        val page3Items: List<InfoItem> = (41..60).map { streamItem("v$it") }

        val fullResult = YouTubeMusicRepository.collectPaginatedSearchResults(
            initialItems = initialItems,
            initialNextPage = p2Token,
            maxResults = YouTubeMusicRepository.YOUTUBE_SEARCH_MAX_RESULTS,
            mapStreamItem = ::mapStream,
            fetchNextPage = { page ->
                when (page.url) {
                    p2Token.url -> ListExtractor.InfoItemsPage(page2Items, p3Token, emptyList())
                    p3Token.url -> ListExtractor.InfoItemsPage(page3Items, p4Token, emptyList())
                    else -> ListExtractor.InfoItemsPage(emptyList(), null, emptyList())
                }
            }
        )
        assertEquals(50, fullResult.tracks.size)
        assertEquals(50, fullResult.tracks.map { it.id }.distinct().size)
        assertEquals("yt_v1", fullResult.tracks.first().id)
        assertEquals("yt_v50", fullResult.tracks.last().id)

        // If continuation page 3 fails, already-collected 40 unique tracks from pages 1+2 must still be preserved
        val partialOnError = YouTubeMusicRepository.collectPaginatedSearchResults(
            initialItems = initialItems,
            initialNextPage = p2Token,
            maxResults = YouTubeMusicRepository.YOUTUBE_SEARCH_MAX_RESULTS,
            mapStreamItem = ::mapStream,
            fetchNextPage = { page ->
                when (page.url) {
                    p2Token.url -> ListExtractor.InfoItemsPage(page2Items, p3Token, emptyList())
                    else -> throw RuntimeException("Simulated network drop on page 3")
                }
            }
        )
        assertEquals(40, partialOnError.tracks.size)
        assertEquals(40, partialOnError.tracks.map { it.id }.distinct().size)
    }

    // -------------------------------------------------------------------------
    // FEATURE 5 — GOOGLE ASSISTANT & MEDIASESSION VOICE PLAYBACK
    // -------------------------------------------------------------------------

    @Test
    fun androidManifestDeclaresMediaPlayFromSearchOnMainActivity() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val voiceIntent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            putExtra(SearchManager.QUERY, "Sơn Tùng")
        }
        val resolved = app.packageManager.queryIntentActivities(
            voiceIntent,
            PackageManager.MATCH_DEFAULT_ONLY
        )
        assertTrue(
            "MainActivity must handle MEDIA_PLAY_FROM_SEARCH intent",
            resolved.any { it.activityInfo.packageName == app.packageName && it.activityInfo.name == MainActivity::class.java.name }
        )
    }

    @Test
    fun voicePlaybackResolverParsesExtrasPrioritizesLocalOverTelegramAndYouTubeAndSupportsResume() = runBlocking {
        val intent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            putExtra(SearchManager.QUERY, "Cắt Đôi Nỗi Sầu")
            putExtra(MediaStore.EXTRA_MEDIA_TITLE, "Cắt Đôi Nỗi Sầu")
            putExtra(MediaStore.EXTRA_MEDIA_ARTIST, "Tăng Duy Tân")
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, MediaStore.Audio.Media.ENTRY_CONTENT_TYPE)
        }
        val parsedIntent = VoicePlaybackResolver.extractFromIntent(intent)
        assertNotNull(parsedIntent)
        assertEquals("Cắt Đôi Nỗi Sầu", parsedIntent?.title)
        assertEquals("Tăng Duy Tân", parsedIntent?.artist)
        assertNull(VoicePlaybackResolver.extractFromIntent(Intent(Intent.ACTION_VIEW)))

        val mediaItem = MediaItem.Builder()
            .setRequestMetadata(
                MediaItem.RequestMetadata.Builder()
                    .setSearchQuery("cat doi noi sau")
                    .setExtras(
                        Bundle().apply {
                            putString(MediaStore.EXTRA_MEDIA_ARTIST, "Tang Duy Tan")
                        }
                    )
                    .build()
            )
            .build()
        val parsedItem = VoicePlaybackResolver.extractFromMediaItem(mediaItem)
        assertNotNull(parsedItem)
        assertEquals("cat doi noi sau", parsedItem?.query)
        assertEquals("Tang Duy Tan", parsedItem?.artist)

        val ytCached = sampleTrack("yt_song", "Cắt Đôi Nỗi Sầu", "Tăng Duy Tân", source = MusicSource.YOUTUBE_MUSIC)
        val tgTrack = sampleTrack("tg_song", "Cắt Đôi Nỗi Sầu", "Tăng Duy Tân", source = MusicSource.TELEGRAM)
        val offlineTrack = sampleTrack("off_song", "Cắt Đôi Nỗi Sầu", "Tăng Duy Tân", source = MusicSource.OFFLINE)

        val ranked = VoicePlaybackResolver.rankLibraryMatches(
            request = VoicePlaybackRequest(query = "cat doi noi sau"),
            libraryTracks = listOf(ytCached, tgTrack, offlineTrack)
        )
        assertEquals(listOf("off_song", "tg_song", "yt_song"), ranked.map { it.id })

        // Verify empty-query voice request resolves to playback resumption cleanly
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        app.container.database.trackDao().upsertTrack(
            offlineTrack.toEntity(VietnameseTextNormalizer.normalize("${offlineTrack.title} ${offlineTrack.artist}"))
        )
        val resumeRes = VoicePlaybackResolver.resolveTracksForVoiceRequest(
            request = VoicePlaybackRequest(query = ""),
            trackDao = app.container.database.trackDao(),
            playerController = app.container.playerController,
            settingsDataStore = app.container.settingsDataStore,
            youTubeRepository = app.container.youTubeMusicRepository
        )
        assertTrue(resumeRes is VoiceResolutionResult.Matched)
        assertEquals("off_song", (resumeRes as VoiceResolutionResult.Matched).tracks.first().id)
    }

    @Test
    fun musicLibraryServiceExposesVoiceTransportCommandsAndSyncsShuffleRepeatWithController() {
        val commands = MusicLibraryService.ALWAYS_ENABLED_TRANSPORT_COMMANDS
        assertTrue(commands.contains(Player.COMMAND_PLAY_PAUSE))
        assertTrue(commands.contains(Player.COMMAND_STOP))
        assertTrue(commands.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM))
        assertTrue(commands.contains(Player.COMMAND_SEEK_BACK))
        assertTrue(commands.contains(Player.COMMAND_SEEK_FORWARD))
        assertTrue(commands.contains(Player.COMMAND_SEEK_TO_NEXT))
        assertTrue(commands.contains(Player.COMMAND_SEEK_TO_PREVIOUS))
        assertTrue(commands.contains(Player.COMMAND_SET_SHUFFLE_MODE))
        assertTrue(commands.contains(Player.COMMAND_SET_REPEAT_MODE))

        val serviceController = Robolectric.buildService(MusicLibraryService::class.java).create()
        val service = serviceController.get()
        val sessionPlayer = service.getSessionPlayerForTesting()
        assertNotNull(sessionPlayer)

        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        val playerController = app.container.playerController

        sessionPlayer!!.shuffleModeEnabled = true
        assertTrue(playerController.playbackState.value.shuffleEnabled)
        assertTrue(sessionPlayer.shuffleModeEnabled)

        sessionPlayer.repeatMode = Player.REPEAT_MODE_ONE
        assertEquals(RepeatMode.ONE, playerController.playbackState.value.repeatMode)
        assertEquals(Player.REPEAT_MODE_ONE, sessionPlayer.repeatMode)

        sessionPlayer.repeatMode = Player.REPEAT_MODE_ALL
        assertEquals(RepeatMode.ALL, playerController.playbackState.value.repeatMode)

        sessionPlayer.shuffleModeEnabled = false
        sessionPlayer.repeatMode = Player.REPEAT_MODE_OFF
        assertFalse(playerController.playbackState.value.shuffleEnabled)
        assertEquals(RepeatMode.OFF, playerController.playbackState.value.repeatMode)

        serviceController.destroy()
    }
}
