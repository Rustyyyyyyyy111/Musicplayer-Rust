package com.laughing.musicplayer

import android.content.Context
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.laughing.musicplayer.BackgroundPlaybackDiagnosticsRobolectricTest.Companion.createTestWavBytes
import com.laughing.musicplayer.audio.DualPlayerCrossfadeController
import com.laughing.musicplayer.audio.MusicLibraryService
import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.util.ActivityLogger
import com.laughing.musicplayer.core.util.SecureCredentialStore
import com.laughing.musicplayer.data.local.MusicPlayerDatabase
import com.laughing.musicplayer.data.local.SettingsDataStore
import com.laughing.musicplayer.data.local.toEntity
import com.laughing.musicplayer.data.storage.CacheManager
import com.laughing.musicplayer.data.storage.UnifiedStorageManager
import com.laughing.musicplayer.data.telegram.TelegramCore
import com.laughing.musicplayer.data.telegram.TelegramFileResolver
import com.laughing.musicplayer.data.telegram.TelegramForumTopics
import com.laughing.musicplayer.data.telegram.TelegramMessageScanner
import com.laughing.musicplayer.data.telegram.TelegramRateLimiter
import com.laughing.musicplayer.data.youtube.ResolvedYouTubeStream
import com.laughing.musicplayer.data.youtube.YouTubeAudioCandidate
import com.laughing.musicplayer.data.youtube.YouTubeAudioStreamResolver
import com.laughing.musicplayer.data.youtube.YouTubeDownloadWorker
import com.laughing.musicplayer.data.youtube.YouTubeMusicRepository
import com.laughing.musicplayer.data.youtube.YouTubeSessionCookieManager
import com.laughing.musicplayer.integrations.NetworkConnectivityMonitor
import com.laughing.musicplayer.integrations.NetworkProxyManager
import com.laughing.musicplayer.integrations.NetworkStatus
import com.laughing.musicplayer.integrations.NetworkTransport
import com.laughing.musicplayer.integrations.PlaylistAndSmartMixManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.drinkless.tdlib.TdApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@androidx.annotation.OptIn(UnstableApi::class)
class ReliabilityRegressionRobolectricTest {

    private lateinit var context: Context
    private lateinit var db: MusicPlayerDatabase
    private lateinit var logger: ActivityLogger
    private lateinit var credentialStore: SecureCredentialStore
    private lateinit var settingsDataStore: SettingsDataStore
    private lateinit var storageManager: UnifiedStorageManager
    private lateinit var proxyManager: NetworkProxyManager
    private lateinit var cacheManager: CacheManager
    private lateinit var playlistManager: PlaylistAndSmartMixManager
    private lateinit var telegramCore: TelegramCore
    private lateinit var telegramResolver: TelegramFileResolver

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext<Context>().applicationContext
        db = Room.inMemoryDatabaseBuilder(context, MusicPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        logger = ActivityLogger(db.activityLogDao())
        val aesKey = javax.crypto.KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        credentialStore = SecureCredentialStore(context, aesKey)
        settingsDataStore = SettingsDataStore(context, credentialStore)
        storageManager = UnifiedStorageManager(context, settingsDataStore, logger)
        val cookieMgr = YouTubeSessionCookieManager(context, credentialStore, settingsDataStore, logger)
        proxyManager = NetworkProxyManager(settingsDataStore, cookieMgr, logger)
        cacheManager = CacheManager(context, db.downloadCacheDao(), settingsDataStore, logger)
        playlistManager = PlaylistAndSmartMixManager(db.playlistDao(), db.trackDao(), logger)
        telegramCore = TelegramCore(context, credentialStore, logger)
        telegramResolver = TelegramFileResolver(telegramCore, db.trackDao(), storageManager, logger)
    }

    @After
    fun tearDown() {
        telegramCore.queryHandlerForTesting = null
        proxyManager.streamHttpClientForTesting = null
        runCatching { db.close() }
    }

    @Test
    fun telegramScannerInitialAbortKeepsIncompleteCheckpointAndDeltaAbortPreservesStopWatermark() = runBlocking {
        val chatId = -100777888L
        val rateLimiter = TelegramRateLimiter(
            settingsDataStore = settingsDataStore,
            logger = logger,
            clockMs = { 10_000_000L },
            minMetadataGapMs = 1L,
            autoSyncCooldownMs = 60_000L
        )
        rateLimiter.clearFloodWaitForTesting()
        val core = TelegramCore(context, credentialStore, logger, rateLimiter)
        val forumTopics = TelegramForumTopics(core, db.telegramDao(), db.trackDao(), logger, rateLimiter)
        val scanner = TelegramMessageScanner(
            core = core,
            forumTopics = forumTopics,
            trackDao = db.trackDao(),
            telegramDao = db.telegramDao(),
            settingsDataStore = settingsDataStore,
            storageManager = storageManager,
            logger = logger,
            rateLimiter = rateLimiter
        )

        fun audioMsg(msgId: Long): TdApi.Message {
            val fileObj = TdApi.File().apply {
                id = msgId.toInt()
                size = 1_024_000L
                expectedSize = 1_024_000L
                remote = TdApi.RemoteFile().apply { id = "remote_$msgId" }
                local = TdApi.LocalFile()
            }
            val audioObj = TdApi.Audio().apply {
                duration = 180
                title = "Track $msgId"
                performer = "Artist"
                fileName = "track_$msgId.mp3"
                mimeType = "audio/mpeg"
                this.audio = fileObj
            }
            return TdApi.Message().apply {
                id = msgId
                this.chatId = chatId
                date = 1_700_000_000
                content = TdApi.MessageAudio().apply { audio = audioObj }
            }
        }

        // Phase 1: Initial scan page 1 gets msg 300, page 2 fails before reaching history end
        var phase = 1
        core.queryHandlerForTesting = { fn ->
            when (fn) {
                is TdApi.GetChat -> Result.success(
                    TdApi.Chat().apply {
                        id = chatId
                        title = "Test Music Channel"
                        type = TdApi.ChatTypePrivate(chatId)
                    }
                )
                is TdApi.GetChatHistory -> when (phase) {
                    1 -> {
                        if (fn.fromMessageId == 0L) {
                            Result.success(TdApi.Messages(1, arrayOf(audioMsg(300L))))
                        } else {
                            Result.failure(IOException("transient error on page 2"))
                        }
                    }
                    2 -> {
                        if (fn.fromMessageId == 300L) {
                            Result.success(TdApi.Messages(1, arrayOf(audioMsg(100L))))
                        } else {
                            Result.success(TdApi.Messages(0, emptyArray()))
                        }
                    }
                    3 -> {
                        // Delta scan sees new msg 500, then fails before reaching stopAtNewestId=300 (gap msg 400 unseen)
                        if (fn.fromMessageId == 0L) {
                            Result.success(TdApi.Messages(1, arrayOf(audioMsg(500L))))
                        } else {
                            Result.failure(IOException("transient delta error on page 2"))
                        }
                    }
                    else -> {
                        when (fn.fromMessageId) {
                            0L -> Result.success(TdApi.Messages(1, arrayOf(audioMsg(500L))))
                            500L -> Result.success(TdApi.Messages(1, arrayOf(audioMsg(400L))))
                            400L -> Result.success(TdApi.Messages(1, arrayOf(audioMsg(300L))))
                            else -> Result.success(TdApi.Messages(0, emptyArray()))
                        }
                    }
                }
                is TdApi.GetMessage -> Result.failure(IOException("skip repair in test"))
                else -> Result.failure(IllegalStateException("Unexpected query: ${fn.javaClass.simpleName}"))
            }
        }

        scanner.scanChat(chatId)
        val cpAfterPhase1 = db.telegramDao().getCheckpoint(chatId)
        assertNotNull(cpAfterPhase1)
        assertFalse("Aborted initial scan must NOT mark completedInitialScan = true", cpAfterPhase1!!.completedInitialScan)
        assertEquals(300L, cpAfterPhase1.oldestMessageId)

        // Phase 2: Next scan resumes downward from oldestMessageId=300 and reaches history end
        phase = 2
        scanner.scanChat(chatId)
        val cpAfterPhase2 = db.telegramDao().getCheckpoint(chatId)!!
        assertTrue("Reaching empty history page must mark completedInitialScan = true", cpAfterPhase2.completedInitialScan)
        assertEquals(100L, cpAfterPhase2.oldestMessageId)
        assertEquals(300L, cpAfterPhase2.newestMessageId)

        // Phase 3: Aborted incremental delta sync must keep stop watermark (300L), NOT advance to 500L past gap msg 400
        phase = 3
        scanner.scanChat(chatId)
        val cpAfterPhase3 = db.telegramDao().getCheckpoint(chatId)!!
        assertTrue(cpAfterPhase3.completedInitialScan)
        assertEquals(
            "Aborted delta sync must preserve stopAtNewestId so gap msg 400 is still scanned next time",
            300L,
            cpAfterPhase3.newestMessageId
        )

        // Phase 4: Clean incremental sync recovers gap msg 400 and stops at 300L, advancing newestMessageId to 500L
        phase = 4
        val total = scanner.scanChat(chatId)
        val cpAfterPhase4 = db.telegramDao().getCheckpoint(chatId)!!
        assertEquals(4, total)
        assertEquals(500L, cpAfterPhase4.newestMessageId)
        val storedIds = db.trackDao().getTelegramTracksForChat(chatId).mapNotNull { it.telegramMessageId }.toSet()
        assertEquals(setOf(100L, 300L, 400L, 500L), storedIds)
        rateLimiter.clearFloodWaitForTesting()
    }

    @Test
    fun playlistMutationMutexPreventsConcurrentPositionCorruptionAndLostUpdates() = runBlocking {
        val tracks = (1..16).map { idx ->
            Track(
                id = "pl_track_$idx",
                title = "Track $idx",
                artist = "Artist $idx",
                album = "Album",
                source = MusicSource.OFFLINE,
                durationMs = 120_000L,
                format = AudioFormat.MP3
            )
        }
        db.trackDao().upsertTracks(tracks.map { it.toEntity("${it.title} ${it.artist}") })
        val playlistId = playlistManager.createPlaylist("Concurrent Mix", "Race check")

        // Concurrently add all 16 tracks + duplicate retries across IO coroutines
        coroutineScope {
            tracks.flatMap { track ->
                listOf(
                    async(Dispatchers.IO) { playlistManager.addTrackToPlaylist(playlistId, track.id) },
                    async(Dispatchers.IO) { playlistManager.addTrackToPlaylist(playlistId, track.id) }
                )
            }.awaitAll()
        }

        val refsAfterAdds = db.playlistDao().getPlaylistRefs(playlistId)
        assertEquals(16, refsAfterAdds.size)
        assertEquals(tracks.map { it.id }.toSet(), refsAfterAdds.map { it.trackId }.toSet())
        assertEquals((0..15).toList(), refsAfterAdds.map { it.position })

        // Concurrently move and remove distinct tracks; final positions must stay contiguous 0..11 with no ghosts
        val idsToRemove = setOf("pl_track_2", "pl_track_5", "pl_track_9", "pl_track_14")
        coroutineScope {
            val ops = idsToRemove.map { id ->
                async(Dispatchers.IO) { playlistManager.removeTrackFromPlaylist(playlistId, id) }
            } + listOf(
                async(Dispatchers.IO) { playlistManager.moveTrackInPlaylist(playlistId, "pl_track_1", +3) },
                async(Dispatchers.IO) { playlistManager.moveTrackInPlaylist(playlistId, "pl_track_16", -4) },
                async(Dispatchers.IO) { playlistManager.moveTrackInPlaylist(playlistId, "pl_track_8", +2) },
                async(Dispatchers.IO) { playlistManager.renamePlaylist(playlistId, "Renamed Concurrent Mix") }
            )
            ops.awaitAll()
        }

        val finalRefs = db.playlistDao().getPlaylistRefs(playlistId)
        val expectedRemaining = tracks.map { it.id }.toSet() - idsToRemove
        assertEquals(expectedRemaining.size, finalRefs.size)
        assertEquals(expectedRemaining, finalRefs.map { it.trackId }.toSet())
        assertEquals((0 until finalRefs.size).toList(), finalRefs.map { it.position })
        assertEquals("Renamed Concurrent Mix", db.playlistDao().getPlaylistById(playlistId)?.name)
    }

    @Test
    fun youTubeRepositoryCancellingOneSharedWaiterDoesNotAbortOtherWaiter() = runBlocking {
        val fetchCount = AtomicInteger(0)
        val fetchStarted = CountDownLatch(1)
        val releaseFetch = AtomicBoolean(false)

        val repo = YouTubeMusicRepository(
            proxyManager = proxyManager,
            trackDao = db.trackDao(),
            logger = logger,
            clockMs = { 1_000_000L },
            customStreamFetcher = { videoId ->
                fetchCount.incrementAndGet()
                fetchStarted.countDown()
                val deadline = System.currentTimeMillis() + 3_000L
                while (!releaseFetch.get() && System.currentTimeMillis() < deadline) {
                    delay(20L)
                }
                Result.success(
                    ResolvedYouTubeStream(
                        streamUrl = "https://mock.yt.test/shared_$videoId.opus",
                        format = AudioFormat.OPUS,
                        bitrateKbps = 160,
                        sampleRateHz = 48000,
                        mimeType = "audio/webm",
                        durationMs = 180_000L,
                        artworkUrl = null,
                        expiresAtEpochMs = 5_000_000L
                    )
                )
            }
        )

        val caller1 = async(Dispatchers.IO) { repo.resolveAudioStream("shared_vid_1", allowRetry = false) }
        val caller2 = async(Dispatchers.IO) { repo.resolveAudioStream("shared_vid_1", allowRetry = false) }

        assertTrue("Fetcher should start for shared request", fetchStarted.await(2, TimeUnit.SECONDS))
        // Allow caller2 to also register on the shared inFlightStreams entry
        delay(80L)
        caller1.cancel()

        releaseFetch.set(true)
        val res2 = caller2.await()
        assertTrue("Surviving waiter must still receive extracted stream", res2.isSuccess)
        assertEquals("https://mock.yt.test/shared_shared_vid_1.opus", res2.getOrNull()?.streamUrl)
        assertEquals("Shared in-flight fetch should execute exactly once", 1, fetchCount.get())

        // If ALL waiters cancel mid-flight, a subsequent request must start a fresh fetch and succeed
        releaseFetch.set(false)
        val callerOnly = async(Dispatchers.IO) { repo.resolveAudioStream("shared_vid_2", allowRetry = false) }
        delay(60L)
        callerOnly.cancel()
        delay(60L)

        releaseFetch.set(true)
        val freshRes = repo.resolveAudioStream("shared_vid_2", allowRetry = false)
        assertTrue("Subsequent request after all-waiters-cancelled must recover cleanly", freshRes.isSuccess)
    }

    @Test
    fun youTubeDownloadWorkerRecoveryRefreshes403AndFallsBackToM4aOn404() = runBlocking {
        val fakeResolver = object : YouTubeAudioStreamResolver {
            val forceRefreshCalls = AtomicInteger(0)
            override suspend fun resolveAudioStream(
                videoUrlOrId: String,
                allowRetry: Boolean,
                forceRefresh: Boolean
            ): Result<ResolvedYouTubeStream> {
                if (forceRefresh) forceRefreshCalls.incrementAndGet()
                return Result.success(
                    ResolvedYouTubeStream(
                        streamUrl = "https://mock.yt.test/refreshed_403.opus",
                        format = AudioFormat.OPUS,
                        bitrateKbps = 160,
                        sampleRateHz = 48000,
                        mimeType = "audio/webm",
                        durationMs = 120_000L,
                        artworkUrl = null,
                        expiresAtEpochMs = System.currentTimeMillis() + 3_600_000L
                    )
                )
            }
        }

        // Case A: HTTP 403 -> triggers forceRefresh=true and succeeds with fresh URL
        val attemptedUrlsA = mutableListOf<String>()
        val result403 = YouTubeDownloadWorker.executeDownloadWithRecoveryRetry(
            title = "403 Song",
            initialResolved = ResolvedYouTubeStream(
                streamUrl = "https://mock.yt.test/expired_403.opus",
                format = AudioFormat.OPUS,
                bitrateKbps = 160,
                sampleRateHz = 48000,
                mimeType = "audio/webm",
                durationMs = 120_000L,
                artworkUrl = null
            ),
            resolver = fakeResolver,
            videoUrlOrId = "vid_dl_403",
            logger = logger,
            retryDelayMs = 0L
        ) { candidate ->
            attemptedUrlsA += candidate.streamUrl
            if (candidate.streamUrl.contains("expired_403")) {
                Result.failure(YouTubeDownloadWorker.HttpDownloadStatusException(403))
            } else {
                Result.success(4096L)
            }
        }
        assertTrue(result403.isSuccess)
        assertEquals(4096L, result403.getOrNull()?.first)
        assertEquals(1, fakeResolver.forceRefreshCalls.get())
        assertEquals(listOf("https://mock.yt.test/expired_403.opus", "https://mock.yt.test/refreshed_403.opus"), attemptedUrlsA)

        // Case B: HTTP 404 on OPUS -> immediately falls back to M4A candidate without unnecessary extraction
        val resolverCountBefore = fakeResolver.forceRefreshCalls.get()
        val attemptedFormatsB = mutableListOf<AudioFormat>()
        val result404 = YouTubeDownloadWorker.executeDownloadWithRecoveryRetry(
            title = "404 Fallback Song",
            initialResolved = ResolvedYouTubeStream(
                streamUrl = "https://mock.yt.test/missing_404.opus",
                format = AudioFormat.OPUS,
                bitrateKbps = 160,
                sampleRateHz = 48000,
                mimeType = "audio/webm",
                durationMs = 120_000L,
                artworkUrl = null,
                fallbackCandidates = listOf(
                    YouTubeAudioCandidate(
                        streamUrl = "https://mock.yt.test/working_fallback.m4a",
                        format = AudioFormat.M4A,
                        bitrateKbps = 128,
                        sampleRateHz = 44100,
                        mimeType = "audio/mp4"
                    )
                )
            ),
            resolver = fakeResolver,
            videoUrlOrId = "vid_dl_404",
            logger = logger,
            retryDelayMs = 0L
        ) { candidate ->
            attemptedFormatsB += candidate.format
            if (candidate.format == AudioFormat.OPUS) {
                Result.failure(YouTubeDownloadWorker.HttpDownloadStatusException(404))
            } else {
                Result.success(8192L)
            }
        }
        assertTrue(result404.isSuccess)
        assertEquals(AudioFormat.M4A, result404.getOrNull()?.second?.format)
        assertEquals(listOf(AudioFormat.OPUS, AudioFormat.M4A), attemptedFormatsB)
        assertEquals(resolverCountBefore, fakeResolver.forceRefreshCalls.get())
    }

    @Test
    fun cacheManagerConcurrentWritesAndClearDoNotLeakPartFilesOrResurrectEntries() = runBlocking {
        settingsDataStore.setCacheLimitBytes(128L * 1024L * 1024L)
        val payload = ByteArray(32_768) { (it % 127).toByte() }
        val gate = CountDownLatch(1)
        val responseStarted = CountDownLatch(1)
        val holdStream = AtomicBoolean(false)

        val httpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                if (url.contains("gated_clear") && holdStream.get()) {
                    responseStarted.countDown()
                    gate.await(3, TimeUnit.SECONDS)
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Length", payload.size.toString())
                    .body(payload.toResponseBody("audio/mp4".toMediaType()))
                    .build()
            }
            .build()

        val track = Track(
            id = "yt_cache_race",
            title = "Cache Race Song",
            artist = "Artist",
            album = "YouTube",
            source = MusicSource.YOUTUBE_MUSIC,
            durationMs = 120_000L,
            format = AudioFormat.M4A,
            youtubeVideoId = "cache_race_vid"
        )

        // Part 1: Two concurrent writes for the same videoId must converge cleanly with zero leftover .part files
        val (fileA, fileB) = coroutineScope {
            val d1 = async(Dispatchers.IO) {
                cacheManager.cacheYouTubeStream(track, "https://mock.yt.test/concurrent.m4a", httpClient)
            }
            val d2 = async(Dispatchers.IO) {
                cacheManager.cacheYouTubeStream(track, "https://mock.yt.test/concurrent.m4a", httpClient)
            }
            d1.await() to d2.await()
        }
        assertNotNull(fileA)
        assertNotNull(fileB)
        assertTrue(fileA!!.exists())
        val partFilesAfterConcurrent = cacheManager.streamCacheDir.listFiles().orEmpty().filter {
            it.name.endsWith(".part")
        }
        assertTrue("No temporary .part files may remain after concurrent caching", partFilesAfterConcurrent.isEmpty())

        // Clear cache first, then test mid-transfer clearTemporaryCache generation guard
        cacheManager.clearTemporaryCache()
        holdStream.set(true)
        val slowTrack = track.copy(id = "yt_gated_clear", youtubeVideoId = "gated_clear_vid")
        val slowWrite = async(Dispatchers.IO) {
            cacheManager.cacheYouTubeStream(slowTrack, "https://mock.yt.test/gated_clear.m4a", httpClient)
        }
        assertTrue("In-flight stream transfer should begin", responseStarted.await(2, TimeUnit.SECONDS))
        cacheManager.clearTemporaryCache()
        gate.countDown()

        val afterClearResult = slowWrite.await()
        assertNull("Stream started before clearTemporaryCache must not resurrect cache entry", afterClearResult)
        assertNull(db.downloadCacheDao().getCacheEntry("yt_stream_gated_clear_vid"))
        val remainingFiles = cacheManager.streamCacheDir.listFiles().orEmpty()
        assertTrue("Cleared cache dir must contain zero leftover files: ${remainingFiles.map { it.name }}", remainingFiles.isEmpty())
    }

    @Test
    fun pausePlaybackAbortsPendingResolvePreservesTrackAndReleasesLocksForCastHandoff() = runBlocking {
        val wavBytes = createTestWavBytes(durationMs = 2_000)
        proxyManager.streamHttpClientForTesting = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "audio/wav")
                    .header("Content-Length", wavBytes.size.toString())
                    .body(wavBytes.toResponseBody("audio/wav".toMediaType()))
                    .build()
            }
            .build()

        val slowResolver = object : YouTubeAudioStreamResolver {
            override suspend fun resolveAudioStream(
                videoUrlOrId: String,
                allowRetry: Boolean,
                forceRefresh: Boolean
            ): Result<ResolvedYouTubeStream> {
                delay(600L)
                return Result.success(
                    ResolvedYouTubeStream(
                        streamUrl = "https://mock.yt.test/pending_track.wav",
                        format = AudioFormat.OPUS,
                        bitrateKbps = 160,
                        sampleRateHz = 48000,
                        mimeType = "audio/wav",
                        durationMs = 2_000L,
                        artworkUrl = null
                    )
                )
            }
        }

        val controller = DualPlayerCrossfadeController(
            context = context,
            telegramCore = telegramCore,
            telegramFileResolver = telegramResolver,
            cacheManager = cacheManager,
            youTubeRepository = YouTubeMusicRepository(proxyManager, db.trackDao(), logger),
            trackDao = db.trackDao(),
            settingsDataStore = settingsDataStore,
            playlistManager = playlistManager,
            proxyManager = proxyManager,
            logger = logger,
            networkMonitor = object : NetworkConnectivityMonitor {
                private val s = MutableStateFlow(NetworkStatus(true, NetworkTransport.WIFI, 0L))
                override val status: StateFlow<NetworkStatus> = s.asStateFlow()
                override fun isConnected(): Boolean = true
                override fun refreshCurrentStatus(): NetworkStatus = s.value
                override fun release() = Unit
            },
            streamResolverOverride = slowResolver,
            resolveTimeoutMs = 2_000L
        )
        try {
            val ytTrack = Track(
                id = "yt_cast_pending",
                title = "Pending Cast Track",
                artist = "Artist",
                album = "YouTube",
                source = MusicSource.YOUTUBE_MUSIC,
                durationMs = 2_000L,
                format = AudioFormat.OPUS,
                youtubeVideoId = "cast_pending_vid"
            )
            controller.playQueue(listOf(ytTrack), 0)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertTrue("Buffering/resolving track must count as active/pending playback", controller.hasActiveOrPendingPlayback())
            assertTrue("WakeLock must be active while resolving", controller.isWakeLockActiveForTest())

            controller.pausePlayback()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertFalse(controller.hasActiveOrPendingPlayback())
            assertFalse(controller.playbackState.value.isPlaying)
            assertFalse(controller.playbackState.value.isBuffering)
            assertEquals(ytTrack.id, controller.playbackState.value.currentTrack?.id)
            assertEquals(1, controller.playbackState.value.queue.size)
            assertFalse("WakeLock must be released on pausePlayback()", controller.isWakeLockActiveForTest())

            // Wait past slow resolver completion and ensure local ExoPlayer stays paused
            delay(750L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertFalse("Resolving load must stay paused after pausePlayback()", controller.playbackState.value.isPlaying)
            assertFalse(controller.activePlayer.playWhenReady)
        } finally {
            controller.release()
        }
    }

    @Test
    fun musicLibraryServiceRefreshesInitialPausedLyricAndIgnoresStaleTrackLyrics() = runBlocking {
        val app = context as MusicPlayerApplication
        val controller = app.container.playerController
        val storage = app.container.storageManager
        val wavFileA = File.createTempFile("lyric_a_", ".wav", context.cacheDir).apply {
            writeBytes(createTestWavBytes(durationMs = 2_000))
        }
        val wavFileB = File.createTempFile("lyric_b_", ".wav", context.cacheDir).apply {
            writeBytes(createTestWavBytes(durationMs = 2_000))
        }
        val trackA = Track(
            id = "lyric_test_a",
            title = "Song A",
            artist = "Artist A",
            album = "Album",
            source = MusicSource.OFFLINE,
            durationMs = 2_000L,
            format = AudioFormat.WAV,
            localPath = wavFileA.absolutePath
        )
        val trackB = Track(
            id = "lyric_test_b",
            title = "Song B",
            artist = "Artist B",
            album = "Album",
            source = MusicSource.OFFLINE,
            durationMs = 2_000L,
            format = AudioFormat.WAV,
            localPath = wavFileB.absolutePath
        )

        val lyricPathA = storage.saveLyricsFile(trackA.id, "[00:00.00]Lyrics From Track A")
        val lyricPathB = storage.saveLyricsFile(trackB.id, "[00:00.00]Lyrics From Track B")
        app.container.settingsDataStore.setShowLyricsOnLockScreen(true)

        val serviceController = Robolectric.buildService(MusicLibraryService::class.java).create()
        val service = serviceController.get()
        try {
            // Switch rapidly A -> B, then pause so progress ticker isn't advancing
            controller.playQueue(listOf(trackA, trackB), startIndex = 0)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            controller.skipToNext()
            controller.pausePlayback()

            val deadline = System.currentTimeMillis() + 3_000L
            var subtitle: String? = null
            while (System.currentTimeMillis() < deadline) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(25, TimeUnit.MILLISECONDS)
                subtitle = service.getSessionPlayerForTesting()?.mediaMetadata?.subtitle?.toString()
                if (subtitle == "♪ Lyrics From Track B") break
                delay(20L)
            }
            assertEquals("♪ Lyrics From Track B", subtitle)
        } finally {
            controller.stopPlayback()
            serviceController.destroy()
            wavFileA.delete()
            wavFileB.delete()
            lyricPathA?.let { runCatching { File(it).delete() } }
            lyricPathB?.let { runCatching { File(it).delete() } }
        }
    }
}
