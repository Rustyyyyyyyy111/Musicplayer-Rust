package com.laughing.musicplayer

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.pm.PackageManager
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.laughing.musicplayer.audio.BiquadEqAudioProcessor
import com.laughing.musicplayer.audio.DualPlayerCrossfadeController
import com.laughing.musicplayer.audio.QueueSnapshot
import com.laughing.musicplayer.core.model.AppLayoutConfig
import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.EqPreset
import com.laughing.musicplayer.core.model.EqState
import com.laughing.musicplayer.core.model.ListDensity
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.NavTab
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.util.ActivityLogger
import com.laughing.musicplayer.core.util.SecureCredentialStore
import com.laughing.musicplayer.data.local.MusicPlayerDatabase
import com.laughing.musicplayer.data.local.SettingsDataStore
import com.laughing.musicplayer.data.local.TrackEntity
import com.laughing.musicplayer.data.storage.CacheManager
import com.laughing.musicplayer.data.storage.UnifiedStorageManager
import com.laughing.musicplayer.data.telegram.TelegramCore
import com.laughing.musicplayer.data.telegram.TelegramFileResolver
import com.laughing.musicplayer.data.youtube.YouTubeDownloadNotificationHelper
import com.laughing.musicplayer.data.youtube.YouTubeMusicRepository
import com.laughing.musicplayer.data.youtube.YouTubeSessionCookieManager
import com.laughing.musicplayer.integrations.NetworkConnectivityMonitor
import com.laughing.musicplayer.integrations.NetworkProxyManager
import com.laughing.musicplayer.integrations.NetworkStatus
import com.laughing.musicplayer.integrations.NetworkTransport
import com.laughing.musicplayer.integrations.PlaylistAndSmartMixManager
import com.laughing.musicplayer.nativebridge.RustCoreBridge
import com.laughing.musicplayer.ui.theme.ArtworkEffectsCache
import com.laughing.musicplayer.widget.WidgetStateManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.KeyGenerator

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ConcurrencyAndEdgeCasesAuditTest {

    private lateinit var context: Context
    private lateinit var db: MusicPlayerDatabase
    private lateinit var logger: ActivityLogger
    private lateinit var credentialStore: SecureCredentialStore
    private lateinit var settingsDataStore: SettingsDataStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>().applicationContext
        db = Room.inMemoryDatabaseBuilder(context, MusicPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        logger = ActivityLogger(db.activityLogDao())
        val aesKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        credentialStore = SecureCredentialStore(context, aesKey)
        settingsDataStore = SettingsDataStore(context, credentialStore)
    }

    @After
    fun tearDown() {
        RustCoreBridge.resetForTest()
        runCatching { db.close() }
    }

    @Test
    fun readStreamBounded_acceptsValidAndExactBoundary_rejectsOversizedStream() {
        val manager = (ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication)
            .container.albumArtworkManager
        val exactPayload = ByteArray(1024) { (it % 127).toByte() }
        val exactResult = manager.readStreamBounded(
            ByteArrayInputStream(exactPayload),
            maxBytes = 1024L
        )
        assertNotNull(exactResult)
        assertArrayEquals(exactPayload, exactResult)

        val emptyResult = manager.readStreamBounded(
            ByteArrayInputStream(ByteArray(0)),
            maxBytes = 1024L
        )
        assertNotNull(emptyResult)
        assertEquals(0, emptyResult!!.size)

        val oversized = ByteArray(1025) { 0x42 }
        val rejected = manager.readStreamBounded(
            ByteArrayInputStream(oversized),
            maxBytes = 1024L
        )
        assertNull("Streams exceeding maxBytes must return null to prevent OOM", rejected)
    }

    @Test
    fun biquadEqAudioProcessor_concurrentLifecycleAndSettingsUpdates_remainSafe() {
        RustCoreBridge.setForceFallbackForTest(true)
        val processor = BiquadEqAudioProcessor()
        val format = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)
        processor.configure(format)
        @Suppress("DEPRECATION")
        processor.flush()

        val executor = Executors.newFixedThreadPool(4)
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(4)
        val failure = AtomicReference<Throwable?>(null)

        fun launchTask(block: () -> Unit) {
            executor.submit {
                try {
                    startLatch.await(3, TimeUnit.SECONDS)
                    block()
                } catch (err: Throwable) {
                    failure.compareAndSet(null, err)
                } finally {
                    doneLatch.countDown()
                }
            }
        }

        launchTask {
            repeat(100) { i ->
                processor.updateSettings(
                    EqState(
                        enabled = (i % 2 == 0),
                        preset = if (i % 3 == 0) EqPreset.BASS_BOOST else EqPreset.FLAT,
                        bandGainsDb = List(10) { (i % 5 - 2).toFloat() }
                    ),
                    loudnessGainDb = (i % 4 - 2).toFloat()
                )
            }
        }
        launchTask {
            repeat(60) { processor.releaseNative() }
        }
        launchTask {
            repeat(60) { assertFalse(processor.isUsingNativeDsp()) }
        }
        launchTask {
            val pcm = ByteBuffer.allocateDirect(512).order(ByteOrder.LITTLE_ENDIAN)
            repeat(50) {
                synchronized(processor) {
                    pcm.clear()
                    while (pcm.hasRemaining()) pcm.putShort(1200)
                    pcm.flip()
                    processor.queueInput(pcm)
                    processor.output
                }
            }
        }

        startLatch.countDown()
        assertTrue("Concurrent EQ tasks did not finish in time", doneLatch.await(5, TimeUnit.SECONDS))
        executor.shutdownNow()
        assertNull("Unexpected failure during concurrent EQ lifecycle: ${failure.get()}", failure.get())
        processor.releaseNative()
    }

    @Test
    fun queueMutations_edgeCasesAndSequentialReordering_keepIndicesConsistent() = runBlocking {
        val controller = createMinimalController()
        try {
            val tracks = (0 until 6).map { idx -> sampleTrack("q_$idx", "Track $idx") }
            assertFalse(controller.moveQueueItem(0, 1))
            assertNull(controller.removeQueueItems(setOf(0, 99)))
            assertNull(controller.clearUpcomingQueue())

            controller.playQueue(tracks, startIndex = 2)
            assertEquals("q_2", controller.playbackState.value.currentTrack?.id)
            assertEquals(2, controller.playbackState.value.currentIndex)

            assertFalse(controller.moveQueueItem(-1, 2))
            assertFalse(controller.moveQueueItem(2, 99))
            assertFalse(controller.moveQueueItem(2, 2))

            assertTrue(controller.moveQueueItem(0, 4))
            assertEquals(1, controller.playbackState.value.currentIndex)
            assertEquals("q_2", controller.playbackState.value.queue[controller.playbackState.value.currentIndex].id)

            assertTrue(controller.moveQueueItem(1, 5))
            assertEquals(5, controller.playbackState.value.currentIndex)
            assertEquals("q_2", controller.playbackState.value.queue[5].id)

            val appended = controller.appendTracksToQueue(
                listOf(
                    sampleTrack("q_2", "Track 2"),
                    sampleTrack("q_dup_sig", "track 3"),
                    sampleTrack("q_new", "Brand New")
                )
            )
            assertEquals(1, appended)
            assertTrue(controller.playbackState.value.queue.any { it.id == "q_new" })

            val snapshot = controller.removeQueueItems(setOf(0, 1, 999))
            assertNotNull(snapshot)
            assertEquals("q_2", controller.playbackState.value.queue[controller.playbackState.value.currentIndex].id)

            controller.restoreQueueSnapshot(snapshot!!)
            assertEquals(snapshot.queue.size, controller.playbackState.value.queue.size)
            assertEquals("q_2", controller.playbackState.value.queue[controller.playbackState.value.currentIndex].id)

            assertTrue(controller.moveQueueItem(controller.playbackState.value.currentIndex, 1))
            val beforeClear = controller.clearUpcomingQueue()
            assertNotNull(beforeClear)
            assertEquals(2, controller.playbackState.value.queue.size)
            assertEquals(1, controller.playbackState.value.currentIndex)
            assertNull(controller.clearUpcomingQueue())

            controller.restoreQueueSnapshot(QueueSnapshot(emptyList(), 0))
            assertEquals(2, controller.playbackState.value.queue.size)

            controller.stopPlayback()
        } finally {
            controller.release()
        }
    }

    @Test
    fun rapidTrackSwitching_convergesOnFinalSelectedTrackWithoutCrash() = runBlocking {
        val controller = createMinimalController()
        try {
            val tracks = (0 until 15).map { idx -> sampleTrack("rapid_$idx", "Rapid $idx") }
            for (idx in tracks.indices) {
                controller.playQueue(tracks, startIndex = idx)
            }
            val state = controller.playbackState.value
            assertEquals(tracks.lastIndex, state.currentIndex)
            assertEquals("rapid_14", state.currentTrack?.id)
            assertEquals(tracks.size, state.queue.size)
            controller.stopPlayback()
        } finally {
            controller.release()
        }
    }

    @Test
    fun roomConcurrentAccess_parallelUpsertQueryAndFavoriteToggle_preservesAllTracks() = runBlocking {
        val dao = db.trackDao()
        val jobs = (0 until 20).map { idx ->
            async(Dispatchers.IO) {
                val id = "conc_$idx"
                dao.upsertTrack(sampleEntity(id, "Song $idx"))
                dao.setFavorite(id, idx % 2 == 0)
                val readBack = dao.getTrackById(id)
                assertNotNull(readBack)
            }
        }
        jobs.awaitAll()

        val all = dao.getAllTracksOnce()
        assertEquals(20, all.size)
        assertEquals(10, all.count { it.isFavorite })
    }

    @Test
    fun settingsDataStore_concurrentUpdatesLargeQueueCapAndCorruptJsonRecovery() = runBlocking {
        assertTrue(SettingsDataStore.parseQueueIdsJson("{not json").isEmpty())
        assertTrue(SettingsDataStore.parseSearchHistoryJson("broken[").isEmpty())
        assertEquals(AppLayoutConfig.DEFAULT, AppLayoutConfig.fromJsonString("{corrupt"))

        val largeIds = (0 until 2_000).map { "track_$it" }
        settingsDataStore.saveQueueSnapshot(largeIds, currentIndex = 1_500)
        val afterLarge = settingsDataStore.preferencesFlow.first()
        assertEquals(SettingsDataStore.MAX_SAVED_QUEUE_IDS, afterLarge.savedQueueTrackIds.size)
        assertEquals(SettingsDataStore.MAX_SAVED_QUEUE_IDS - 1, afterLarge.savedQueueIndex)

        val jobs = (0 until 20).map { idx ->
            async(Dispatchers.IO) {
                when (idx % 3) {
                    0 -> settingsDataStore.recordSearchQuery("query_$idx")
                    1 -> settingsDataStore.saveQueueSnapshot(listOf("a_$idx", "b_$idx"), 1)
                    else -> settingsDataStore.saveLayoutConfig(
                        AppLayoutConfig(
                            listDensity = if (idx % 2 == 0) ListDensity.COMPACT else ListDensity.COMFORTABLE,
                            hiddenNavTabs = setOf(NavTab.LISTEN_NOW)
                        )
                    )
                }
            }
        }
        jobs.awaitAll()

        val finalPrefs = settingsDataStore.preferencesFlow.first()
        assertTrue(finalPrefs.searchHistory.isNotEmpty())
        assertTrue(finalPrefs.searchHistory.size <= SettingsDataStore.MAX_SEARCH_HISTORY)
        assertEquals(2, finalPrefs.savedQueueTrackIds.size)
        assertEquals(1, finalPrefs.savedQueueIndex)
        assertTrue(finalPrefs.layoutConfig.visibleNavTabs.contains(NavTab.LISTEN_NOW))
    }

    @Test
    fun processRecreation_persistedQueueAndCheckpointRestoreAcrossFreshDataStore() = runBlocking {
        val queueIds = listOf("rec_1", "rec_2", "rec_3", "rec_4")
        settingsDataStore.saveQueueSnapshot(queueIds, currentIndex = 2)
        settingsDataStore.savePlaybackCheckpoint("rec_3", positionMs = 94_500L)

        // Simulate reading from a brand-new SettingsDataStore instance after process recreation
        val recreatedStore = SettingsDataStore(context, credentialStore)
        val restored = recreatedStore.preferencesFlow.first()
        assertEquals(queueIds, restored.savedQueueTrackIds)
        assertEquals(2, restored.savedQueueIndex)
        assertEquals("rec_3", restored.lastTrackId)
        assertEquals(94_500L, restored.lastPositionMs)
    }

    @Test
    fun widgetStateManager_publishAndReadSnapshot_roundTripsSafelyAndHandlesCorruptFile() = runBlocking {
        val snapshotFile = File(context.filesDir, "glance_widget_snapshot.json")
        snapshotFile.writeText("{corrupt json")
        val fallback = WidgetStateManager.readSnapshot(context)
        assertNull(fallback.trackId)

        val tracks = listOf(
            sampleTrack("w_1", "First Track"),
            sampleTrack("w_2", "Second Track")
        )
        WidgetStateManager.publishPlaybackSnapshot(
            context = context,
            currentTrack = tracks.first(),
            queue = tracks,
            isPlaying = true
        )
        val loaded = WidgetStateManager.readSnapshot(context)
        assertEquals("w_1", loaded.trackId)
        assertEquals("First Track", loaded.title)
        assertTrue(loaded.isPlaying)
        assertEquals(2, loaded.queue.size)
    }

    @Test
    fun artworkEffectsCache_concurrentTrimAndInvalidate_doNotThrow() {
        val executor = Executors.newFixedThreadPool(4)
        val done = CountDownLatch(4)
        val failure = AtomicReference<Throwable?>(null)
        repeat(4) { workerIdx ->
            executor.submit {
                try {
                    repeat(100) { i ->
                        when ((workerIdx + i) % 4) {
                            0 -> ArtworkEffectsCache.trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
                            1 -> ArtworkEffectsCache.trimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
                            2 -> ArtworkEffectsCache.invalidate("content://art/$i")
                            else -> ArtworkEffectsCache.invalidate(null)
                        }
                    }
                } catch (err: Throwable) {
                    failure.compareAndSet(null, err)
                } finally {
                    done.countDown()
                }
            }
        }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        executor.shutdownNow()
        assertNull(failure.get())
    }

    @Test
    fun downloadNotificationHelper_whenPostNotificationsDenied_returnsSafely() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val granted = app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
        assertEquals(PackageManager.PERMISSION_DENIED, granted)

        YouTubeDownloadNotificationHelper.postCompletedNotification(app, "yt_perm_test", "Sample Track")
        YouTubeDownloadNotificationHelper.cancelNotifications(app, "yt_perm_test")
    }

    @Test
    fun rustCoreBridge_fallbackAndInvalidBufferGuards_behaveSafely() {
        RustCoreBridge.setForceFallbackForTest(true)
        assertFalse(RustCoreBridge.isNativeAvailable())
        assertNull(RustCoreBridge.createEqProcessor())
        assertFalse(RustCoreBridge.flushEqProcessor(0L))
        assertFalse(RustCoreBridge.flushEqProcessor(1234L))

        val heapBuffer = ByteBuffer.allocate(64)
        assertFalse(heapBuffer.isDirect)
        assertEquals(-1, RustCoreBridge.processPcm16Direct(1234L, heapBuffer, 0, 64))

        val directBuffer = ByteBuffer.allocateDirect(64)
        assertEquals(-1, RustCoreBridge.processPcm16Direct(0L, directBuffer, 0, 64))
        assertEquals(-1, RustCoreBridge.processPcm16Direct(1234L, directBuffer, 0, 64))
    }

    private fun createMinimalController(): DualPlayerCrossfadeController {
        val cookieMgr = YouTubeSessionCookieManager(context, credentialStore, settingsDataStore, logger)
        val proxyManager = NetworkProxyManager(settingsDataStore, cookieMgr, logger)
        val cacheManager = CacheManager(context, db.downloadCacheDao(), settingsDataStore, logger)
        val playlistManager = PlaylistAndSmartMixManager(db.playlistDao(), db.trackDao(), logger)
        val telegramCore = TelegramCore(context, credentialStore, logger)
        val storage = UnifiedStorageManager(context, settingsDataStore, logger)
        val telegramResolver = TelegramFileResolver(telegramCore, db.trackDao(), storage, logger)
        val ytRepo = YouTubeMusicRepository(proxyManager, db.trackDao(), logger)
        val staticNet = object : NetworkConnectivityMonitor {
            private val _s = MutableStateFlow(NetworkStatus(true, NetworkTransport.WIFI, 0L))
            override val status: StateFlow<NetworkStatus> = _s.asStateFlow()
            override fun isConnected(): Boolean = true
            override fun refreshCurrentStatus(): NetworkStatus = _s.value
            override fun release() = Unit
        }
        return DualPlayerCrossfadeController(
            context = context,
            telegramCore = telegramCore,
            telegramFileResolver = telegramResolver,
            cacheManager = cacheManager,
            youTubeRepository = ytRepo,
            trackDao = db.trackDao(),
            settingsDataStore = settingsDataStore,
            playlistManager = playlistManager,
            proxyManager = proxyManager,
            logger = logger,
            networkMonitor = staticNet
        )
    }

    private fun sampleTrack(id: String, title: String): Track = Track(
        id = id,
        title = title,
        artist = "Artist",
        album = "Album",
        source = MusicSource.OFFLINE,
        durationMs = 180_000L,
        format = AudioFormat.FLAC,
        localPath = "/tmp/$id.flac"
    )

    private fun sampleEntity(id: String, title: String): TrackEntity = TrackEntity(
        id = id,
        title = title,
        artist = "Artist",
        album = "Album",
        source = "OFFLINE",
        durationMs = 180_000L,
        format = "FLAC",
        bitrateKbps = 900,
        sampleRateHz = 44100,
        bitDepth = 16,
        fileSizeBytes = 10_000_000L,
        fileHash = null,
        fileName = "$id.flac",
        artworkUri = null,
        streamUri = null,
        localPath = "/tmp/$id.flac",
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
        dateAddedEpochMs = System.currentTimeMillis(),
        lastPlayedEpochMs = 0L,
        playCount = 0,
        loudnessGainDb = 0f,
        bpm = 120,
        normalizedSearchBlob = "$title artist"
    )
}
