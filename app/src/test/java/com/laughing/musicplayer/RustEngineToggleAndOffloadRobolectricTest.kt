package com.laughing.musicplayer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.GenreType
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.PlaybackEngineMode
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.util.SecureCredentialStore
import com.laughing.musicplayer.core.util.VietnameseTextNormalizer
import com.laughing.musicplayer.data.local.SettingsDataStore
import com.laughing.musicplayer.data.local.toEntity
import com.laughing.musicplayer.nativebridge.RustCoreBridge
import com.laughing.musicplayer.ui.viewmodel.MusicPlayerViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RustEngineToggleAndOffloadRobolectricTest {

    private lateinit var app: MusicPlayerApplication

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<Context>().applicationContext as MusicPlayerApplication
        RustCoreBridge.resetForTest()
    }

    @After
    fun tearDown() {
        RustCoreBridge.resetForTest()
    }

    @Test
    fun lyricsEngineParsesMultiTagSortsAndRomanizesHangulAndHiraganaInFallback() {
        val raw = """
            [ti:Test Song]
            [00:15.50][00:05.25]사랑해요
            [00:10.00]あいう
            [00:02.00]Đêm trăng yên bình
        """.trimIndent()

        val lines = app.container.lyricsEngine.parseLrc(raw)
        assertEquals(4, lines.size)
        assertEquals(listOf(2_000L, 5_250L, 10_000L, 15_500L), lines.map { it.timestampMs })
        assertNull(lines[0].romanization)
        assertNotNull(lines[1].romanization)
        assertTrue(lines[1].romanization!!.contains("sa", ignoreCase = true))
        assertEquals("aiu", lines[2].romanization)
        assertEquals(lines[1].romanization, lines[3].romanization)
    }

    @Test
    fun settingsDataStoreDefaultsToExoPlayerAndPersistsRustEngineToggle(): Unit = runBlocking {
        val store = SettingsDataStore(app, SecureCredentialStore(app))
        assertEquals(PlaybackEngineMode.EXOPLAYER, store.preferencesFlow.first().playbackEngineMode)

        store.setPlaybackEngineMode(PlaybackEngineMode.RUST_ENGINE)
        assertEquals(PlaybackEngineMode.RUST_ENGINE, store.preferencesFlow.first().playbackEngineMode)

        val reloaded = SettingsDataStore(app, SecureCredentialStore(app))
        assertEquals(PlaybackEngineMode.RUST_ENGINE, reloaded.preferencesFlow.first().playbackEngineMode)

        reloaded.setPlaybackEngineMode(PlaybackEngineMode.EXOPLAYER)
        assertEquals(PlaybackEngineMode.EXOPLAYER, store.preferencesFlow.first().playbackEngineMode)
    }

    @Test
    fun viewModelToggleBridgeStatusAndOffloadedLibraryFilteringWorkInFallback(): Unit = runBlocking {
        val tracks = listOf(
            Track(
                id = "vm_tg_1",
                title = "Bài Ca Hy Vọng",
                artist = "Mỹ Tâm",
                album = "Tâm 9",
                source = MusicSource.TELEGRAM,
                durationMs = 230_000L,
                format = AudioFormat.FLAC,
                genre = GenreType.BALLAD,
                fileName = "bai_ca_hy_vong.flac"
            ),
            Track(
                id = "vm_off_1",
                title = "Acoustic Morning",
                artist = "Indie VN",
                album = "Morning",
                source = MusicSource.OFFLINE,
                durationMs = 180_000L,
                format = AudioFormat.MP3,
                genre = GenreType.ACOUSTIC,
                fileName = "morning.mp3"
            )
        )
        app.container.database.trackDao().upsertTracks(
            tracks.map { t ->
                t.toEntity(VietnameseTextNormalizer.normalize("${t.title} ${t.artist} ${t.album} ${t.fileName}"))
            }
        )

        val vm = MusicPlayerViewModel(app)
        val srcJob = launch { vm.librarySourceTracks.collect {} }
        val localJob = launch { vm.libraryLocalFilteredTracks.collect {} }
        try {
            val status = vm.getRustBridgeStatus()
            assertFalse(status.isAvailable)
            assertEquals("Kotlin Fallback", status.backendLabel)

            // Direct helper query checks (Vietnamese diacritic-insensitive)
            val bySource = vm.queryTracksWithRustFallback(tracks, filterSource = MusicSource.OFFLINE)
            assertEquals(listOf("vm_off_1"), bySource.map { it.id })
            val byQuery = vm.queryTracksWithRustFallback(tracks, query = "my tam")
            assertEquals(listOf("vm_tg_1"), byQuery.map { it.id })
            val byGenre = vm.queryTracksWithRustFallback(tracks, filterGenre = GenreType.ACOUSTIC)
            assertEquals(listOf("vm_off_1"), byGenre.map { it.id })

            // Offloaded StateFlow updates
            vm.selectLibrarySource(MusicSource.OFFLINE)
            vm.updateLocalLibraryQuery("bai ca")
            repeat(30) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                if (vm.librarySourceTracks.value.any { it.id == "vm_off_1" } &&
                    vm.libraryLocalFilteredTracks.value.any { it.id == "vm_tg_1" }
                ) return@repeat
                delay(30)
            }
            assertEquals(listOf("vm_off_1"), vm.librarySourceTracks.value.map { it.id })
            assertEquals(listOf("vm_tg_1"), vm.libraryLocalFilteredTracks.value.map { it.id })

            // Engine mode preference toggle via ViewModel
            vm.setPlaybackEngineMode(PlaybackEngineMode.RUST_ENGINE)
            repeat(20) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                if (app.container.settingsDataStore.preferencesFlow.first().playbackEngineMode ==
                    PlaybackEngineMode.RUST_ENGINE
                ) return@repeat
                delay(25)
            }
            assertEquals(
                PlaybackEngineMode.RUST_ENGINE,
                app.container.settingsDataStore.preferencesFlow.first().playbackEngineMode
            )
            vm.setPlaybackEngineMode(PlaybackEngineMode.EXOPLAYER)
        } finally {
            srcJob.cancel()
            localJob.cancel()
        }
    }
}
