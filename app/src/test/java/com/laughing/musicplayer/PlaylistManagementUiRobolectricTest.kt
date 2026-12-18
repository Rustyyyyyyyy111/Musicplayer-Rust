package com.laughing.musicplayer

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.data.local.toEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp")
class PlaylistManagementUiRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun libraryPlaylistCreateDetailAddTrackRenameAndDeleteFlowWorks() {
        val app = composeRule.activity.application as MusicPlayerApplication
        val seededTrack = Track(
            id = "ui_pl_track_1",
            title = "Midnight Melody",
            artist = "Test Artist",
            album = "Test Album",
            source = MusicSource.OFFLINE,
            durationMs = 195_000L,
            format = AudioFormat.FLAC
        )
        runBlocking {
            app.container.database.trackDao().upsertTrack(seededTrack.toEntity("midnight melody test artist"))
        }

        composeRule.waitForIdle()
        if (composeRule.onAllNodes(hasTestTag("onboarding_later_btn")).fetchSemanticsNodes().isNotEmpty()) {
            composeRule.onNodeWithTag("onboarding_later_btn").performClick()
            composeRule.waitForIdle()
        }

        // Open Library -> Playlists
        composeRule.onNodeWithTag("nav_library").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("library_category_row").performScrollToNode(hasTestTag("lib_cat_playlists"))
        composeRule.onNodeWithTag("lib_cat_playlists").performClick()
        composeRule.waitForIdle()

        // Create playlist via UI dialog
        composeRule.onNodeWithText("Tạo Playlist").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("create_playlist_input").performTextInput("Focus Flow")
        composeRule.onNodeWithTag("create_playlist_confirm").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking {
                app.container.playlistAndSmartMixManager.playlists.first().any { it.name == "Focus Flow" }
            }
        }

        // Open Playlist Detail
        val created = runBlocking {
            app.container.playlistAndSmartMixManager.playlists.first().first { it.name == "Focus Flow" }
        }
        composeRule.waitUntil(timeoutMillis = 6_000L) {
            composeRule.mainClock.advanceTimeBy(500L)
            composeRule.onAllNodesWithText("Đã tạo playlist 'Focus Flow'").fetchSemanticsNodes().isEmpty()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("library_content_list").performScrollToNode(hasTestTag("playlist_card_${created.id}"))
        composeRule.onNodeWithTag("playlist_card_${created.id}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("playlist_detail_header").assertIsDisplayed()

        // Add seeded track via picker dialog
        composeRule.onNodeWithTag("playlist_add_tracks_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("playlist_pick_tracks_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("playlist_pick_track_${seededTrack.id}").performClick()
        composeRule.onNodeWithText("Xong").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Midnight Melody").fetchSemanticsNodes().isNotEmpty()
        }

        // Rename playlist
        composeRule.onNodeWithTag("playlist_rename_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("rename_playlist_input").performTextReplacement("Deep Focus")
        composeRule.onNodeWithTag("rename_playlist_confirm").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithText("Deep Focus").fetchSemanticsNodes().isNotEmpty()
        }

        // Delete playlist via detail header button + confirmation dialog
        composeRule.onNodeWithTag("playlist_delete_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("delete_playlist_confirm_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runBlocking {
                app.container.database.playlistDao().getPlaylistById(created.id) == null
            }
        }

        val remainingRefs = runBlocking { app.container.database.playlistDao().getPlaylistRefs(created.id) }
        assertTrue(remainingRefs.isEmpty())
        val trackStillExists = runBlocking { app.container.database.trackDao().getTrackById(seededTrack.id) }
        assertEquals(seededTrack.id, trackStillExists?.id)
    }
}
