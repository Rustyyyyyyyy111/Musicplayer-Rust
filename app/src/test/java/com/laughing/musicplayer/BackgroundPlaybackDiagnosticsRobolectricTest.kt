package com.laughing.musicplayer

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.laughing.musicplayer.audio.DualPlayerCrossfadeController
import com.laughing.musicplayer.audio.MusicLibraryService
import com.laughing.musicplayer.audio.PlaybackDiagnostics
import com.laughing.musicplayer.audio.PlaybackErrorKind
import com.laughing.musicplayer.audio.PlaybackFailureCategory
import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.util.ActivityLogger
import com.laughing.musicplayer.core.util.SecureCredentialStore
import com.laughing.musicplayer.data.local.MusicPlayerDatabase
import com.laughing.musicplayer.data.local.SettingsDataStore
import com.laughing.musicplayer.data.storage.CacheManager
import com.laughing.musicplayer.data.telegram.TelegramCore
import com.laughing.musicplayer.data.telegram.TelegramFileResolver
import com.laughing.musicplayer.data.youtube.ResolvedYouTubeStream
import com.laughing.musicplayer.data.youtube.YouTubeAudioCandidate
import com.laughing.musicplayer.data.youtube.YouTubeAudioStreamResolver
import com.laughing.musicplayer.data.youtube.YouTubeMusicRepository
import com.laughing.musicplayer.data.youtube.YouTubeSessionCookieManager
import com.laughing.musicplayer.integrations.NetworkConnectivityMonitor
import com.laughing.musicplayer.integrations.NetworkProxyManager
import com.laughing.musicplayer.integrations.NetworkStatus
import com.laughing.musicplayer.integrations.NetworkTransport
import com.laughing.musicplayer.integrations.PlaylistAndSmartMixManager
import com.laughing.musicplayer.ui.viewmodel.MusicPlayerViewModel
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import java.io.EOFException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@androidx.annotation.OptIn(UnstableApi::class)
class BackgroundPlaybackDiagnosticsRobolectricTest {

    private lateinit var context: Context
    private lateinit var db: MusicPlayerDatabase
    private lateinit var logger: ActivityLogger
    private lateinit var credentialStore: SecureCredentialStore
    private lateinit var settingsDataStore: SettingsDataStore
    private lateinit var proxyManager: NetworkProxyManager
    private lateinit var cacheManager: CacheManager
    private lateinit var playlistManager: PlaylistAndSmartMixManager
    private lateinit var telegramCore: TelegramCore
    private lateinit var telegramResolver: TelegramFileResolver
    private lateinit var fakeNetworkMonitor: TestFakeNetworkMonitor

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
        val cookieMgr = YouTubeSessionCookieManager(context, credentialStore, settingsDataStore, logger)
        proxyManager = NetworkProxyManager(settingsDataStore, cookieMgr, logger)
        cacheManager = CacheManager(context, db.downloadCacheDao(), settingsDataStore, logger)
        playlistManager = PlaylistAndSmartMixManager(db.playlistDao(), db.trackDao(), logger)
        telegramCore = TelegramCore(context, credentialStore, logger)
        val storage = com.laughing.musicplayer.data.storage.UnifiedStorageManager(context, settingsDataStore, logger)
        telegramResolver = TelegramFileResolver(telegramCore, db.trackDao(), storage, logger)
        fakeNetworkMonitor = TestFakeNetworkMonitor()
    }

    @After
    fun tearDown() {
        runCatching { db.close() }
    }

    @Test
    fun extractionCandidatesDeduplicationExpirationAndRedactionWorkCorrectly() = runBlocking {
        // 1. OPUS-first + M4A fallback candidate ordering
        val m4a = AudioStream.Builder()
            .setId("140")
            .setContent("https://rr1.googlevideo.com/videoplayback?itag=140&expire=1999999999&sig=SECRET_SIG", true)
            .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP)
            .setMediaFormat(MediaFormat.M4A)
            .setAverageBitrate(128)
            .build()
        val opus = AudioStream.Builder()
            .setId("251")
            .setContent("https://rr1.googlevideo.com/videoplayback?itag=251&expire=1999999999&s=SECRET_S", true)
            .setDeliveryMethod(DeliveryMethod.PROGRESSIVE_HTTP)
            .setMediaFormat(MediaFormat.WEBMA_OPUS)
            .setAverageBitrate(160)
            .build()

        val ordered = YouTubeMusicRepository.selectAudioCandidatesOpusFirst(listOf(m4a, opus))
        assertEquals(listOf("251", "140"), ordered.map { it.id })

        // 2. Expiration parsing & redaction never expose signed params or tokens
        val rawUrl = "https://rr3---sn.googlevideo.com/videoplayback?expire=1800000000&sig=TOP_SECRET_SIG&lsig=SECRET_LSIG&token=SECRET_TOK"
        assertEquals(1_800_000_000_000L, PlaybackDiagnostics.parseGoogleVideoExpireMs(rawUrl))
        val redacted = PlaybackDiagnostics.redactStreamUrlForLogs(rawUrl)
        assertFalse(redacted.contains("TOP_SECRET_SIG"))
        assertFalse(redacted.contains("SECRET_LSIG"))
        assertFalse(redacted.contains("SECRET_TOK"))
        assertTrue(redacted.contains("rr3---sn.googlevideo.com"))
        assertTrue(redacted.contains("[REDACTED]"))

        logger.log("YOUTUBE", "INFO", "Testing log Cookie=SID=supersecret123&sig=MY_SIG_123&token=ABC_TOK")
        val exported = logger.exportFormattedLogs()
        assertFalse("Exported logs must never contain raw cookie or sig values", exported.contains("supersecret123"))
        assertFalse("Exported logs must never contain raw sig param", exported.contains("MY_SIG_123"))
        assertFalse("Exported logs must never contain raw token param", exported.contains("ABC_TOK"))

        // 3. In-flight deduplication + TTL expiration refresh on YouTubeMusicRepository
        var fakeClock = 1_000_000_000_000L // sec = 1_000_000_000
        val fetchCount = AtomicInteger(0)
        val repo = YouTubeMusicRepository(
            proxyManager = proxyManager,
            trackDao = db.trackDao(),
            logger = logger,
            clockMs = { fakeClock },
            customStreamFetcher = { videoId ->
                val n = fetchCount.incrementAndGet()
                delay(80L)
                val expSec = (fakeClock / 1000L) + 300L
                Result.success(
                    ResolvedYouTubeStream(
                        streamUrl = "https://mock.googlevideo.com/videoplayback?id=$videoId&n=$n&expire=$expSec&sig=xyz",
                        format = AudioFormat.OPUS,
                        bitrateKbps = 160,
                        sampleRateHz = 48000,
                        mimeType = "audio/webm",
                        durationMs = 180_000L,
                        artworkUrl = null,
                        fallbackCandidates = listOf(
                            YouTubeAudioCandidate(
                                streamUrl = "https://mock.googlevideo.com/m4a?id=$videoId&n=$n&expire=$expSec",
                                format = AudioFormat.M4A,
                                bitrateKbps = 128,
                                sampleRateHz = 44100,
                                mimeType = "audio/mp4",
                                expiresAtEpochMs = expSec * 1000L
                            )
                        ),
                        expiresAtEpochMs = expSec * 1000L
                    )
                )
            }
        )

        // Concurrent calls share the same extraction request
        val concurrentResults = listOf(
            async { repo.resolveAudioStreamUrl("dedup_vid", allowRetry = false) },
            async { repo.resolveAudioStreamUrl("dedup_vid", allowRetry = false) },
            async { repo.resolveAudioStreamUrl("dedup_vid", allowRetry = false) }
        ).awaitAll()
        assertEquals(3, concurrentResults.size)
        assertTrue(concurrentResults.all { it.isSuccess })
        assertEquals("Concurrent extraction for same videoId must deduplicate to 1 call", 1, fetchCount.get())

        // Cached reuse when valid
        val cachedHit = repo.resolveAudioStreamUrl("dedup_vid", allowRetry = false).getOrThrow()
        assertTrue(cachedHit.fromStreamCache)
        assertEquals(1, fetchCount.get())

        // forceRefresh bypasses cache
        val forced = repo.resolveAudioStreamUrl("dedup_vid", allowRetry = false, forceRefresh = true).getOrThrow()
        assertFalse(forced.fromStreamCache)
        assertEquals(2, fetchCount.get())

        // Near-expiry (within 90s safety margin) auto-evicts and refreshes
        fakeClock += 220_000L
        val refreshedAfterExpiry = repo.resolveAudioStreamUrl("dedup_vid", allowRetry = false).getOrThrow()
        assertFalse(refreshedAfterExpiry.fromStreamCache)
        assertEquals(3, fetchCount.get())
    }

    @Test
    fun diagnosticClassifierMapsExtractorHttpDecoderAndPermanentErrorsAccurately() {
        val http403 = HttpDataSource.InvalidResponseCodeException(
            403, "Forbidden", null, emptyMap(), androidx.media3.datasource.DataSpec(android.net.Uri.parse("https://a.test/1")), ByteArray(0)
        )
        val c403 = PlaybackDiagnostics.classifyPlaybackError(http403)
        assertEquals(PlaybackFailureCategory.NETWORK_HTTP, c403.category)
        assertEquals(PlaybackErrorKind.EXPIRED_URL, c403.kind)
        assertTrue(c403.kind.shouldRefreshUrl)

        val http404 = HttpDataSource.InvalidResponseCodeException(
            404, "Not Found", null, emptyMap(), androidx.media3.datasource.DataSpec(android.net.Uri.parse("https://a.test/1")), ByteArray(0)
        )
        val c404 = PlaybackDiagnostics.classifyPlaybackError(http404)
        assertEquals(PlaybackErrorKind.HTTP_NOT_FOUND, c404.kind)
        assertTrue(c404.kind.shouldTryFallbackFormat)

        val http429 = HttpDataSource.InvalidResponseCodeException(
            429, "Too Many Requests", null, emptyMap(), androidx.media3.datasource.DataSpec(android.net.Uri.parse("https://a.test/1")), ByteArray(0)
        )
        val c429 = PlaybackDiagnostics.classifyPlaybackError(http429)
        assertEquals(PlaybackErrorKind.RATE_LIMITED, c429.kind)
        assertTrue(c429.kind.isRetryable)

        assertEquals(PlaybackErrorKind.TIMEOUT, PlaybackDiagnostics.classifyPlaybackError(SocketTimeoutException("read timed out")).kind)
        assertEquals(PlaybackErrorKind.NETWORK_OFFLINE, PlaybackDiagnostics.classifyPlaybackError(UnknownHostException("offline")).kind)
        assertEquals(PlaybackErrorKind.INCOMPLETE_OR_EMPTY, PlaybackDiagnostics.classifyPlaybackError(EOFException("truncated")).kind)
        assertEquals(
            PlaybackErrorKind.DECODER_OR_FORMAT,
            PlaybackDiagnostics.classifyPlaybackError(UnrecognizedInputFormatException("bad container", android.net.Uri.parse("https://a.test/1"), emptyList())).kind
        )
        assertEquals(PlaybackErrorKind.UNAVAILABLE_PERMANENT, PlaybackDiagnostics.classifyPlaybackError(AgeRestrictedContentException("18+")).kind)
        assertEquals(PlaybackErrorKind.UNAVAILABLE_PERMANENT, PlaybackDiagnostics.classifyPlaybackError(PrivateContentException("private")).kind)
        assertEquals(PlaybackErrorKind.UNAVAILABLE_PERMANENT, PlaybackDiagnostics.classifyPlaybackError(GeographicRestrictionException("geo")).kind)
        assertEquals(PlaybackErrorKind.UNAVAILABLE_PERMANENT, PlaybackDiagnostics.classifyPlaybackError(PaidContentException("paid")).kind)
        assertFalse(PlaybackDiagnostics.classifyPlaybackError(ReCaptchaException("captcha", "https://youtube.com")).kind.isRetryable)
        assertEquals(
            PlaybackErrorKind.BEHIND_LIVE_WINDOW,
            PlaybackDiagnostics.classifyPlaybackError(
                PlaybackException("behind", null, PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW)
            ).kind
        )

        val backoff0 = PlaybackDiagnostics.computeBackoffWithJitterMs(0, baseMs = 500L, randomFactor = 0.5)
        val backoff1 = PlaybackDiagnostics.computeBackoffWithJitterMs(1, baseMs = 500L, randomFactor = 0.5)
        assertEquals(500L, backoff0)
        assertEquals(1000L, backoff1)
    }

    @Test
    fun group1AndGroup2BasicPlaybackManualPauseLockLifecycleAndNoForcedResume() = runBlocking {
        val wavBytes = createTestWavBytes(durationMs = 2500)
        proxyManager.streamHttpClientForTesting = createRoutingMockOkHttpClient { url ->
            wavResponse(wavBytes, mime = "audio/wav")
        }
        val fakeResolver = object : YouTubeAudioStreamResolver {
            override suspend fun resolveAudioStream(
                videoUrlOrId: String,
                allowRetry: Boolean,
                forceRefresh: Boolean
            ): Result<ResolvedYouTubeStream> = Result.success(
                ResolvedYouTubeStream(
                    streamUrl = "https://audio.mock.test/${videoIdOrFallback(videoUrlOrId)}.wav",
                    format = AudioFormat.OPUS,
                    bitrateKbps = 160,
                    sampleRateHz = 48000,
                    mimeType = "audio/wav",
                    durationMs = 2500L,
                    artworkUrl = null
                )
            )

            private fun videoIdOrFallback(s: String) = s.ifBlank { "t" }
        }

        val controller = createTestController(fakeResolver = fakeResolver)
        try {
            val tracks = listOf(
                ytTrack("yt_g1_1", "Track One"),
                ytTrack("yt_g1_2", "Track Two")
            )
            controller.playQueue(tracks, startIndex = 0)

            waitUntil(4_000L) {
                controller.playbackState.value.isPlaying && !controller.playbackState.value.isBuffering
            }

            assertEquals("yt_g1_1", controller.playbackState.value.currentTrack?.id)
            assertTrue("WakeLock must be active during online streaming", controller.isWakeLockActiveForTest())
            assertTrue("WifiLock must be active during online streaming", controller.isWifiLockActiveForTest())
            assertTrue("OS PowerManager must hold wake lock during active streaming", ShadowPowerManager.getLatestWakeLock()?.isHeld == true)

            // Seek check
            controller.seekTo(900L)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue(controller.playbackProgress.value.positionMs >= 900L)

            // Manual pause must release wake/wifi locks and NEVER auto-resume
            controller.togglePlayPause()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse(controller.playbackState.value.isPlaying)
            assertTrue(controller.isUserPausedForTest())
            assertFalse("WakeLock must release on manual pause", controller.isWakeLockActiveForTest())
            assertFalse("WifiLock must release on manual pause", controller.isWifiLockActiveForTest())
            assertFalse("OS PowerManager wake lock must release on pause", ShadowPowerManager.getLatestWakeLock()?.isHeld == true)

            advanceLooperMs(250L)
            assertFalse("Manual pause must never force resume", controller.playbackState.value.isPlaying)

            // Resume then verify AUDIO_BECOMING_NOISY pauses cleanly and stays paused without forced resume
            controller.togglePlayPause()
            waitUntil(3_000L) { controller.playbackState.value.isPlaying }
            context.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
            controller.activePlayer.playWhenReady = false
            advanceLooperMs(250L)
            assertFalse("Noisy/paused output must stay paused", controller.playbackState.value.isPlaying)
            assertFalse("WakeLock must remain released when paused", controller.isWakeLockActiveForTest())

            // Resume again before queue skip checks
            controller.togglePlayPause()
            waitUntil(3_000L) { controller.playbackState.value.isPlaying }

            // Skip next / previous queue progression
            controller.skipToNext()
            waitUntil(4_000L) {
                controller.playbackState.value.currentTrack?.id == "yt_g1_2" &&
                    controller.playbackState.value.isPlaying
            }
            controller.skipToPrevious()
            waitUntil(4_000L) {
                controller.playbackState.value.currentTrack?.id == "yt_g1_1" &&
                    controller.playbackState.value.isPlaying
            }

            controller.stopPlayback()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse(controller.isWakeLockActiveForTest())
            assertFalse(controller.isWifiLockActiveForTest())
        } finally {
            controller.release()
            proxyManager.streamHttpClientForTesting = null
        }
    }

    @Test
    fun group2StalledBufferingWatchdogRecoversAndTransitionsToFallback() = runBlocking {
        val wavBytes = createTestWavBytes(durationMs = 2400)
        val stallCalls = AtomicInteger(0)
        proxyManager.streamHttpClientForTesting = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                if (url.contains("stalled_opus")) {
                    stallCalls.incrementAndGet()
                    // Hang longer than test bufferingStallTimeoutMs (400ms) while reading headers/body
                    Thread.sleep(900L)
                    throw SocketTimeoutException("Simulated background buffering stall")
                }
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

        val fakeResolver = object : YouTubeAudioStreamResolver {
            override suspend fun resolveAudioStream(
                videoUrlOrId: String,
                allowRetry: Boolean,
                forceRefresh: Boolean
            ): Result<ResolvedYouTubeStream> = Result.success(
                ResolvedYouTubeStream(
                    streamUrl = if (forceRefresh) "https://mock.yt.test/healthy_refreshed.wav" else "https://mock.yt.test/stalled_opus.wav",
                    format = AudioFormat.OPUS,
                    bitrateKbps = 160,
                    sampleRateHz = 48000,
                    mimeType = "audio/wav",
                    durationMs = 2400L,
                    artworkUrl = null,
                    fallbackCandidates = listOf(
                        YouTubeAudioCandidate(
                            streamUrl = "https://mock.yt.test/healthy_m4a.wav",
                            format = AudioFormat.M4A,
                            bitrateKbps = 128,
                            sampleRateHz = 44100,
                            mimeType = "audio/wav"
                        )
                    )
                )
            )
        }

        val controller = createTestController(fakeResolver)
        try {
            controller.playSingleTrack(ytTrack("yt_stall_1", "Stalling Track"))
            waitUntil(5_000L) {
                controller.playbackState.value.isPlaying && !controller.playbackState.value.isBuffering
            }
            assertTrue("Stall should have occurred at least once before recovery", stallCalls.get() >= 1)
            assertEquals(AudioFormat.M4A, controller.playbackState.value.currentTrack?.format)
            controller.stopPlayback()
        } finally {
            controller.release()
            proxyManager.streamHttpClientForTesting = null
        }
    }

    @Test
    fun group3BackgroundServicePreservesPendingAndActivePlaybackAndViewModelDestruction() = runBlocking {
        val app = context as MusicPlayerApplication
        val controller = app.container.playerController
        val store = ViewModelStore()
        val vm = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory(app))[MusicPlayerViewModel::class.java]

        val pendingTrack = ytTrack("yt_bg_svc_1", "Pending Background Song")
        vm.playYouTubeRadio(pendingTrack)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val serviceController = Robolectric.buildService(MusicLibraryService::class.java).create()
        val service = serviceController.get()
        try {
            // While loading/buffering online YouTube stream, hasActiveOrPendingPlayback must keep service alive on onTaskRemoved
            assertTrue(controller.hasActiveOrPendingPlayback())
            service.onTaskRemoved(Intent())
            assertFalse("onTaskRemoved must NOT stop service while loading/playing", Shadows.shadowOf(service).isStoppedBySelf)

            // Simulate Activity/ViewModel destruction while audio runs in background
            store.clear()
            assertFalse("ViewModel destruction must not release AppContainer controller", controller.isReleased)
            assertNotNull("Process-level auto-expand fallback must remain registered after ViewModel clears", controller.onAutoExpandQueue)

            // When idle/stopped, onTaskRemoved stops service cleanly
            controller.stopPlayback()
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertFalse(controller.hasActiveOrPendingPlayback())
            service.onTaskRemoved(Intent())
            assertTrue("onTaskRemoved should stop idle service", Shadows.shadowOf(service).isStoppedBySelf)
        } finally {
            controller.stopPlayback()
            serviceController.destroy()
        }
    }

    private suspend fun advanceLooperMs(totalMs: Long) {
        var remaining = totalMs
        while (remaining > 0L) {
            val step = minOf(25L, remaining)
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(step, TimeUnit.MILLISECONDS)
            delay(10L)
            remaining -= step
        }
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private suspend fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(25, TimeUnit.MILLISECONDS)
            if (condition()) return
            delay(15L)
        }
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        if (!condition()) {
            val logs = logger.exportFormattedLogs()
            org.junit.Assert.fail("Condition timed out after ${timeoutMs}ms. Logs:\n$logs")
        }
    }

    private fun createTestController(
        fakeResolver: YouTubeAudioStreamResolver
    ): DualPlayerCrossfadeController {
        val ytRepo = YouTubeMusicRepository(proxyManager, db.trackDao(), logger)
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
            networkMonitor = fakeNetworkMonitor,
            streamResolverOverride = fakeResolver,
            resolveTimeoutMs = 2_000L,
            bufferingStallTimeoutMs = 400L,
            retryBaseDelayMs = 30L,
            networkRestoreWaitTimeoutMs = 2_000L,
            crossfadeReadyTimeoutMs = 1_500L
        )
    }

    private fun ytTrack(id: String, title: String): Track = Track(
        id = id,
        title = title,
        artist = "Artist",
        album = "YouTube",
        source = MusicSource.YOUTUBE_MUSIC,
        durationMs = 2_500L,
        format = AudioFormat.OPUS,
        youtubeVideoId = id.removePrefix("yt_"),
        streamUri = "https://www.youtube.com/watch?v=${id.removePrefix("yt_")}"
    )

    private fun wavResponse(bytes: ByteArray, mime: String): (okhttp3.Request) -> Response = { req ->
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .header("Content-Type", mime)
            .header("Content-Length", bytes.size.toString())
            .body(bytes.toResponseBody(mime.toMediaType()))
            .build()
    }

    private fun createRoutingMockOkHttpClient(handler: (String) -> (okhttp3.Request) -> Response): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                handler(req.url.toString())(req)
            }
            .build()
    }

    private class TestFakeNetworkMonitor : NetworkConnectivityMonitor {
        private val _status = MutableStateFlow(NetworkStatus(isConnected = true, transport = NetworkTransport.WIFI, generation = 0L))
        override val status: StateFlow<NetworkStatus> = _status.asStateFlow()
        override fun isConnected(): Boolean = _status.value.isConnected
        override fun refreshCurrentStatus(): NetworkStatus = _status.value
        override fun release() = Unit
    }

    companion object {
        fun createTestWavBytes(durationMs: Int = 2500, sampleRate: Int = 8000): ByteArray {
            val numSamples = (sampleRate * durationMs) / 1000
            val dataSize = numSamples * 2
            val buffer = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
            buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
            buffer.putInt(36 + dataSize)
            buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
            buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
            buffer.putInt(16) // PCM chunk size
            buffer.putShort(1.toShort()) // PCM format
            buffer.putShort(1.toShort()) // mono
            buffer.putInt(sampleRate)
            buffer.putInt(sampleRate * 2) // byte rate
            buffer.putShort(2.toShort()) // block align
            buffer.putShort(16.toShort()) // bits per sample
            buffer.put("data".toByteArray(Charsets.US_ASCII))
            buffer.putInt(dataSize)
            for (i in 0 until numSamples) {
                val sample = (kotlin.math.sin(2.0 * Math.PI * 440.0 * i / sampleRate) * 4000.0).toInt().toShort()
                buffer.putShort(sample)
            }
            return buffer.array()
        }
    }
}
