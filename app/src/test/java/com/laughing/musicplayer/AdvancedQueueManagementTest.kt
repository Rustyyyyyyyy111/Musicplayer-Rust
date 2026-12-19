package com.laughing.musicplayer

import android.app.Application
import androidx.media3.common.util.UnstableApi
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.data.local.MusicPlayerDatabase
import com.laughing.musicplayer.data.local.SettingsDataStore
import com.laughing.musicplayer.data.local.TrackEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AdvancedQueueManagementTest {

    private fun track(id: String, title: String = "Bài $id"): Track {
        return Track(
            id = id,
            title = title,
            artist = "Nghệ sĩ $id",
            album = "Album $id",
            source = MusicSource.OFFLINE,
            durationMs = 180_000L,
            format = AudioFormat.MP3,
            bitrateKbps = 320,
            localPath = "/tmp/$id.mp3"
        )
    }

    @Test
    fun `SettingsDataStore queue ID JSON helper caps recovers from corruption and preserves order`() {
        val serialized = SettingsDataStore.serializeQueueIdsJson(listOf("a", " ", "b", "c", "a"))
        val parsed = SettingsDataStore.parseQueueIdsJson(serialized)
        assertEquals(listOf("a", "b", "c", "a"), parsed)

        val oversized = (1..250).map { "t_$it" }
        val capped = SettingsDataStore.parseQueueIdsJson(SettingsDataStore.serializeQueueIdsJson(oversized))
        assertEquals(SettingsDataStore.MAX_SAVED_QUEUE_IDS, capped.size)
        assertEquals("t_1", capped.first())
        assertEquals("t_200", capped.last())

        assertTrue(SettingsDataStore.parseQueueIdsJson("{not json").isEmpty())
        assertTrue(SettingsDataStore.parseQueueIdsJson(null).isEmpty())
    }

    @Test
    fun `SettingsDataStore persists and reloads compact queue snapshot`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        val store = app.container.settingsDataStore

        store.saveQueueSnapshot(listOf("q1", "q2", "q3"), currentIndex = 2)
        val loaded = store.preferencesFlow.first()
        assertEquals(listOf("q1", "q2", "q3"), loaded.savedQueueTrackIds)
        assertEquals(2, loaded.savedQueueIndex)

        store.saveQueueSnapshot(emptyList(), currentIndex = 5)
        val cleared = store.preferencesFlow.first()
        assertTrue(cleared.savedQueueTrackIds.isEmpty())
        assertEquals(0, cleared.savedQueueIndex)
    }

    @Test
    fun `DualPlayerCrossfadeController reorder keeps active index accurate and supports undo`() {
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        val controller = app.container.playerController
        val list = listOf(track("1"), track("2"), track("3"), track("4"))

        controller.playQueue(list, startIndex = 1)
        assertEquals("2", controller.playbackState.value.queue[controller.playbackState.value.currentIndex].id)

        // Move upcoming item 3 -> 0 (across active track at index 1)
        assertTrue(controller.moveQueueItem(3, 0))
        val afterCross = controller.playbackState.value
        assertEquals(listOf("4", "1", "2", "3"), afterCross.queue.map { it.id })
        assertEquals(2, afterCross.currentIndex)
        assertEquals("2", afterCross.queue[afterCross.currentIndex].id)

        // Moving out-of-range or same index fails safely
        assertFalse(controller.moveQueueItem(0, 0))
        assertFalse(controller.moveQueueItem(-1, 2))
        assertFalse(controller.moveQueueItem(0, 99))

        // Remove an earlier track and an upcoming track
        val snapshot = controller.removeQueueItems(setOf(0, 3))
        assertNotNull(snapshot)
        assertEquals(listOf("1", "2"), controller.playbackState.value.queue.map { it.id })
        assertEquals(1, controller.playbackState.value.currentIndex)

        // Undo restores exact order and keeps active track anchored
        controller.restoreQueueSnapshot(snapshot!!)
        assertEquals(listOf("4", "1", "2", "3"), controller.playbackState.value.queue.map { it.id })
        assertEquals(2, controller.playbackState.value.currentIndex)

        // Clear upcoming leaves history + active track
        val clearSnapshot = controller.clearUpcomingQueue()
        assertNotNull(clearSnapshot)
        assertEquals(listOf("4", "1", "2"), controller.playbackState.value.queue.map { it.id })
        controller.restoreQueueSnapshot(clearSnapshot!!)
        assertEquals(listOf("4", "1", "2", "3"), controller.playbackState.value.queue.map { it.id })

        controller.cancelActivePlaybackLoad()
    }

    @Test
    fun `TrackDao setFavoriteForTracks updates batch in one query`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, MusicPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val base = TrackEntity(
                id = "bf_1",
                title = "T1",
                artist = "A1",
                album = "AL",
                source = MusicSource.OFFLINE.name,
                durationMs = 100_000L,
                format = AudioFormat.MP3.name,
                bitrateKbps = 320,
                sampleRateHz = 44100,
                bitDepth = null,
                fileSizeBytes = 1000L,
                fileHash = null,
                fileName = "t1.mp3",
                artworkUri = null,
                streamUri = null,
                localPath = "/tmp/t1.mp3",
                telegramChatId = null,
                telegramChatTitle = null,
                telegramMessageId = null,
                telegramFileId = null,
                telegramThreadId = null,
                telegramTopicName = null,
                youtubeVideoId = null,
                genre = "POP",
                genreManuallyEdited = false,
                isVoiceMessage = false,
                downloadStatus = "COMPLETED",
                downloadProgress = 1f,
                isFavorite = false,
                dateAddedEpochMs = 1000L,
                lastPlayedEpochMs = 0L,
                playCount = 0,
                loudnessGainDb = 0f,
                bpm = 100,
                normalizedSearchBlob = "t1 a1"
            )
            db.trackDao().upsertTracks(listOf(base, base.copy(id = "bf_2"), base.copy(id = "bf_3")))

            db.trackDao().setFavoriteForTracks(listOf("bf_1", "bf_3"), true)
            assertTrue(db.trackDao().getTrackById("bf_1")!!.isFavorite)
            assertFalse(db.trackDao().getTrackById("bf_2")!!.isFavorite)
            assertTrue(db.trackDao().getTrackById("bf_3")!!.isFavorite)

            db.trackDao().setFavoriteForTracks(listOf("bf_1"), false)
            assertFalse(db.trackDao().getTrackById("bf_1")!!.isFavorite)
            assertTrue(db.trackDao().getTrackById("bf_3")!!.isFavorite)
        } finally {
            db.close()
        }
    }
}
