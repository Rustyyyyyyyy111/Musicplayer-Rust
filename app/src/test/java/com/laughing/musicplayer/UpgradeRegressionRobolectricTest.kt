package com.laughing.musicplayer

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.media3.common.util.UnstableApi
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.laughing.musicplayer.core.model.AudioFormat
import com.laughing.musicplayer.core.model.EqPreset
import com.laughing.musicplayer.core.model.EqState
import com.laughing.musicplayer.core.model.MusicSource
import com.laughing.musicplayer.core.model.ProxyConfig
import com.laughing.musicplayer.core.model.ProxyType
import com.laughing.musicplayer.core.model.Track
import com.laughing.musicplayer.core.util.ActivityLogger
import com.laughing.musicplayer.core.util.SecureCredentialStore
import com.laughing.musicplayer.data.local.MusicPlayerDatabase
import com.laughing.musicplayer.data.local.SettingsDataStore
import com.laughing.musicplayer.data.local.toEntity
import com.laughing.musicplayer.data.storage.OfflineMusicRepository
import com.laughing.musicplayer.data.storage.UnifiedStorageManager
import com.laughing.musicplayer.data.telegram.TelegramRateLimiter
import com.laughing.musicplayer.integrations.NetworkProxyManager
import com.laughing.musicplayer.integrations.PlaylistAndSmartMixManager
import com.laughing.musicplayer.ui.viewmodel.MusicPlayerViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import okhttp3.Credentials
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@androidx.annotation.OptIn(UnstableApi::class)
class UpgradeRegressionRobolectricTest {

    @Test
    fun clearingMusicPlayerViewModelDoesNotReleaseApplicationScopedPlayerController() {
        val app = ApplicationProvider.getApplicationContext<Context>().applicationContext as MusicPlayerApplication
        val controller = app.container.playerController
        val activePlayerBefore = controller.activePlayer

        val store = ViewModelStore()
        val vm1 = ViewModelProvider(
            store,
            ViewModelProvider.AndroidViewModelFactory(app)
        )[MusicPlayerViewModel::class.java]

        val sampleTrack = Track(
            id = "lifecycle_track_1",
            title = "Keep Playing",
            artist = "Artist",
            album = "Album",
            source = MusicSource.OFFLINE,
            durationMs = 180_000L,
            format = AudioFormat.MP3,
            localPath = "/tmp/nonexistent_keep_playing.mp3"
        )
        vm1.playTrack(sampleTrack)

        // Simulate Activity/ViewModel destruction (Back press / Activity finish)
        store.clear()

        assertFalse("ViewModel.onCleared must NEVER release Application playerController", controller.isReleased)
        assertSame("Application playerController must keep active ExoPlayer instance", activePlayerBefore, controller.activePlayer)
        assertFalse("Standby playerB should remain lazy when not crossfading", controller.isStandbyPlayerInitialized())

        // Recreating Activity/ViewModel attaches cleanly to the same Application controller
        val store2 = ViewModelStore()
        val vm2 = ViewModelProvider(
            store2,
            ViewModelProvider.AndroidViewModelFactory(app)
        )[MusicPlayerViewModel::class.java]
        assertSame(controller.playbackState, vm2.playbackState)

        controller.stopPlayback()
        assertFalse("stopPlayback must stop playback without releasing singleton playerController", controller.isReleased)
        assertEquals(0L, controller.playbackProgress.value.positionMs)
        store2.clear()
    }

    @Test
    fun dualPlayerUsesIsolatedEqProcessorsForActiveAndStandbySlots() {
        val app = ApplicationProvider.getApplicationContext<Context>().applicationContext as MusicPlayerApplication
        val controller = app.container.playerController

        assertNotSame(
            "Player A and Player B must own separate BiquadEqAudioProcessor instances",
            controller.eqProcessorA,
            controller.eqProcessorB
        )
        assertSame(controller.eqProcessorA, controller.activeEqProcessor)
        assertSame(controller.eqProcessorB, controller.standbyEqProcessor)

        val eqState = EqState(
            enabled = true,
            preset = EqPreset.BASS_BOOST,
            bandGainsDb = EqPreset.BASS_BOOST.gainsDb,
            preampDb = 3.0f,
            loudnessNormalization = true,
            clippingProtection = true
        )
        controller.applyEqImmediate(eqState)

        assertTrue(controller.activeEqProcessor === controller.eqProcessorA)
        assertFalse("Applying immediate EQ when idle must not prematurely allocate standby playerB", controller.isStandbyPlayerInitialized())
    }

    @Test
    fun telegramRateLimiterEnforcesCircuitBreakerRecoveryAndCancellationSafety() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>().applicationContext as MusicPlayerApplication
        assertNotNull("AppContainer must expose shared telegramRateLimiter", app.container.telegramRateLimiter)

        var fakeNowMs = 1_000_000L
        val limiter = TelegramRateLimiter(
            settingsDataStore = app.container.settingsDataStore,
            logger = app.container.activityLogger,
            clockMs = { fakeNowMs },
            minMetadataGapMs = 60L,
            autoSyncCooldownMs = 600_000L
        )
        limiter.clearFloodWaitForTesting()
        try {
            assertEquals(18L, TelegramRateLimiter.parseFloodWaitSeconds(420, "FLOOD_WAIT_18"))
            assertEquals(30L, TelegramRateLimiter.parseFloodWaitSeconds(429, "Too Many Requests"))

            // Cancellation inside withThrottledMetadataCall & withExclusiveSync must not leak mutexes
            var cancelled = false
            try {
                limiter.withThrottledMetadataCall { throw CancellationException("cancelled") }
            } catch (_: CancellationException) {
                cancelled = true
            }
            assertTrue(cancelled)
            assertEquals("ok_after_cancel", limiter.withThrottledMetadataCall { "ok_after_cancel" })

            try {
                limiter.withExclusiveSync { throw CancellationException("sync_cancelled") }
            } catch (_: CancellationException) {
                // expected
            }
            assertEquals("sync_recovered", limiter.withExclusiveSync { "sync_recovered" })

            // Trigger FLOOD_WAIT_15 -> +5s safety buffer = 20s circuit breaker
            val waitSeconds = limiter.reportTdErrorIfRateLimited(429, "FLOOD_WAIT_15")
            assertEquals(20L, waitSeconds)
            assertTrue(limiter.isCircuitBreakerOpen())

            var blockedByFloodWait = false
            try {
                limiter.withThrottledMetadataCall { "should_not_run" }
            } catch (_: TelegramRateLimiter.FloodWaitActiveException) {
                blockedByFloodWait = true
            }
            assertTrue(blockedByFloodWait)

            // Advance clock beyond cooldown -> recovers cleanly
            fakeNowMs += 21_000L
            assertFalse(limiter.isCircuitBreakerOpen())
            assertEquals("recovered", limiter.withThrottledMetadataCall { "recovered" })
        } finally {
            limiter.clearFloodWaitForTesting()
        }
    }

    @Test
    fun telegramRateLimiterIsolatesFloodWaitAndCooldownAcrossAccountSlots() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>().applicationContext as MusicPlayerApplication
        var fakeNowMs = 2_000_000L
        val limiter = TelegramRateLimiter(
            settingsDataStore = app.container.settingsDataStore,
            logger = app.container.activityLogger,
            clockMs = { fakeNowMs },
            minMetadataGapMs = 50L,
            autoSyncCooldownMs = 600_000L
        )
        limiter.clearFloodWaitForTesting()
        try {
            limiter.setActiveAccountSlot(0)
            limiter.markAutoSyncCompleted()
            limiter.reportTdErrorIfRateLimited(420, "FLOOD_WAIT_25")
            assertTrue(limiter.isCircuitBreakerOpen())
            assertFalse(limiter.canRunAutomaticSync())

            // Switching to account slot 1 must not inherit slot 0's FLOOD_WAIT or sync cooldown
            limiter.setActiveAccountSlot(1)
            assertEquals(1, limiter.getActiveAccountSlot())
            assertFalse("Account slot 1 must not be blocked by slot 0's FLOOD_WAIT", limiter.isCircuitBreakerOpen())
            assertTrue("Account slot 1 must remain eligible for automatic sync", limiter.canRunAutomaticSync())

            // Switching back to slot 0 still enforces slot 0's remaining FLOOD_WAIT
            limiter.setActiveAccountSlot(0)
            assertTrue(limiter.isCircuitBreakerOpen())
        } finally {
            limiter.clearFloodWaitForTesting()
        }
    }

    @Test
    fun networkProxyManagerCapsHttp407RetriesAndScopesAndClearsSocks5Authenticator() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>().applicationContext as MusicPlayerApplication
        val settings = app.container.settingsDataStore

        // 1. Verify HTTP 407 retry cap stops infinite auth loop
        val auth = NetworkProxyManager.buildHttpProxyAuthenticator("alice", "wrongpass")
        val initialReq = Request.Builder().url("https://music.youtube.com/").build()
        val first407 = Response.Builder()
            .request(initialReq)
            .protocol(Protocol.HTTP_1_1)
            .code(407)
            .message("Proxy Authentication Required")
            .build()
        val retryReq = auth.authenticate(null, first407)
        assertNotNull("First 407 challenge should attach Proxy-Authorization", retryReq)
        assertEquals(Credentials.basic("alice", "wrongpass"), retryReq?.header("Proxy-Authorization"))

        val second407SameCreds = Response.Builder()
            .request(retryReq!!)
            .protocol(Protocol.HTTP_1_1)
            .code(407)
            .message("Proxy Authentication Required")
            .priorResponse(first407)
            .build()
        assertEquals(
            "Second 407 with failing credentials must abort retry instead of looping",
            null,
            auth.authenticate(null, second407SameCreds)
        )

        // 2. Verify SOCKS5 Authenticator scopes strictly to configured host/port/PROXY type
        val socksConfig = ProxyConfig(
            type = ProxyType.SOCKS5,
            host = "proxy.internal.local",
            port = 1080,
            username = "socks_user",
            password = "socks_secret"
        )
        val scopedAuth = NetworkProxyManager.createScopedSocksAuthenticator(socksConfig)
        java.net.Authenticator.setDefault(scopedAuth)
        try {
            val wrongHost = java.net.Authenticator.requestPasswordAuthentication(
                "evil.attacker.com",
                null,
                1080,
                "socks5",
                "",
                "SOCKS5",
                null,
                java.net.Authenticator.RequestorType.PROXY
            )
            assertEquals("Must not leak SOCKS5 credentials to unrelated hosts", null, wrongHost)

            val wrongRequestor = java.net.Authenticator.requestPasswordAuthentication(
                "proxy.internal.local",
                null,
                1080,
                "https",
                "",
                "Basic",
                null,
                java.net.Authenticator.RequestorType.SERVER
            )
            assertEquals("Must not leak SOCKS5 credentials to non-PROXY requestors", null, wrongRequestor)

            val matched = java.net.Authenticator.requestPasswordAuthentication(
                "proxy.internal.local",
                null,
                1080,
                "socks5",
                "",
                "SOCKS5",
                null,
                java.net.Authenticator.RequestorType.PROXY
            )
            assertNotNull(matched)
            assertEquals("socks_user", matched!!.userName)
            assertEquals("socks_secret", String(matched.password))
        } finally {
            java.net.Authenticator.setDefault(null)
        }

        // 3. Verify NetworkProxyManager installs and cleanly clears SOCKS5 Authenticator on config transitions
        val proxyMgr = NetworkProxyManager(settings, app.container.youTubeCookieManager, app.container.activityLogger)
        try {
            settings.saveProxyConfig(socksConfig)
            val socksClient = proxyMgr.refreshHttpClient()
            assertNotNull(socksClient.proxy)
            assertNotNull(proxyMgr.getInstalledSocksAuthenticatorForTesting())

            settings.saveProxyConfig(ProxyConfig(type = ProxyType.NONE))
            val directClient = proxyMgr.refreshHttpClient()
            assertNotSame("Proxy config change must rebuild OkHttpClient instance", socksClient, directClient)
            assertEquals(
                "Switching away from SOCKS5 must clear installed global Authenticator",
                null,
                proxyMgr.getInstalledSocksAuthenticatorForTesting()
            )
        } finally {
            settings.saveProxyConfig(ProxyConfig(type = ProxyType.NONE))
            proxyMgr.refreshHttpClient()
        }
    }

    @Test
    fun playlistCrudDuplicatePreventionReorderAndCascadeCleanupWorkEndToEnd() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MusicPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val logger = ActivityLogger(db.activityLogDao())
            val manager = PlaylistAndSmartMixManager(db.playlistDao(), db.trackDao(), logger)

            val t1 = Track("pl_t1", "Song 1", "Artist A", "Album", MusicSource.OFFLINE, 180_000L, AudioFormat.MP3)
            val t2 = Track("pl_t2", "Song 2", "Artist B", "Album", MusicSource.OFFLINE, 200_000L, AudioFormat.FLAC)
            val t3 = Track("pl_t3", "Song 3", "Artist C", "Album", MusicSource.TELEGRAM, 210_000L, AudioFormat.MP3)
            db.trackDao().upsertTracks(listOf(t1, t2, t3).map { it.toEntity(it.title.lowercase()) })

            val playlistId = manager.createPlaylist("Chill Mix", "Initial desc")
            assertTrue(manager.addTrackToPlaylist(playlistId, t1.id))
            assertTrue(manager.addTrackToPlaylist(playlistId, t2.id))
            assertTrue(manager.addTrackToPlaylist(playlistId, t3.id))
            assertFalse("Duplicate track must be rejected", manager.addTrackToPlaylist(playlistId, t1.id))

            // Reorder t3 up by 1 -> [t1, t3, t2]
            assertTrue(manager.moveTrackInPlaylist(playlistId, t3.id, -1))
            assertEquals(listOf(t1.id, t3.id, t2.id), db.playlistDao().getPlaylistRefs(playlistId).map { it.trackId })
            assertEquals(listOf(0, 1, 2), db.playlistDao().getPlaylistRefs(playlistId).map { it.position })

            // Rename playlist & check reactive count flow
            manager.renamePlaylist(playlistId, "Night Chill", "Updated")
            val playlistsAfterAdd = manager.playlists.first()
            val item = playlistsAfterAdd.first { it.id == playlistId }
            assertEquals("Night Chill", item.name)
            assertEquals("Updated", item.description)
            assertEquals(3, item.trackCount)

            // Deleting track t3 via deleteTrackAndRefs must cascade-clean playlist_tracks
            db.trackDao().deleteTrackAndRefs(t3.id)
            assertEquals(listOf(t1.id, t2.id), db.playlistDao().getTracksForPlaylistOnce(playlistId).map { it.id })
            assertEquals(2, manager.playlists.first().first { it.id == playlistId }.trackCount)

            // Removing t1 re-normalizes t2 to position 0
            manager.removeTrackFromPlaylist(playlistId, t1.id)
            val refsAfterRemove = db.playlistDao().getPlaylistRefs(playlistId)
            assertEquals(1, refsAfterRemove.size)
            assertEquals(t2.id, refsAfterRemove.first().trackId)
            assertEquals(0, refsAfterRemove.first().position)

            // Deleting playlist removes both playlist row & cross-refs while keeping t2 track row intact
            manager.deletePlaylist(playlistId)
            assertEquals(0, db.playlistDao().getPlaylistRefs(playlistId).size)
            assertEquals(null, db.playlistDao().getPlaylistById(playlistId))
            assertNotNull(db.trackDao().getTrackById(t2.id))
        } finally {
            db.close()
        }
    }

    @Test
    fun offlineScanEntireDevicePrunesDeletedLocalFilesAndCascadePlaylistRefsWithoutTouchingCloudTracks() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, MusicPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val tempDir = File(context.cacheDir, "offline_reconcile_test").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val logger = ActivityLogger(db.activityLogDao())
            val settings = SettingsDataStore(context, SecureCredentialStore(context))
            val storage = UnifiedStorageManager(context, settings, logger)
            val repo = OfflineMusicRepository(context, db.trackDao(), storage, settings, logger)
            val playlistManager = PlaylistAndSmartMixManager(db.playlistDao(), db.trackDao(), logger)

            val deletedFile = File(tempDir, "Deleted - Track.mp3").apply { writeBytes(ByteArray(1024)) }
            val offlineDeletedTrack = Track(
                id = "local_deleted_1",
                title = "Deleted Track",
                artist = "Offline Artist",
                album = "Offline",
                source = MusicSource.OFFLINE,
                durationMs = 195_000L,
                format = AudioFormat.MP3,
                localPath = deletedFile.absolutePath,
                streamUri = deletedFile.toURI().toString()
            )
            val tgTrack = Track(
                id = "tg_100_200",
                title = "Telegram Track",
                artist = "TG",
                album = "Telegram",
                source = MusicSource.TELEGRAM,
                durationMs = 200_000L,
                format = AudioFormat.FLAC,
                telegramChatId = 100L,
                telegramMessageId = 200L
            )
            val ytTrack = Track(
                id = "yt_abc123",
                title = "YouTube Track",
                artist = "YT",
                album = "YouTube",
                source = MusicSource.YOUTUBE_MUSIC,
                durationMs = 210_000L,
                format = AudioFormat.M4A,
                youtubeVideoId = "abc123"
            )
            db.trackDao().upsertTracks(listOf(offlineDeletedTrack, tgTrack, ytTrack).map { it.toEntity(it.title.lowercase()) })
            val plId = playlistManager.createPlaylist("My Mix")
            playlistManager.addTrackToPlaylist(plId, offlineDeletedTrack.id)
            playlistManager.addTrackToPlaylist(plId, tgTrack.id)

            assertTrue(deletedFile.delete())
            assertFalse(deletedFile.exists())

            repo.scanEntireDevice()

            assertEquals("Deleted offline file must be pruned on full device scan", null, db.trackDao().getTrackById(offlineDeletedTrack.id))
            assertNotNull("Telegram cloud track must never be deleted by offline scan", db.trackDao().getTrackById(tgTrack.id))
            assertNotNull("YouTube track must never be deleted by offline scan", db.trackDao().getTrackById(ytTrack.id))
            assertEquals(
                "Playlist cross-ref for pruned offline track must be removed",
                listOf(tgTrack.id),
                db.playlistDao().getPlaylistRefs(plId).map { it.trackId }
            )
        } finally {
            tempDir.deleteRecursively()
            db.close()
        }
    }

    @Test
    fun androidAutoLibraryServiceSupportsPlaylistsSearchPaginationAndSafeStreamResolution() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>().applicationContext as MusicPlayerApplication
        val db = app.container.database
        val cacheMgr = app.container.cacheManager
        val playlistMgr = app.container.playlistAndSmartMixManager
        val tempDir = File(app.cacheDir, "aa_test_files").apply {
            deleteRecursively()
            mkdirs()
        }
        val serviceController = org.robolectric.Robolectric.buildService(com.laughing.musicplayer.audio.MusicLibraryService::class.java).create()
        val service = serviceController.get()
        val callback = service.getLibraryCallbackForTesting()
        val fakeBrowser = androidx.media3.session.MediaSession.ControllerInfo.createTestOnlyControllerInfo(
            "com.google.android.projection.gearhead",
            1,
            1,
            0,
            0,
            true,
            android.os.Bundle.EMPTY,
            false
        )
        val session = service.onGetSession(fakeBrowser)!!

        val offlineFile = File(tempDir, "auto_offline_song.mp3").apply {
            writeBytes(ByteArray(4096) { 0x1A })
        }
        val ytCachedFile = cacheMgr.getYouTubeCacheFile("yt_cached_vid", "opus").apply {
            writeBytes(ByteArray(20_000) { 0x2B })
        }

        val offlineTrack = Track(
            id = "aa_offline_1",
            title = "Đêm Trắng",
            artist = "Auto Artist",
            album = "Auto Album",
            source = MusicSource.OFFLINE,
            durationMs = 180_000L,
            format = AudioFormat.MP3,
            localPath = offlineFile.absolutePath,
            isFavorite = true
        )
        val ytCachedTrack = Track(
            id = "aa_yt_cached_1",
            title = "Cached Opus Hit",
            artist = "YT Artist",
            album = "YouTube Music",
            source = MusicSource.YOUTUBE_MUSIC,
            durationMs = 200_000L,
            format = AudioFormat.M4A,
            youtubeVideoId = "yt_cached_vid",
            streamUri = "https://www.youtube.com/watch?v=yt_cached_vid"
        )
        val ytUnresolvedTrack = Track(
            id = "aa_yt_unres_1",
            title = "Unresolved YT Track",
            artist = "YT Artist",
            album = "YouTube Music",
            source = MusicSource.YOUTUBE_MUSIC,
            durationMs = 210_000L,
            format = AudioFormat.M4A,
            youtubeVideoId = "invalid_missing_vid_xyz",
            streamUri = "https://www.youtube.com/watch?v=invalid_missing_vid_xyz"
        )
        val tgOfflineFile = File(tempDir, "tg_downloaded.flac").apply {
            writeBytes(ByteArray(8192) { 0x3C })
        }
        val tgResolvedLocalTrack = Track(
            id = "aa_tg_local_1",
            title = "Telegram Flac Song",
            artist = "TG Artist",
            album = "TG Cloud",
            source = MusicSource.TELEGRAM,
            durationMs = 240_000L,
            format = AudioFormat.FLAC,
            localPath = tgOfflineFile.absolutePath,
            telegramChatId = 777L,
            telegramMessageId = 888L,
            telegramFileId = 999,
            fileSizeBytes = 12_345_678L,
            streamUri = "tg://file/999?chatId=777&messageId=888&size=12345678"
        )
        val tgDisconnectedTrack = Track(
            id = "aa_tg_unavail_1",
            title = "Telegram Offline Disconnected",
            artist = "TG Artist",
            album = "TG Cloud",
            source = MusicSource.TELEGRAM,
            durationMs = 240_000L,
            format = AudioFormat.FLAC,
            telegramChatId = 778L,
            telegramMessageId = 889L,
            telegramFileId = 1000,
            fileSizeBytes = 2_000_000L
        )

        var playlistId: String? = null
        try {
            db.trackDao().upsertTracks(
                listOf(offlineTrack, ytCachedTrack, ytUnresolvedTrack, tgResolvedLocalTrack, tgDisconnectedTrack).map {
                    it.toEntity(com.laughing.musicplayer.core.util.VietnameseTextNormalizer.normalize("${it.title} ${it.artist}"))
                }
            )
            playlistId = playlistMgr.createPlaylist("Roadtrip Mix")
            playlistMgr.addTrackToPlaylist(playlistId, offlineTrack.id)
            playlistMgr.addTrackToPlaylist(playlistId, ytCachedTrack.id)

            // 1. Verify NODE_PLAYLISTS and playlist:<id> children + pagination
            val playlistsRes = callback.onGetChildren(
                session,
                fakeBrowser,
                com.laughing.musicplayer.audio.MusicLibraryService.NODE_PLAYLISTS,
                0,
                20,
                null
            ).get(5, java.util.concurrent.TimeUnit.SECONDS)
            val foundPlaylistItem = playlistsRes.value!!.firstOrNull {
                it.mediaId == "${com.laughing.musicplayer.audio.MusicLibraryService.PLAYLIST_PREFIX}$playlistId"
            }
            assertNotNull("NODE_PLAYLISTS must return created playlist", foundPlaylistItem)
            assertEquals("Roadtrip Mix", foundPlaylistItem!!.mediaMetadata.title.toString())

            val plTracksPage0 = callback.onGetChildren(
                session,
                fakeBrowser,
                "${com.laughing.musicplayer.audio.MusicLibraryService.PLAYLIST_PREFIX}$playlistId",
                0,
                1,
                null
            ).get(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(listOf(offlineTrack.id), plTracksPage0.value!!.map { it.mediaId })

            val plTracksPage1 = callback.onGetChildren(
                session,
                fakeBrowser,
                "${com.laughing.musicplayer.audio.MusicLibraryService.PLAYLIST_PREFIX}$playlistId",
                1,
                1,
                null
            ).get(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(listOf(ytCachedTrack.id), plTracksPage1.value!!.map { it.mediaId })

            // 2. Verify onGetItem & Vietnamese accent-insensitive search
            val singleItem = callback.onGetItem(session, fakeBrowser, offlineTrack.id)
                .get(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(offlineTrack.title, singleItem.value!!.mediaMetadata.title.toString())

            val searchVoid = callback.onSearch(session, fakeBrowser, "dem trang", null)
                .get(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(androidx.media3.session.LibraryResult.RESULT_SUCCESS, searchVoid.resultCode)

            val searchResults = callback.onGetSearchResult(session, fakeBrowser, "dem trang", 0, 10, null)
                .get(5, java.util.concurrent.TimeUnit.SECONDS)
            assertTrue(searchResults.value!!.any { it.mediaId == offlineTrack.id })

            // 3. Verify onSetMediaItems resolves offline + cached YouTube + downloaded Telegram, skips unavailable cloud tracks, and NEVER emits youtube.com/watch
            val requestedItems = mutableListOf(
                androidx.media3.common.MediaItem.Builder().setMediaId(offlineTrack.id).build(),
                androidx.media3.common.MediaItem.Builder().setMediaId(ytCachedTrack.id).build(),
                androidx.media3.common.MediaItem.Builder().setMediaId(ytUnresolvedTrack.id).build(),
                androidx.media3.common.MediaItem.Builder().setMediaId(tgResolvedLocalTrack.id).build(),
                androidx.media3.common.MediaItem.Builder().setMediaId(tgDisconnectedTrack.id).build()
            )
            val setResult = callback.onSetMediaItems(session, fakeBrowser, requestedItems, 1, 5_000L)
                .get(15, java.util.concurrent.TimeUnit.SECONDS)

            val resolvedIds = setResult.mediaItems.map { it.mediaId }
            assertEquals(listOf(offlineTrack.id, ytCachedTrack.id, tgResolvedLocalTrack.id), resolvedIds)
            assertEquals(1, setResult.startIndex)
            assertEquals(5_000L, setResult.startPositionMs)

            val resolvedOfflineUri = setResult.mediaItems[0].localConfiguration!!.uri.toString()
            assertTrue(resolvedOfflineUri.startsWith("file://"))

            val resolvedCachedYtUri = setResult.mediaItems[1].localConfiguration!!.uri.toString()
            assertTrue("Cached YouTube item should resolve to local cached file", resolvedCachedYtUri.startsWith("file://"))

            val resolvedTgItem = setResult.mediaItems[2]
            val resolvedTgUri = resolvedTgItem.localConfiguration!!.uri.toString()
            assertTrue("Downloaded Telegram item must resolve to file:// URI, was $resolvedTgUri", resolvedTgUri.startsWith("file://"))
            assertEquals(
                999,
                resolvedTgItem.mediaMetadata.extras?.getInt(com.laughing.musicplayer.audio.DualPlayerCrossfadeController.EXTRA_FILE_ID)
            )
            assertEquals(
                12_345_678L,
                resolvedTgItem.mediaMetadata.extras?.getLong(com.laughing.musicplayer.audio.DualPlayerCrossfadeController.EXTRA_TOTAL_FILE_SIZE)
            )

            assertFalse(
                "Never emit unplayable youtube.com/watch HTML URLs",
                setResult.mediaItems.any { it.localConfiguration?.uri?.toString()?.contains("youtube.com/watch") == true }
            )

            // Wait briefly for Dispatchers.Main.immediate sync to complete & assert playbackState synced
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            val syncedState = app.container.playerController.playbackState.value
            assertEquals(ytCachedTrack.id, syncedState.currentTrack?.id)
            assertEquals(listOf(offlineTrack.id, ytCachedTrack.id, tgResolvedLocalTrack.id), syncedState.queue.map { it.id })
        } finally {
            app.container.playerController.stopPlayback()
            serviceController.destroy()
            playlistId?.let { playlistMgr.deletePlaylist(it) }
            db.trackDao().deleteTracksAndRefs(
                listOf(offlineTrack.id, ytCachedTrack.id, ytUnresolvedTrack.id, tgResolvedLocalTrack.id, tgDisconnectedTrack.id)
            )
            ytCachedFile.delete()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun externalMediaItemBuilderPreservesTelegramProgressiveStreamUriAndExtras() {
        val app = ApplicationProvider.getApplicationContext<Context>().applicationContext as MusicPlayerApplication
        val tgStreamTrack = Track(
            id = "tg_ext_stream_1",
            title = "Progressive TG",
            artist = "TG Artist",
            album = "TG Cloud",
            source = MusicSource.TELEGRAM,
            durationMs = 220_000L,
            format = AudioFormat.FLAC,
            telegramChatId = 101L,
            telegramMessageId = 202L,
            telegramFileId = 303,
            fileSizeBytes = 24_000_000L
        )
        val built = app.container.playerController.buildMediaItem(
            track = tgStreamTrack,
            uri = "tg://file/303?chatId=101&messageId=202&size=24000000",
            mimeType = androidx.media3.common.MimeTypes.AUDIO_FLAC
        )
        assertEquals("tg://file/303?chatId=101&messageId=202&size=24000000", built.localConfiguration!!.uri.toString())
        assertEquals(androidx.media3.common.MimeTypes.AUDIO_FLAC, built.localConfiguration!!.mimeType)
        assertEquals(303, built.mediaMetadata.extras?.getInt(com.laughing.musicplayer.audio.DualPlayerCrossfadeController.EXTRA_FILE_ID))
        assertEquals(101L, built.mediaMetadata.extras?.getLong(com.laughing.musicplayer.audio.DualPlayerCrossfadeController.EXTRA_CHAT_ID))
        assertEquals(202L, built.mediaMetadata.extras?.getLong(com.laughing.musicplayer.audio.DualPlayerCrossfadeController.EXTRA_MESSAGE_ID))
        assertEquals(24_000_000L, built.mediaMetadata.extras?.getLong(com.laughing.musicplayer.audio.DualPlayerCrossfadeController.EXTRA_TOTAL_FILE_SIZE))
    }

    @Test
    fun prepareExportLogsIntentExportsSanitizedLogsOnIoWithoutBlocking() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>() as MusicPlayerApplication
        app.container.activityLogger.log("DIAG", "ERROR", "Kiểm tra xuất log token=secret12345 cookie=SAPISID=xyz987 Bearer eyJhbGciOi")

        val vm = com.laughing.musicplayer.ui.viewmodel.MusicPlayerViewModel(app)
        val shareIntent = vm.prepareExportLogsIntent()

        assertEquals(android.content.Intent.ACTION_SEND, shareIntent.action)
        assertEquals("text/plain", shareIntent.type)
        val streamUri = androidx.core.content.IntentCompat.getParcelableExtra(
            shareIntent,
            android.content.Intent.EXTRA_STREAM,
            android.net.Uri::class.java
        )
        assertNotNull(streamUri)
        assertTrue(streamUri.toString().startsWith("content://${BuildConfig.APPLICATION_ID}.fileprovider/"))

        val exportedFile = File(app.cacheDir, "logs/music_player_logs.txt")
        assertTrue(exportedFile.exists())
        val content = exportedFile.readText(Charsets.UTF_8)
        assertTrue(content.contains("DIAG"))
        assertTrue(content.contains("Summary: ERROR="))
        assertFalse("Sensitive token must stay redacted in exported logs", content.contains("secret12345"))
        assertFalse("Sensitive cookie must stay redacted in exported logs", content.contains("SAPISID"))
        assertFalse("Sensitive Bearer token must stay redacted in exported logs", content.contains("eyJhbGciOi"))
        assertFalse(vm.isExportingLogs.value)
    }

    @Test
    fun streamingM4aTagEditorAdjustsChunkOffsetsPreservesCovrAndCleansTempFiles() {
        val tempDir = kotlin.io.path.createTempDirectory("m4a_tag_test").toFile()
        try {
            val m4aFile = File(tempDir, "sample.m4a")
            // Build minimal ftyp + moov(mvhd + trak/mdia/minf/stbl/stco + udta/meta/hdlr/ilst(covr)) + mdat
            fun beInt(v: Int): ByteArray = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.BIG_ENDIAN).putInt(v).array()
            fun box(type: String, payload: ByteArray): ByteArray {
                val out = ByteArray(8 + payload.size)
                System.arraycopy(beInt(out.size), 0, out, 0, 4)
                System.arraycopy(type.toByteArray(Charsets.ISO_8859_1), 0, out, 4, 4)
                System.arraycopy(payload, 0, out, 8, payload.size)
                return out
            }

            val ftyp = box("ftyp", "M4A \u0000\u0000\u0000\u0000M4A mp42isom".toByteArray(Charsets.ISO_8859_1))
            val covrAtom = box("covr", box("data", byteArrayOf(0, 0, 0, 13, 0, 0, 0, 0, 0x7F, 0x6E)))
            val oldIlst = box("ilst", covrAtom)
            val oldHdlr = box("hdlr", ByteArray(25))
            val oldMeta = box("meta", ByteArray(4) + oldHdlr + oldIlst)
            val oldUdta = box("udta", oldMeta)
            // Placeholder stco with 1 chunk offset = 0 (will be patched once moov size is known)
            val initialStco = box("stco", byteArrayOf(0, 0, 0, 0) + beInt(1) + beInt(0))
            val stbl = box("stbl", initialStco)
            val minf = box("minf", stbl)
            val mdia = box("mdia", minf)
            val trak = box("trak", mdia)
            val moovTemplate = box("moov", trak + oldUdta)

            val mdatHeaderSize = 8
            val audioPayload = byteArrayOf(0x21, 0x43, 0x65, 0x87.toByte(), 0x55, 0x66)
            val mdat = box("mdat", audioPayload)
            val originalChunkOffset = ftyp.size + moovTemplate.size + mdatHeaderSize

            // Rewrite stco with real originalChunkOffset
            val stcoWithOffset = box("stco", byteArrayOf(0, 0, 0, 0) + beInt(1) + beInt(originalChunkOffset))
            val moov = box("moov", box("trak", box("mdia", box("minf", box("stbl", stcoWithOffset)))) + oldUdta)
            m4aFile.writeBytes(ftyp + moov + mdat)

            val ok = com.laughing.musicplayer.data.storage.AudioTagEditor.writeTagsToFile(
                file = m4aFile,
                format = AudioFormat.M4A,
                title = "Mưa Tháng Sáu",
                artist = "Văn Mai Hương",
                album = "Minh Tinh",
                albumArtist = "Hứa Kim Tuyền",
                genre = "Pop",
                year = 2023
            )
            assertTrue("Streaming M4A tag edit must succeed", ok)

            val updatedBytes = m4aFile.readBytes()
            val updatedAsStr = String(updatedBytes, Charsets.UTF_8)
            assertTrue(updatedAsStr.contains("Mưa Tháng Sáu"))
            assertTrue(updatedAsStr.contains("Văn Mai Hương"))
            assertTrue(updatedAsStr.contains("covr"))

            // Verify mdat payload tail is byte-for-byte intact and stco points to updated mdat payload offset
            assertEquals(audioPayload.toList(), updatedBytes.copyOfRange(updatedBytes.size - audioPayload.size, updatedBytes.size).toList())
            val expectedNewChunkOffset = updatedBytes.size - audioPayload.size
            // Locate "stco" box inside updatedBytes and check stored chunk offset
            val stcoMarkerIdx = updatedBytes.indices.firstOrNull { i ->
                i + 19 < updatedBytes.size &&
                    updatedBytes[i] == 's'.code.toByte() &&
                    updatedBytes[i + 1] == 't'.code.toByte() &&
                    updatedBytes[i + 2] == 'c'.code.toByte() &&
                    updatedBytes[i + 3] == 'o'.code.toByte()
            }
            assertNotNull(stcoMarkerIdx)
            val actualStoredOffset = java.nio.ByteBuffer.wrap(updatedBytes, stcoMarkerIdx!! + 12, 4)
                .order(java.nio.ByteOrder.BIG_ENDIAN).int
            assertEquals("stco chunk offset must shift by moov size delta", expectedNewChunkOffset, actualStoredOffset)

            // Invalid M4A must fail safely without corrupting original bytes or leaving temp files
            val invalidFile = File(tempDir, "broken.m4a").apply { writeBytes(byteArrayOf(0x01, 0x02, 0x03)) }
            assertFalse(
                com.laughing.musicplayer.data.storage.AudioTagEditor.writeTagsToFile(
                    invalidFile, AudioFormat.M4A, "T", "A", "Al", null, "Pop", null
                )
            )
            assertEquals(listOf<Byte>(0x01, 0x02, 0x03), invalidFile.readBytes().toList())

            val leftoverTemps = tempDir.listFiles()?.filter { it.name.startsWith(".tmp_tag_") }.orEmpty()
            assertTrue("No temporary tag files may remain: $leftoverTemps", leftoverTemps.isEmpty())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun widgetStateManagerCachesRemoteArtworkSafelyAndCooldownsFailures() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        com.laughing.musicplayer.widget.WidgetStateManager.clearFailureCacheForTesting()
        File(app.cacheDir, "widget_artwork_cache").deleteRecursively()

        val pngBytes = java.io.ByteArrayOutputStream().use { out ->
            val bmp = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
            bmp.eraseColor(android.graphics.Color.MAGENTA)
            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            out.toByteArray()
        }

        val requestCounts = mutableMapOf<String, Int>()
        val mockClient = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                requestCounts[url] = (requestCounts[url] ?: 0) + 1
                if (url.endsWith("ok.png")) {
                    okhttp3.Response.Builder()
                        .request(chain.request())
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(with(okhttp3.ResponseBody.Companion) { pngBytes.toResponseBody() })
                        .build()
                } else {
                    okhttp3.Response.Builder()
                        .request(chain.request())
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(404)
                        .message("Not Found")
                        .body(with(okhttp3.ResponseBody.Companion) { ByteArray(0).toResponseBody() })
                        .build()
                }
            }
            .build()

        val okUrl = "https://img.example.com/ok.png"
        val badUrl = "https://img.example.com/expired_404.png"

        // Must never block or perform network fetch inside decodeWidgetArtwork when uncached
        assertEquals(null, com.laughing.musicplayer.widget.WidgetStateManager.decodeWidgetArtwork(app, okUrl))
        assertEquals(0, requestCounts[okUrl] ?: 0)

        val cachedFile = com.laughing.musicplayer.widget.WidgetStateManager.prefetchAndCacheRemoteArtwork(app, okUrl, mockClient)
        assertNotNull(cachedFile)
        assertTrue(cachedFile!!.exists())

        val decodedBitmap = com.laughing.musicplayer.widget.WidgetStateManager.decodeWidgetArtwork(app, okUrl)
        assertNotNull("Cached remote HTTPS artwork must decode cleanly for Glance widgets", decodedBitmap)
        decodedBitmap?.recycle()

        // Failed / expired URL must return null cleanly and respect failure cooldown (no duplicate hits)
        assertEquals(null, com.laughing.musicplayer.widget.WidgetStateManager.prefetchAndCacheRemoteArtwork(app, badUrl, mockClient))
        assertEquals(null, com.laughing.musicplayer.widget.WidgetStateManager.prefetchAndCacheRemoteArtwork(app, badUrl, mockClient))
        assertEquals("Failed URL cooldown must avoid duplicate network calls", 1, requestCounts[badUrl])
        assertEquals(null, com.laughing.musicplayer.widget.WidgetStateManager.decodeWidgetArtwork(app, badUrl))
    }

    @Test
    fun offlineReconciliationPreservesSafUriOnSecurityExceptionWhilePruningMissingFile() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val authority = "com.laughing.musicplayer.test.saf"
        val securityUri = "content://$authority/protected_song.mp3"
        val missingUri = "content://$authority/deleted_song.mp3"

        val fakeProvider = object : android.content.ContentProvider() {
            override fun onCreate(): Boolean = true
            override fun query(u: android.net.Uri, p: Array<out String>?, s: String?, sa: Array<out String>?, so: String?) = null
            override fun getType(u: android.net.Uri): String? = "audio/mpeg"
            override fun insert(u: android.net.Uri, v: android.content.ContentValues?) = null
            override fun delete(u: android.net.Uri, s: String?, sa: Array<out String>?) = 0
            override fun update(u: android.net.Uri, v: android.content.ContentValues?, s: String?, sa: Array<out String>?) = 0
            override fun openAssetFile(uri: android.net.Uri, mode: String): android.content.res.AssetFileDescriptor? {
                if (uri.lastPathSegment == "protected_song.mp3") {
                    throw SecurityException("Temporary SAF grant revoked")
                }
                throw java.io.FileNotFoundException("Deleted SAF document")
            }
        }
        val providerInfo = android.content.pm.ProviderInfo().apply {
            this.authority = authority
            this.exported = true
        }
        fakeProvider.attachInfo(context, providerInfo)
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(authority, fakeProvider)
        assertTrue(
            runCatching {
                context.contentResolver.openAssetFileDescriptor(android.net.Uri.parse(missingUri), "r")
            }.exceptionOrNull() is java.io.FileNotFoundException
        )

        val db = Room.inMemoryDatabaseBuilder(context, MusicPlayerDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val logger = ActivityLogger(db.activityLogDao())
            val settings = SettingsDataStore(context, SecureCredentialStore(context))
            val storage = UnifiedStorageManager(context, settings, logger)
            val repo = OfflineMusicRepository(context, db.trackDao(), storage, settings, logger)

            val safProtectedTrack = Track(
                id = "saf_protected_1",
                title = "Protected SAF Song",
                artist = "Artist",
                album = "SAF",
                source = MusicSource.OFFLINE,
                durationMs = 150_000L,
                format = AudioFormat.MP3,
                localPath = securityUri,
                streamUri = securityUri
            )
            val safMissingTrack = Track(
                id = "saf_missing_1",
                title = "Deleted SAF Song",
                artist = "Artist",
                album = "SAF",
                source = MusicSource.OFFLINE,
                durationMs = 150_000L,
                format = AudioFormat.MP3,
                localPath = missingUri,
                streamUri = missingUri
            )
            db.trackDao().upsertTracks(listOf(safProtectedTrack, safMissingTrack).map { it.toEntity(it.title.lowercase()) })

            repo.scanEntireDevice()

            assertNotNull("SAF URI raising SecurityException must NOT be deleted", db.trackDao().getTrackById(safProtectedTrack.id))
            assertEquals("SAF URI raising FileNotFoundException must be pruned", null, db.trackDao().getTrackById(safMissingTrack.id))
        } finally {
            db.close()
        }
    }

    @Test
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun lockScreenSessionMaintainsImmediateNextTrackMetadataAndBufferingStateDuringSkip() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>().applicationContext as MusicPlayerApplication
        val serviceController = org.robolectric.Robolectric
            .buildService(com.laughing.musicplayer.audio.MusicLibraryService::class.java)
            .create()
        val service = serviceController.get()
        val sessionPlayer = service.getSessionPlayerForTesting()
        assertNotNull("MediaLibraryService session player must be created", sessionPlayer)

        val playerController = app.container.playerController
        val firstTrack = Track(
            id = "lock_next_1",
            title = "First Song",
            artist = "Artist One",
            album = "Album One",
            source = MusicSource.YOUTUBE_MUSIC,
            durationMs = 185_000L,
            format = AudioFormat.OPUS,
            youtubeVideoId = "test_vid_1",
            streamUri = "https://www.youtube.com/watch?v=test_vid_1"
        )
        val nextTrack = Track(
            id = "lock_next_2",
            title = "Immediate Next Song",
            artist = "Artist Two",
            album = "Album Two",
            source = MusicSource.YOUTUBE_MUSIC,
            durationMs = 212_000L,
            format = AudioFormat.OPUS,
            youtubeVideoId = "test_vid_2",
            streamUri = "https://www.youtube.com/watch?v=test_vid_2"
        )

        val observedStates = mutableListOf<Int>()
        val observedItemCounts = mutableListOf<Int>()
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                observedStates += playbackState
            }

            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                observedItemCounts += sessionPlayer!!.mediaItemCount
            }
        }
        sessionPlayer!!.addListener(listener)

        try {
            playerController.playQueue(listOf(firstTrack, nextTrack), startIndex = 0)
            sessionPlayer.seekToNext()

            assertEquals(androidx.media3.common.Player.STATE_BUFFERING, sessionPlayer.playbackState)
            assertTrue("playWhenReady must stay true while next track buffers", sessionPlayer.playWhenReady)
            assertEquals(1, sessionPlayer.mediaItemCount)
            assertFalse("Timeline must stay non-empty during next skip buffering", sessionPlayer.currentTimeline.isEmpty)
            assertEquals(nextTrack.id, sessionPlayer.currentMediaItem?.mediaId)
            assertEquals("Immediate Next Song", sessionPlayer.mediaMetadata.title?.toString())
            assertEquals("Artist Two", sessionPlayer.mediaMetadata.artist?.toString())
            assertFalse(
                "Transition skip must not emit STATE_IDLE while buffering next track",
                observedStates.contains(androidx.media3.common.Player.STATE_IDLE)
            )
            assertFalse(
                "Transition skip must not drop mediaItemCount to 0 while buffering next track",
                observedItemCounts.contains(0)
            )

            sessionPlayer.stop()
            assertEquals(androidx.media3.common.Player.STATE_IDLE, sessionPlayer.playbackState)
            assertEquals(0, sessionPlayer.mediaItemCount)
            assertTrue(sessionPlayer.currentTimeline.isEmpty)
        } finally {
            sessionPlayer.removeListener(listener)
            playerController.stopPlayback()
            serviceController.destroy()
        }
    }
}
