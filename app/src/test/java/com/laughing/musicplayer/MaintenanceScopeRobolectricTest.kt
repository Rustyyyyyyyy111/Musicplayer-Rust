package com.laughing.musicplayer

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.GenreType
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.RepeatMode
import com.laughing.musicplayer.core.model.ThemeMode
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.util.VietnameseTextNormalizer
import com.laughing.musicplayer.data.local.PlaylistEntity
import com.laughing.musicplayer.data.local.PlaylistTrackCrossRef
import com.laughing.musicplayer.data.local.toEntity
import com.laughing.musicplayer.data.youtube.YouTubeMusicRepository
import com.laughing.musicplayer.ui.screens.NowPlayingSheet
import com.laughing.musicplayer.ui.screens.SearchScreen
import com.laughing.musicplayer.ui.screens.SettingsScreen
import com.laughing.musicplayer.ui.theme.MusicPlayerTheme
import com.laughing.musicplayer.ui.viewmodel.MusicPlayerViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import android.os.Looper

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MaintenanceScopeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun sampleTrack(
        id: String,
        title: String,
        artist: String,
        source: MusicSource = MusicSource.OFFLINE,
        genre: GenreType = GenreType.POP,
        playCount: Int = 0,
        lastPlayedEpochMs: Long = 0L,
        isFavorite: Boolean = false,
        youtubeVideoId: String? = null
    ): Track {
        return Track(
            id = id,
            title = title,
            artist = artist,
            album = "Test Album",
            source = source,
            durationMs = 205_000L,
            format = if (source == MusicSource.YOUTUBE_MUSIC) AudioFormat.OPUS else AudioFormat.M4A,
            bitrateKbps = 192,
            sampleRateHz = 48000,
            bitDepth = 16,
            fileName = "$title.m4a",
            genre = genre,
            playCount = playCount,
            lastPlayedEpochMs = lastPlayedEpochMs,
            isFavorite = isFavorite,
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

    @Test
    @Config(sdk = [36], qualifiers = "w840dp-h412dp-land")
    fun nowPlayingSheetLandscapeSplitLayoutRendersControlsAndQueueWithoutClipping() {
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        val vm = MusicPlayerViewModel(app)
        val track1 = sampleTrack("np_land_1", "Nàng Thơ", "Hoàng Dũng", source = MusicSource.OFFLINE)
        val track2 = sampleTrack("np_land_2", "Bông Hoa Đẹp Nhất", "Quân A.P", source = MusicSource.OFFLINE)
        app.container.playerController.playQueue(listOf(track1, track2), 0)

        composeRule.setContent {
            MusicPlayerTheme(themeMode = ThemeMode.DARK) {
                NowPlayingSheet(
                    viewModel = vm,
                    onDismiss = {},
                    onOpenEqualizer = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("now_playing_landscape_split").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_play_pause").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_more_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("now_playing_eq_btn").assertIsDisplayed()

        // Open Queue sheet and ensure queue items display cleanly in landscape
        composeRule.onNodeWithContentDescription("Hàng đợi").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Hàng đợi phát").assertIsDisplayed()
        composeRule.onNodeWithText("Đang phát").assertIsDisplayed()
        val activeIdx = vm.playbackState.value.currentIndex.coerceAtLeast(0)
        composeRule.onNodeWithTag("queue_item_row_$activeIdx").assertIsDisplayed()
        if (activeIdx > 0) {
            composeRule.onNodeWithText("Đã phát ($activeIdx)").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithTag("queue_item_row_0").assertIsDisplayed()
    }

    @Test
    @Config(sdk = [36], qualifiers = "w820dp-h400dp-land")
    fun searchScreenCompactLandscapeRendersInlineControlsAndPreservesQueryAcrossStateRestoration() {
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        val vm = MusicPlayerViewModel(app)
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MusicPlayerTheme(themeMode = ThemeMode.LIGHT) {
                SearchScreen(viewModel = vm)
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("search_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("search_input").assertIsDisplayed()
        composeRule.onNodeWithTag("unified_search_tabs").assertIsDisplayed()

        // Enter text and switch to YouTube tab; inline search submit button should be visible cleanly
        composeRule.onNodeWithTag("search_input").performTextInput("Lofi Việt")
        composeRule.onNodeWithTag("search_tab_youtube_music").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("yt_search_submit").assertIsDisplayed()

        // Simulate configuration/rotation recreation via StateRestorationTester
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Lofi Việt").assertIsDisplayed()
    }

    @Test
    fun youtubeRadioActivatesOnlyOutsidePlaylistsAndPreservesSessionOnQueueSelection() {
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        val vm = MusicPlayerViewModel(app)

        val yt1 = sampleTrack("yt_1", "Ngày Mai Người Ta Lấy Chồng", "Thành Đạt", source = MusicSource.YOUTUBE_MUSIC, youtubeVideoId = "vid_001")
        val yt2 = sampleTrack("yt_2", "Rồi Ta Sẽ Ngắm Pháo Hoa Cùng Nhau", "O.lew", source = MusicSource.YOUTUBE_MUSIC, youtubeVideoId = "vid_002")

        // Playing an explicit playlist must NOT hijack the queue with continuous radio
        vm.playTrack(yt1, listOf(yt1, yt2), isPlaylistContext = true)
        assertFalse(vm.isYouTubeRadioActiveForTest)

        // Playing an AI Smart Mix playlist must also keep continuous radio off
        runBlocking {
            app.container.database.trackDao().upsertTrack(
                yt1.toEntity(VietnameseTextNormalizer.normalize("${yt1.title} ${yt1.artist}"))
            )
        }
        composeRule.runOnUiThread {
            vm.refreshAiSmartPlaylist(forceRefresh = true)
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            vm.aiSmartPlaylistState.value.tracks.isNotEmpty()
        }
        vm.playAiSmartPlaylist(0)
        assertFalse(vm.isYouTubeRadioActiveForTest)

        // Playing a standalone/multi-track non-playlist YouTube selection activates continuous Up Next
        vm.playTrack(yt1, listOf(yt1, yt2), isPlaylistContext = false)
        assertTrue(vm.isYouTubeRadioActiveForTest)

        // Selecting a track within the current queue must keep continuous Up Next active
        vm.selectTrackInCurrentQueue(yt2)
        assertTrue(vm.isYouTubeRadioActiveForTest)
        assertEquals("yt_2", app.container.playerController.playbackState.value.currentTrack?.id)
    }

    @Test
    fun regularYouTubeRecommendationQueryRotationAndFallbackOrderingWorkDeterministically() {
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        val dao = app.container.database.trackDao()
        val offlineTrack = sampleTrack("local_fb_1", "Cắt Đôi Nỗi Sầu", "Tăng Duy Tân", source = MusicSource.OFFLINE, genre = GenreType.POP, isFavorite = true)
        val telegramTrack = sampleTrack("tg_fb_1", "Khóa Ly Biệt", "Anh Tú", source = MusicSource.TELEGRAM, genre = GenreType.BALLAD)
        val ytSeed = sampleTrack("yt_seed_99", "Mưa Tháng Sáu", "Văn Mai Hương", source = MusicSource.YOUTUBE_MUSIC, genre = GenreType.BALLAD, youtubeVideoId = "seed99")

        runBlocking {
            dao.upsertTracks(
                listOf(offlineTrack, telegramTrack, ytSeed).map {
                    it.toEntity(VietnameseTextNormalizer.normalize("${it.title} ${it.artist}"))
                }
            )

            // Verify query rotation builds distinct regular YouTube queries across variations
            val q0 = YouTubeMusicRepository.buildRelatedSearchQueries(ytSeed, variationSeed = 0)
            val q2 = YouTubeMusicRepository.buildRelatedSearchQueries(ytSeed, variationSeed = 2)
            assertTrue(q0.isNotEmpty())
            assertTrue(q2.isNotEmpty())
            assertTrue(q0 != q2)

            // Fallback prioritizes Local Offline tracks first, then Telegram tracks when Offline is exhausted
            val (firstBatch, firstSource) = app.container.playlistAndSmartMixManager.suggestLocalThenTelegramFallback(
                currentTrack = ytSeed,
                alreadyQueuedIds = setOf(ytSeed.id)
            )
            assertEquals(MusicSource.OFFLINE, firstSource)
            assertEquals(listOf("local_fb_1"), firstBatch.map { it.id })

            val (secondBatch, secondSource) = app.container.playlistAndSmartMixManager.suggestLocalThenTelegramFallback(
                currentTrack = ytSeed,
                alreadyQueuedIds = setOf(ytSeed.id, offlineTrack.id),
                alreadySeenSignatures = setOf("${offlineTrack.title.lowercase()}|${offlineTrack.artist.lowercase()}")
            )
            assertEquals(MusicSource.TELEGRAM, secondSource)
            assertEquals(listOf("tg_fb_1"), secondBatch.map { it.id })

            app.container.settingsDataStore.setRepeatAndShuffle(RepeatMode.OFF, false)
            app.container.settingsDataStore.setAutoPlayNext(true)
        }

        // Verify RepeatMode.OFF at end of queue expands via fallback (not wrapping to index 0) while pumping Main Looper
        val controller = app.container.playerController
        controller.onAutoExpandQueue = { current, excludeIds ->
            val (tracks, _) = app.container.playlistAndSmartMixManager.suggestLocalThenTelegramFallback(
                currentTrack = current,
                alreadyQueuedIds = excludeIds
            )
            tracks
        }
        waitForMainCondition(5_000) {
            controller.playbackState.value.repeatMode == RepeatMode.OFF
        }
        controller.playQueue(listOf(ytSeed), 0)
        controller.handleTrackEnded()

        waitForMainCondition(5_000) {
            controller.playbackState.value.queue.size > 1 &&
                controller.playbackState.value.currentTrack?.id == "local_fb_1"
        }
        assertEquals(listOf("yt_seed_99", "local_fb_1"), controller.playbackState.value.queue.map { it.id })
    }

    @Test
    fun resetRecommendationsAndHistoryClearsPersonalizationWhilePreservingFavoritesAndUserPlaylists() {
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        val db = app.container.database
        val trackDao = db.trackDao()
        val playlistDao = db.playlistDao()
        val behaviorStore = app.container.listeningBehaviorStore
        val now = System.currentTimeMillis()
        val userPlId = "user_pl_keep"
        val smartPlId = "smart_pl_clear"

        val favTrack = sampleTrack(
            id = "reset_fav_1",
            title = "Gió Vẫn Hát",
            artist = "Long Phạm",
            source = MusicSource.OFFLINE,
            playCount = 15,
            lastPlayedEpochMs = now - 5_000L,
            isFavorite = true
        )
        val tgTrack = sampleTrack(
            id = "reset_tg_1",
            title = "Em Là Nhất",
            artist = "kis",
            source = MusicSource.TELEGRAM,
            playCount = 7,
            lastPlayedEpochMs = now - 20_000L,
            isFavorite = false
        )

        runBlocking {
            trackDao.upsertTracks(
                listOf(favTrack, tgTrack).map {
                    it.toEntity(VietnameseTextNormalizer.normalize("${it.title} ${it.artist}"))
                }
            )
            playlistDao.upsertPlaylist(
                PlaylistEntity(userPlId, "Playlist Yêu Thích Của Tôi", "User playlist", isSmartMix = false, artworkUri = null, createdAtEpochMs = now)
            )
            playlistDao.addTrackRefs(listOf(PlaylistTrackCrossRef(userPlId, favTrack.id, 0)))
            playlistDao.upsertPlaylist(
                PlaylistEntity(smartPlId, "Smart Mix Auto", "Auto generated", isSmartMix = true, artworkUri = null, createdAtEpochMs = now)
            )
            playlistDao.addTrackRefs(listOf(PlaylistTrackCrossRef(smartPlId, tgTrack.id, 0)))
            behaviorStore.recordTrackOutcome(favTrack, completed = true, skippedEarly = false)
            app.container.settingsDataStore.setCrossfadeSeconds(6)
            assertTrue(behaviorStore.getSnapshot().trackSignals.isNotEmpty())
        }

        val vm = MusicPlayerViewModel(app)
        var resetJob: kotlinx.coroutines.Job? = null
        composeRule.runOnUiThread {
            resetJob = vm.resetRecommendationsAndHistory()
        }
        waitForMainCondition(10_000) {
            resetJob?.isCompleted == true && !vm.isResettingPersonalization.value
        }

        runBlocking {
            val tracksAfter = trackDao.getAllTracksOnce()
            assertEquals(2, tracksAfter.size)
            assertTrue(tracksAfter.all { it.playCount == 0 && it.lastPlayedEpochMs == 0L })
            assertTrue(trackDao.observeRecentTracks().first().isEmpty())

            val snapshotAfter = behaviorStore.getSnapshot()
            assertTrue(snapshotAfter.trackSignals.isEmpty())
            assertTrue(snapshotAfter.artistAffinity.isEmpty())
            assertTrue(snapshotAfter.keywordAffinity.isEmpty())
            assertTrue(snapshotAfter.timeBucketGenres.isEmpty())

            val remainingPlaylists = playlistDao.getAllPlaylistsOnce()
            assertEquals(listOf(userPlId), remainingPlaylists.map { it.id })
            assertEquals(listOf(favTrack.id), playlistDao.getTracksForPlaylistOnce(userPlId).map { it.id })
            assertTrue(tracksAfter.first { it.id == favTrack.id }.isFavorite)
            assertEquals(6, app.container.settingsDataStore.preferencesFlow.first().crossfadeSeconds)
        }

        // Idempotent second invocation completes cleanly without error
        var secondJob: kotlinx.coroutines.Job? = null
        composeRule.runOnUiThread {
            secondJob = vm.resetRecommendationsAndHistory()
        }
        waitForMainCondition(10_000) {
            secondJob?.isCompleted == true && !vm.isResettingPersonalization.value
        }
        assertNotNull(vm.statusToast.value)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w640dp-h800dp")
    fun settingsScreenDisplaysResetOptionAndConfirmationDialog() {
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        val vm = MusicPlayerViewModel(app)

        composeRule.setContent {
            MusicPlayerTheme(themeMode = ThemeMode.DARK) {
                SettingsScreen(
                    viewModel = vm,
                    onOpenTelegramAuth = {},
                    onOpenYouTubeAuth = {},
                    onOpenSourcePicker = {},
                    onOpenYouTubeSearch = {},
                    onOpenEqualizer = {},
                    onOpenCarMode = {},
                    onOpenDownloads = {},
                    onOpenActivityLogs = {},
                    onOpenNowPlaying = {}
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("settings_screen")
            .performScrollToNode(hasTestTag("setting_reset_personalization"))
        composeRule.onNodeWithTag("setting_reset_personalization").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Đặt lại đề xuất & lịch sử nghe?").assertIsDisplayed()
        composeRule.onNodeWithTag("cancel_reset_personalization_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("confirm_reset_personalization_btn").fetchSemanticsNodes().size)

        composeRule.onNodeWithTag("setting_reset_personalization").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("confirm_reset_personalization_btn").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("confirm_reset_personalization_btn").fetchSemanticsNodes().size)
    }
}
